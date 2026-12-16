<#
.SYNOPSIS
    Downloads and verifies the pinned ONNX Runtime 1.23.2 C API & Windows x64 DLL.
    Never downloads or bundles neural accompaniment model (.onnx) files.
#>
[CmdletBinding()]
param()

$ErrorActionPreference = "Stop"

$OrtVersion = "1.23.2"
$OrtUrl = "https://www.nuget.org/api/v2/package/Microsoft.ML.OnnxRuntime/$OrtVersion"
$ExpectedSha256 = "25fe172f7fcdf34f2b5b02c8b997f6b88abc282956849d4af4335af23d0c4e4a"

$ScriptDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$RepoRoot = Resolve-Path (Join-Path $ScriptDir "..")
$ToolsDir = Join-Path $RepoRoot ".tools"
$ExtractRoot = Join-Path $ToolsDir "onnxruntime-windows-$OrtVersion"
$IncludeDir = Join-Path $ExtractRoot "include"
$ResourceDir = Join-Path $ScriptDir "src-tauri\resources"
$TargetDll = Join-Path $ResourceDir "onnxruntime.dll"
$NupkgZip = Join-Path $ToolsDir "Microsoft.ML.OnnxRuntime.$OrtVersion.zip"

New-Item -ItemType Directory -Force -Path $ToolsDir | Out-Null
New-Item -ItemType Directory -Force -Path $IncludeDir | Out-Null
New-Item -ItemType Directory -Force -Path $ResourceDir | Out-Null

$HeaderPath = Join-Path $IncludeDir "onnxruntime_c_api.h"
if ((Test-Path $HeaderPath) -and (Test-Path $TargetDll)) {
    Write-Host "ONNX Runtime $OrtVersion (headers + win-x64 DLL) already prepared."
    exit 0
}

if (-not (Test-Path $NupkgZip)) {
    Write-Host "Downloading ONNX Runtime $OrtVersion NuGet package..."
    [Net.ServicePointManager]::SecurityProtocol = [Net.SecurityProtocolType]::Tls12
    Invoke-WebRequest -Uri $OrtUrl -OutFile $NupkgZip
}

$ActualHash = (Get-FileHash -Path $NupkgZip -Algorithm SHA256).Hash.ToLowerInvariant()
if ($ActualHash -ne $ExpectedSha256) {
    Remove-Item -Force -ErrorAction SilentlyContinue $NupkgZip
    throw "ONNX Runtime SHA-256 mismatch! Expected $ExpectedSha256, got $ActualHash"
}

$UnpackTemp = Join-Path $ToolsDir "ort_unpack_tmp"
if (Test-Path $UnpackTemp) {
    Remove-Item -Recurse -Force $UnpackTemp
}
Expand-Archive -Path $NupkgZip -DestinationPath $UnpackTemp -Force

$ExtractedInclude = Join-Path $UnpackTemp "build\native\include"
if (-not (Test-Path (Join-Path $ExtractedInclude "onnxruntime_c_api.h"))) {
    throw "onnxruntime_c_api.h missing from downloaded package"
}
Copy-Item -Force -Path (Join-Path $ExtractedInclude "*") -Destination $IncludeDir

$ExtractedDll = Join-Path $UnpackTemp "runtimes\win-x64\native\onnxruntime.dll"
if (-not (Test-Path $ExtractedDll)) {
    throw "runtimes\win-x64\native\onnxruntime.dll missing from downloaded package"
}
Copy-Item -Force -Path $ExtractedDll -Destination $TargetDll

Remove-Item -Recurse -Force -ErrorAction SilentlyContinue $UnpackTemp
Remove-Item -Force -ErrorAction SilentlyContinue $NupkgZip

Write-Host "Prepared ONNX Runtime $OrtVersion at $IncludeDir and $TargetDll"
