# 从 x64 Native Tools PowerShell 运行。独立构建，不发布、不安装。
[CmdletBinding()]
param([switch]$UseExistingDependencies, [switch]$PackageOnly)
$ErrorActionPreference = 'Stop'
$ui = Split-Path -Parent $PSScriptRoot
$repo = Split-Path -Parent $ui
$version = (Get-Content -Raw -Encoding utf8 "$ui/src-tauri/tauri.conf.json" | ConvertFrom-Json).version
$destination = Join-Path $repo "out/windows/$version"
function Assert-BuildStep([string]$Name) {
    if ($LASTEXITCODE -ne 0) { throw "$Name failed ($LASTEXITCODE)" }
}
Push-Location $ui
try {
    if (-not $PackageOnly) {
        if (-not $UseExistingDependencies) {
            npm.cmd ci
            Assert-BuildStep 'Web dependencies'
            npm.cmd --prefix desktop ci
            Assert-BuildStep 'Desktop dependencies'
        }
        npm.cmd --prefix desktop test
        Assert-BuildStep 'Merge tests'
        npm.cmd --prefix desktop run build
        Assert-BuildStep 'Desktop build'
        cargo test --manifest-path src-tauri/Cargo.toml --locked --release
        Assert-BuildStep 'Rust tests'
        cargo build --manifest-path src-tauri/Cargo.toml --locked --release
        Assert-BuildStep 'Native build'
    }
    & .\desktop\node_modules\.bin\tauri.cmd bundle --bundles nsis
    Assert-BuildStep 'NSIS package'
    New-Item -ItemType Directory -Force -Path $destination | Out-Null
    $files = @("Xiaowo-$version-windows-x64.exe", "Xiaowo-$version-windows-x64-setup.exe")
    Copy-Item -LiteralPath 'src-tauri/target/release/xiaowo.exe' -Destination (Join-Path $destination $files[0])
    Copy-Item -LiteralPath "src-tauri/target/release/bundle/nsis/Xiaowo_$($version)_x64-setup.exe" -Destination (Join-Path $destination $files[1])
    $digests = foreach ($file in $files) {
        $hash = Get-FileHash -Algorithm SHA256 -LiteralPath (Join-Path $destination $file)
        '{0}  {1}' -f $hash.Hash.ToLowerInvariant(), $file
    }
    Set-Content -Encoding ascii -LiteralPath (Join-Path $destination 'SHA256SUMS.txt') -Value $digests
    $digests
} finally {
    Pop-Location
}
