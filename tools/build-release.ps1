# Copyright (C) 2026 Evilgodxu. Licensed under AGPL-3.0 (see LICENSE).
# 发布构建：一次产出两个 APK。
#
# 标准版是 release 构建类型（不含自研有损核），Full 版是 fullRelease 构建类型（编入 MP3 / Opus / AAC 自研核）。
# 两个变体有各自独立的 CMake 与 APK 输出目录，单次 Gradle 调用即可并行构建，互不清除。
# 签名、版本号、版本码相同，可互相覆盖安装。
#
# 用法：tools/build-release.ps1            （两个都建，走 :app:assembleReleaseAll）
#       tools/build-release.ps1 -Only full / -Only lean
[CmdletBinding()]
param(
    [ValidateSet("both", "lean", "full")]
    [string]$Only = "both"
)

$ErrorActionPreference = "Stop"

$root = Split-Path -Parent $PSScriptRoot
$gradlew = Join-Path $root "gradlew.bat"

# 版本名从构建脚本读，避免与 gradle 里的定义分成两处
$buildScript = Get-Content (Join-Path $root "app/build.gradle.kts") -Raw
$match = [regex]::Match($buildScript, 'versionName\s*=\s*"([^"]+)"')
if (-not $match.Success) { throw "app/build.gradle.kts 里找不到 versionName" }
$version = $match.Groups[1].Value

$leanApk = Join-Path $root "app/build/outputs/apk/release/EchoTideMusic-$version-arm64-v8a.apk"
$fullApk = Join-Path $root "app/build/outputs/apk/fullRelease/EchoTideMusic-$version-full-arm64-v8a.apk"

function Get-CodecLibSize([string]$apkPath) {
    Add-Type -AssemblyName System.IO.Compression.FileSystem
    $zip = [System.IO.Compression.ZipFile]::OpenRead($apkPath)
    try {
        $entry = $zip.GetEntry("lib/arm64-v8a/libechotide_codec.so")
        if ($null -eq $entry) { throw "$apkPath 里没有 libechotide_codec.so" }
        return $entry.Length
    } finally {
        $zip.Dispose()
    }
}

[string[]]$tasks = switch ($Only) {
    "both" { @(":app:assembleReleaseAll") }
    "lean" { @(":app:assembleRelease") }
    "full" { @(":app:assembleFullRelease") }
}

Write-Host "==> 构建发布变体：$($tasks -join ', ')"
& $gradlew @tasks --console=plain
if ($LASTEXITCODE -ne 0) { throw "发布构建失败（退出码 $LASTEXITCODE）" }

$sizeLean = $null
$sizeFull = $null
if ($Only -ne "full") {
    if (-not (Test-Path -LiteralPath $leanApk)) { throw "没有产出标准版 APK：$leanApk" }
    $sizeLean = Get-CodecLibSize $leanApk
    Write-Host ("==> 标准版：{0}（解码库 {1} 字节）" -f (Split-Path -Leaf $leanApk), $sizeLean)
}
if ($Only -ne "lean") {
    if (-not (Test-Path -LiteralPath $fullApk)) { throw "没有产出 Full 版 APK：$fullApk" }
    $sizeFull = Get-CodecLibSize $fullApk
    Write-Host ("==> full 版：{0}（解码库 {1} 字节）" -f (Split-Path -Leaf $fullApk), $sizeFull)
}
if ($null -ne $sizeLean -and $null -ne $sizeFull -and $sizeFull -le $sizeLean) {
    throw "有损核开关没生效：full 版解码库 $sizeFull 字节不大于标准版 $sizeLean 字节"
}

@($leanApk, $fullApk) |
    Where-Object { Test-Path -LiteralPath $_ } |
    ForEach-Object { Get-Item -LiteralPath $_ } |
    Select-Object FullName, Length, LastWriteTime |
    Format-Table -AutoSize
