# Copyright (C) 2026 Evilgodxu. Licensed under AGPL-3.0 (see repository LICENSE).
# 全格式响度/频谱夹具生成入口：转发给跨平台 generate_loudness.py，默认使用合成源。
[CmdletBinding()]
param(
    [switch]$Force,
    [string]$Source = "",
    [double]$Seconds = 120,
    [string]$Ffmpeg = "",
    [string]$MacExe = "",
    [string]$OutDir = ""
)

$ErrorActionPreference = "Stop"
$python = Get-Command python -ErrorAction SilentlyContinue
if (-not $python) { $python = Get-Command py -ErrorAction SilentlyContinue }
if (-not $python) { throw "未找到 Python 3.11+，请安装 Python 并加入 PATH" }

$scriptPath = Join-Path $PSScriptRoot "generate_loudness.py"
$pyArgs = @()
if ($python.Name -eq "py.exe" -or $python.Name -eq "py") { $pyArgs += "-3" }
$pyArgs += @($scriptPath)
if ($Force) { $pyArgs += "--force" }
if ($Source) { $pyArgs += @("--source", $Source) }
if ($Ffmpeg) { $pyArgs += @("--ffmpeg", $Ffmpeg) }
if ($MacExe) { $pyArgs += @("--mac", $MacExe) }
if ($OutDir) { $pyArgs += @("--out-dir", $OutDir) }
$pyArgs += @("--seconds", [string]::Format([Globalization.CultureInfo]::InvariantCulture, "{0}", $Seconds))

& $python.Source @pyArgs
if ($LASTEXITCODE -ne 0) { throw "响度夹具生成失败（退出码 $LASTEXITCODE）" }
