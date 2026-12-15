<#
.SYNOPSIS
    Builds the Windows desktop edition of K歌之王 (NSIS installer + standalone exe).
    Strictly excludes all .onnx accompaniment model weights from installer resources.
#>
[CmdletBinding()]
param(
    [switch]$SkipFrontendInstall,
    [switch]$SkipTests
)

$ErrorActionPreference = "Stop"

$WindowsDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoRoot = Resolve-Path (Join-Path $WindowsDir "..")
$ToolsDir = Join-Path $RepoRoot ".tools"

if (-not (Test-Path (Join-Path $ToolsDir "rubberband\single\RubberBandSingle.cpp")) -or
    -not (Test-Path (Join-Path $ToolsDir "dr_libs\dr_flac.h"))) {
    throw "Missing native C++ dependencies in $ToolsDir. Run Git bash './deploy.sh prepare' first."
}

& (Join-Path $WindowsDir "prepare-onnxruntime.ps1")

$StagedOnnx = Get-ChildItem -Path (Join-Path $WindowsDir "src-tauri") -Recurse -Filter "*.onnx" -ErrorAction SilentlyContinue
if ($StagedOnnx) {
    throw "Found forbidden .onnx model weight inside windows/src-tauri: $($StagedOnnx.FullName -join ', ')"
}

Push-Location $WindowsDir
try {
    if (-not $SkipFrontendInstall) {
        if (Test-Path "package-lock.json") {
            npm ci
        } else {
            npm install
        }
        if ($LASTEXITCODE -ne 0) { throw "npm install failed" }
    }

    npx tsc --noEmit
    if ($LASTEXITCODE -ne 0) { throw "TypeScript typecheck failed" }

    if (-not $SkipTests) {
        npm test
        if ($LASTEXITCODE -ne 0) { throw "Frontend Vitest tests failed" }

        cargo test --manifest-path "src-tauri\kareoke-core\Cargo.toml"
        if ($LASTEXITCODE -ne 0) { throw "kareoke-core Rust tests failed" }
    }

    npm run build
    if ($LASTEXITCODE -ne 0) { throw "Vite production build failed" }

    npx tauri build --bundles nsis
    if ($LASTEXITCODE -ne 0) { throw "Tauri NSIS bundle build failed" }

    Write-Host "Windows NSIS installer ready under $WindowsDir\src-tauri\target\release\bundle\nsis\"
}
finally {
    Pop-Location
}
