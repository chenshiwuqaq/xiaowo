# Windows PowerShell 5.1 or PowerShell 7. Only the public CNG blob is in source control.
[CmdletBinding()]
param(
    [string]$Cache = "$env:USERPROFILE\AppData\Local\XiaowoCI\windows",
    [string]$Tools = 'E:\deskTop\xiaowo\out\win-tools',
    [string]$BuiltExe
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$ui = Join-Path $root 'Mynote_UI'
$version = (Get-Content -Raw -Encoding UTF8 "$ui\src-tauri\tauri.conf.json" | ConvertFrom-Json).version
if ($version -notmatch '^\d+\.\d+\.\d+(-[a-zA-Z0-9.-]+)?$') { throw 'Invalid Windows version' }
$public = (Get-Content -Raw -Encoding UTF8 "$ui\src-tauri\update-key.txt").Trim()
$release = Join-Path $Cache $version
$utf8 = [Text.UTF8Encoding]::new($false)

function Invoke-CheckedBuild([string]$Program, [string[]]$Arguments) {
    & $Program @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Program failed ($LASTEXITCODE)" }
}

function Build-Client {
    # The Jenkins checkout is disposable. Keep the native compiler cache outside it.
    $vc = "$Tools\Contents\VC\Tools\MSVC\14.44.35207"
    $sdk = 'C:\Program Files (x86)\Windows Kits\10'
    $v = '10.0.22000.0'
    $env:RUSTUP_HOME = "$Tools\rustup"
    $env:CARGO_HOME = "$Tools\cargo"
    $env:CARGO_TARGET_DIR = "$Tools\windows-release-target"
    $env:OPENSSL_DIR = "$Tools\openssl"
    $env:OPENSSL_STATIC = '1'
    $env:OPENSSL_NO_VENDOR = '1'
    $env:PATH = "$Tools\rustup\toolchains\stable-x86_64-pc-windows-msvc\bin;$vc\bin\Hostx64\x64;$sdk\bin\$v\x64;$env:PATH"
    $env:INCLUDE = "$vc\include;$sdk\Include\$v\ucrt;$sdk\Include\$v\shared;$sdk\Include\$v\um;$sdk\Include\$v\winrt"
    $env:LIB = "$vc\lib\x64;$sdk\Lib\$v\ucrt\x64;$sdk\Lib\$v\um\x64"
    Push-Location $ui
    try {
        Invoke-CheckedBuild npm.cmd @('--prefix','desktop','ci','--prefer-offline','--no-audit','--no-fund')
        Invoke-CheckedBuild npm.cmd @('--prefix','desktop','test')
        Invoke-CheckedBuild npm.cmd @('--prefix','desktop','run','build')
        $flags = @('--manifest-path','src-tauri/Cargo.toml','--locked','--release','--offline')
        Invoke-CheckedBuild cargo (@('test') + $flags)
        Invoke-CheckedBuild cargo (@('build') + $flags)
    } finally { Pop-Location }
}

function Get-ReleaseInfo([string]$File) {
    $item = Get-Item -LiteralPath $File
    if ($item.VersionInfo.ProductVersion -ne $version -or $item.Length -lt 1 -or $item.Length -gt 96MB) {
        throw 'Client version or size mismatch'
    }
    return [ordered]@{
        product = 'xiaowo-windows-x64'
        version = $version
        size = $item.Length
        sha256 = (Get-FileHash -Algorithm SHA256 -LiteralPath $File).Hash.ToLowerInvariant()
        notes = (Get-Content -Raw -Encoding UTF8 "$ui\desktop\release-notes.txt").Trim()
    }
}

function Confirm-Release([string]$Folder) {
    $info = Get-ReleaseInfo "$Folder\Xiaowo.exe"
    $message = Get-Content -Raw -Encoding UTF8 "$Folder\latest.json" | ConvertFrom-Json
    $bytes = [Convert]::FromBase64String($message.payload)
    $signature = [Convert]::FromBase64String($message.signature)
    $key = [Security.Cryptography.CngKey]::Import([Convert]::FromBase64String($public), [Security.Cryptography.CngKeyBlobFormat]::EccPublicBlob)
    $verifier = [Security.Cryptography.ECDsaCng]::new($key)
    try {
        if (!$verifier.VerifyData($bytes,$signature)) { throw 'Windows release signature invalid' }
    } finally { $verifier.Dispose(); $key.Dispose() }
    $signed = $utf8.GetString($bytes) | ConvertFrom-Json
    foreach ($field in $info.Keys) {
        if ($signed.$field -cne $info[$field]) { throw "Signed $field differs. Use a new Windows version." }
    }
}

if (!(Test-Path -LiteralPath $release)) {
    if (!$BuiltExe) {
        Build-Client
        $BuiltExe = "$env:CARGO_TARGET_DIR\release\xiaowo.exe"
    }
    $stage = Join-Path $Cache ([guid]::NewGuid().ToString('N'))
    New-Item -ItemType Directory -Path $stage -Force | Out-Null
    Copy-Item -LiteralPath $BuiltExe -Destination "$stage\Xiaowo.exe"
    $info = Get-ReleaseInfo "$stage\Xiaowo.exe"
    if ($utf8.GetByteCount($info.notes) -gt 4096) { throw 'Release notes too long' }
    $payload = $utf8.GetBytes(($info | ConvertTo-Json -Compress))
    $key = [Security.Cryptography.CngKey]::Open('Xiaowo.Windows.Updates.v1')
    $signer = [Security.Cryptography.ECDsaCng]::new($key)
    try {
        $message = @{
            payload = [Convert]::ToBase64String($payload)
            signature = [Convert]::ToBase64String($signer.SignData($payload))
        }
    } finally { $signer.Dispose(); $key.Dispose() }
    [IO.File]::WriteAllText("$stage\latest.json", ($message | ConvertTo-Json -Compress), $utf8)
    Confirm-Release $stage
    [IO.Directory]::Move($stage, $release)
}
Confirm-Release $release
if ($BuiltExe -and ((Get-FileHash -LiteralPath $BuiltExe).Hash -ne (Get-FileHash -LiteralPath "$release\Xiaowo.exe").Hash)) {
    throw 'A different executable is already signed for this version. Bump the version.'
}
$web = Join-Path $root 'out\web\windows'
New-Item -ItemType Directory -Force -Path $web | Out-Null
foreach ($name in @('Xiaowo.exe','latest.json')) {
    Copy-Item -LiteralPath (Join-Path $release $name) -Destination (Join-Path $web $name)
}
Confirm-Release $web
Write-Output "Windows update $version verified"
