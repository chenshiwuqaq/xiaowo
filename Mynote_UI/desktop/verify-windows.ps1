# Validate unsigned Windows previews locally, without launching the EXEs.
[CmdletBinding()]
param([Parameter(Mandatory=$true)][string]$SevenZip)
$ErrorActionPreference='Stop'
$ui=Split-Path -Parent $PSScriptRoot
$root=Split-Path -Parent $ui
$version=(Get-Content -Raw -Encoding utf8 "$ui/src-tauri/tauri.conf.json" | ConvertFrom-Json).version
$bundle=Join-Path $root "out/windows/$version"
$setup="$bundle/Xiaowo-$version-windows-x64-setup.exe"
$portable="$bundle/Xiaowo-$version-windows-x64.exe"
$verify=Join-Path $root ('out/verify-'+[guid]::NewGuid().ToString('N'))
$null=New-Item -ItemType Directory -Path $verify
$sums=Get-Content -LiteralPath "$bundle/SHA256SUMS.txt"
if ($sums.Count -ne 2) { throw 'Unexpected file count in SHA256SUMS.txt' }
foreach ($file in @($portable,$setup)) {
    $name=Split-Path -Leaf $file
    $hash=(Get-FileHash -LiteralPath $file -Algorithm SHA256).Hash
    if ($sums -notcontains "$hash  $name") { throw "Digest mismatch for $name" }
    if ((Get-Item -LiteralPath $file).VersionInfo.ProductVersion -ne $version) { throw "Wrong version for $name" }
    $signature=Get-AuthenticodeSignature -LiteralPath $file
    if ($signature.Status -ne 'NotSigned') { throw 'This comparison is for unsigned internal previews only.' }
    Write-Output "$name $hash unsigned preview"
}
& $SevenZip e $setup "-o$verify" 'xiaowo.exe' '*WebView2RuntimeInstaller.exe' -r | Out-Null
if ($LASTEXITCODE -ne 0) { throw 'NSIS extraction failed' }
$runtime=Join-Path $verify 'MicrosoftEdgeWebView2RuntimeInstaller.exe'
$signature=Get-AuthenticodeSignature -LiteralPath $runtime
if ($signature.Status -ne 'Valid' -or $signature.SignerCertificate.Subject -notmatch 'O=Microsoft Corporation,') {
    throw 'Unexpected WebView2 signer'
}
$cache=Get-FileHash "$ui/src-tauri/target/.tauri/x64/*/MicrosoftEdgeWebView2RuntimeInstallerX64.exe"
if ($cache.Hash -notcontains (Get-FileHash -LiteralPath $runtime).Hash) { throw 'Unexpected WebView2 runtime' }
@'
import struct, sys, zlib
from pathlib import Path
setup, portable, installed = map(Path, sys.argv[1:])
data = setup.read_bytes()
if zlib.crc32(data[512:-4]) != struct.unpack('<I', data[-4:])[0]:
    raise SystemExit('NSIS CRC mismatch')
a, b = portable.read_bytes(), installed.read_bytes()
pos = struct.unpack_from('<I', a, 60)[0]
if a[pos:pos+6] != b'PE\x00\x00d\x86':
    raise SystemExit('Expected an x64 PE file')
if a != b:
    nss, unk = b'__TAURI_BUNDLE_TYPE_VAR_NSS', b'__TAURI_BUNDLE_TYPE_VAR_UNK'
    if b.count(nss) != 1 or a.count(unk) != 1 or b.replace(nss, unk, 1) != a:
        raise SystemExit('Unexpected binary differences')
    print('Only the Tauri NSS / UNK installation marker differs.')
print('NSIS CRC, x64 and embedded program verified.')
'@ | python - $setup $portable "$verify/xiaowo.exe"
if ($LASTEXITCODE -ne 0) { throw 'Binary validation failed' }
Write-Output "Microsoft WebView2 verified. Extracted to $verify"
