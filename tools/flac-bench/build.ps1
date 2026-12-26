# Copyright (C) 2026 Evilgodxu. Licensed under AGPL-3.0 (see repository LICENSE).
# 交叉编译官方 libFLAC 1.5.0 静态库与 libflac_bench（输出目录不入库）。
[CmdletBinding()]
param(
    [string]$FlacDir = "",
    [string]$BuildDir = "",
    [string]$Ndk = "30.0.16248370",
    [string]$Abi = "arm64-v8a",
    [string]$Platform = "android-34"
)

$ErrorActionPreference = "Stop"
$toolsRoot = Split-Path -Parent $PSScriptRoot
$repoRoot = Split-Path -Parent $toolsRoot
if (-not $FlacDir) { $FlacDir = Join-Path $toolsRoot "official-flac-1.5.0" }
if (-not $BuildDir) { $BuildDir = Join-Path $toolsRoot "flac-build-arm64" }
$FlacDir = (Resolve-Path $FlacDir).Path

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
$ndkRoot = Join-Path $sdk "ndk/$Ndk"
$toolchain = Join-Path $ndkRoot "build/cmake/android.toolchain.cmake"
if (-not (Test-Path $toolchain)) { throw "未找到 NDK $Ndk 工具链文件：$toolchain" }

$oldPath = $env:PATH
try {
    $env:PATH = "$cmakeDir$([IO.Path]::PathSeparator)$oldPath"
    & $cmakeExe -S $FlacDir -B $BuildDir -G Ninja `
        "-DCMAKE_TOOLCHAIN_FILE=$toolchain" `
        "-DANDROID_ABI=$Abi" `
        "-DANDROID_PLATFORM=$Platform" `
        -DCMAKE_BUILD_TYPE=Release `
        -DWITH_OGG=OFF `
        -DBUILD_CXXLIBS=OFF `
        -DBUILD_PROGRAMS=OFF `
        -DBUILD_EXAMPLES=OFF `
        -DBUILD_TESTING=OFF `
        -DBUILD_DOCS=OFF `
        -DINSTALL_MANPAGES=OFF `
        -DINSTALL_PKGCONFIG_MODULES=OFF `
        -DBUILD_SHARED_LIBS=OFF
    if ($LASTEXITCODE -ne 0) { throw "libFLAC CMake 配置失败" }

    & $cmakeExe --build $BuildDir --parallel
    if ($LASTEXITCODE -ne 0) { throw "libFLAC 编译失败" }
} finally {
    $env:PATH = $oldPath
}

$flacLib = Get-ChildItem $BuildDir -Recurse -Filter libFLAC.a | Select-Object -First 1
if (-not $flacLib) { throw "构建目录中未找到 libFLAC.a：$BuildDir" }
$prebuilt = Get-ChildItem (Join-Path $ndkRoot "toolchains/llvm/prebuilt") -Directory | Select-Object -First 1
$apiLevel = $Platform -replace 'android-', ''
$clang = Join-Path $prebuilt.FullName "bin/aarch64-linux-android$apiLevel-clang.cmd"
$outBin = Join-Path $BuildDir "libflac_bench"
& $clang -O3 "-I$(Join-Path $FlacDir 'include')" (Join-Path $PSScriptRoot "libflac_bench.c") $flacLib.FullName -lm -o $outBin
if ($LASTEXITCODE -ne 0) { throw "libflac_bench 编译失败" }

Get-Item $flacLib.FullName, $outBin | Select-Object FullName, Length
