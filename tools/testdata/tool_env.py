#!/usr/bin/env python3
# Copyright (C) 2026 Evilgodxu. Licensed under AGPL-3.0 (see repository LICENSE).
"""跨平台外部工具查找：显式参数 → 环境变量 → PATH → Android SDK 目录。"""

from __future__ import annotations

import os
import shutil
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]


def _as_executable(value: str | None) -> str | None:
    if not value or not value.strip():
        return None
    candidate = Path(value.strip()).expanduser()
    if candidate.is_file():
        return str(candidate.resolve())
    return shutil.which(value.strip())


def find_sdk_dir(explicit: str | None = None) -> Path | None:
    explicit_value = _as_path(explicit)
    if explicit_value:
        return explicit_value
    for env_name in ("ANDROID_HOME", "ANDROID_SDK_ROOT"):
        path = _as_path(os.environ.get(env_name))
        if path:
            return path
    local_properties = REPO_ROOT / "local.properties"
    if local_properties.is_file():
        for raw_line in local_properties.read_text(encoding="utf-8", errors="ignore").splitlines():
            line = raw_line.strip()
            if line.startswith("sdk.dir="):
                raw_value = line.split("=", 1)[1].strip()
                value = raw_value.replace("\\:", ":").replace("\\\\", "\\")
                path = _as_path(value)
                if path:
                    return path
    return None


def _as_path(value: str | None) -> Path | None:
    if not value or not value.strip():
        return None
    path = Path(value.strip()).expanduser()
    return path.resolve() if path.is_dir() else None


def find_ffmpeg(explicit: str | None = None) -> str:
    found = _as_executable(explicit) or _as_executable(os.environ.get("FFMPEG")) or shutil.which("ffmpeg")
    if not found:
        raise FileNotFoundError(
            "未找到 ffmpeg。请通过 --ffmpeg 指定路径或设置 FFMPEG 环境变量，"
            "或将带 libopus/libmp3lame 的 ffmpeg 加入 PATH。"
        )
    return found


def find_adb(explicit: str | None = None) -> str:
    found = _as_executable(explicit) or _as_executable(os.environ.get("ADB")) or shutil.which("adb")
    if found:
        return found
    sdk_dir = find_sdk_dir()
    if sdk_dir:
        for name in ("adb.exe", "adb"):
            candidate = sdk_dir / "platform-tools" / name
            if candidate.is_file():
                return str(candidate)
    raise FileNotFoundError("未找到 adb。请通过 --adb 指定路径、设置 ADB 环境变量或配置 ANDROID_HOME。")
