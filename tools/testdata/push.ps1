# Copyright (C) 2026 Evilgodxu. Licensed under AGPL-3.0 (see repository LICENSE).
# 推送夹具到真机；adb 查找顺序：-Adb 参数 → PATH → ANDROID_HOME/ANDROID_SDK_ROOT。
# 默认推到 :core:audio 仪器测试包（targetContext 为 com.yichao.evilgodxu.core.audio.test）的 external files；
# :core:data 播放夹具用 -Package com.yichao.evilgodxu.core.data.test -TargetSubdir playback。
# 卸载或清除目标测试包数据会清空其 external files 目录，重装测试包后需要重推。
[CmdletBinding()]
param(
    [string]$Serial = "",
    [string]$Package = "com.yichao.evilgodxu.core.audio.test",
    [string]$SourceDir = "",
    [string]$TargetSubdir = "bench",
    [string[]]$Include = @("*"),
    [string]$Adb = ""
)

$ErrorActionPreference = "Stop"
if (-not $SourceDir) { $SourceDir = Join-Path $PSScriptRoot "generated" }

$adbPath = $Adb
if (-not $adbPath) {
    $cmd = Get-Command adb -ErrorAction SilentlyContinue
    if ($cmd) { $adbPath = $cmd.Source }
}
if (-not $adbPath) {
    $sdk = if ($env:ANDROID_HOME) { $env:ANDROID_HOME } else { $env:ANDROID_SDK_ROOT }
    if ($sdk) {
        $candidate = Join-Path $sdk "platform-tools/adb.exe"
        if (Test-Path -LiteralPath $candidate) { $adbPath = $candidate }
    }
}
if (-not $adbPath) { throw "未找到 adb，请通过 -Adb 指定路径或配置 ANDROID_HOME" }

$adbArgs = @()
if ($Serial) { $adbArgs += @("-s", $Serial) }
$dest = "/sdcard/Android/data/$Package/files/$TargetSubdir/"

$files = Get-ChildItem -Path $SourceDir -File | Where-Object {
    $Include -contains "*" -or $Include -contains $_.Extension
}
if (-not $files) { throw "没有可推送的夹具：$SourceDir（先运行对应生成脚本或检查 -Include）" }

& $adbPath @adbArgs get-state | Out-Null
if ($LASTEXITCODE -ne 0) { throw "adb 无可用设备（Serial='$Serial'）" }

& $adbPath @adbArgs shell mkdir -p $dest
foreach ($f in $files) {
    # 部分机型直接 push 到 Android/data 会因 FUSE fchown 失败，先落 Download 再 mv
    $tmp = "/sdcard/Download/_bench_push_" + $f.Name
    & $adbPath @adbArgs push $f.FullName $tmp | Out-Null
    if ($LASTEXITCODE -ne 0) { throw "push 失败：$($f.Name)" }
    & $adbPath @adbArgs shell mv $tmp ($dest + $f.Name) | Out-Null
}
& $adbPath @adbArgs shell chmod -R 0777 $dest
& $adbPath @adbArgs shell chmod 2777 ($dest + "..")
& $adbPath @adbArgs shell ls -l $dest
