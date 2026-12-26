# Copyright (C) 2026 Evilgodxu. Licensed under AGPL-3.0 (see repository LICENSE).
# 交叉编译官方 libopus 1.6.1 静态库与 opus_demo / opus_compare（输出目录不入库，可重复执行）。
[CmdletBinding()]
param(
    [string]$OpusDir = "",
    [string]$BuildDir = "",
    [string]$Ndk = "30.0.16248370",
    [string]$Abi = "arm64-v8a",
    [string]$Platform = "android-34"
)

$ErrorActionPreference = "Stop"
$toolsRoot = Split-Path -Parent $PSScriptRoot
$repoRoot = Split-Path -Parent $toolsRoot
if (-not $OpusDir) { $OpusDir = Join-Path $toolsRoot "official-opus-1.6.1" }
if (-not $BuildDir) { $BuildDir = Join-Path $toolsRoot "opus-build-arm64" }
$OpusDir = (Resolve-Path $OpusDir).Path

$sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }
if (-not $sdk -and (Test-Path (Join-Path $repoRoot "local.properties"))) {
    foreach ($line in Get-Content (Join-Path $repoRoot "local.properties")) {
        if ($line -match '^\s*sdk\.dir\s*=\s*(.+)$') {
            $sdk = ($Matches[1].Trim() -replace '\\:', ':') -replace '\\\\', '\'
        }
    }
}
if (-not $sdk -or -not (Test-Path $sdk)) { throw "未找到 Android SDK，请配置 ANDROID_HOME 或 local.properties sdk.dir" }

$cmakeDir = Join-Path $sdk "cmake/4.4.5/bin"
if (-not (Test-Path (Join-Path $cmakeDir "cmake.exe"))) {
    $cmakeCmd = Get-Command cmake -ErrorAction SilentlyContinue
    if (-not $cmakeCmd) { throw "未找到 CMake 4.4.5，请安装 SDK CMake 或将 cmake 加入 PATH" }
    $cmakeDir = Split-Path -Parent $cmakeCmd.Source
}
$cmakeExe = Join-Path $cmakeDir "cmake.exe"
$toolchain = Join-Path $sdk "ndk/$Ndk/build/cmake/android.toolchain.cmake"
if (-not (Test-Path $toolchain)) { throw "未找到 NDK $Ndk 工具链文件：$toolchain" }

$oldPath = $env:PATH
try {
    # 让 CMake 的 -G Ninja 直接找到随 SDK CMake 分发的 ninja.exe
    $env:PATH = "$cmakeDir$([IO.Path]::PathSeparator)$oldPath"
    & $cmakeExe -S $OpusDir -B $BuildDir -G Ninja `
        "-DCMAKE_TOOLCHAIN_FILE=$toolchain" `
        "-DANDROID_ABI=$Abi" `
        "-DANDROID_PLATFORM=$Platform" `
        -DCMAKE_BUILD_TYPE=Release `
        -DOPUS_BUILD_SHARED_LIBRARY=OFF `
        -DOPUS_BUILD_PROGRAMS=ON `
        -DOPUS_BUILD_TESTING=OFF
    if ($LASTEXITCODE -ne 0) { throw "libopus CMake 配置失败" }

    & $cmakeExe --build $BuildDir --target opus opus_demo opus_compare --parallel
    if ($LASTEXITCODE -ne 0) { throw "libopus 编译失败" }
} finally {
    $env:PATH = $oldPath
}

Get-Item (Join-Path $BuildDir "libopus.a"), (Join-Path $BuildDir "opus_demo"), (Join-Path $BuildDir "opus_compare") -ErrorAction SilentlyContinue |
    Select-Object FullName, Length
