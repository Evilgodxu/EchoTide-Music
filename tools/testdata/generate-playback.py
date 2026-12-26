#!/usr/bin/env python3
# Copyright (C) 2026 Evilgodxu. Licensed under AGPL-3.0 (see repository LICENSE).
"""生成全格式播放回归夹具：同一 15 秒无损片段转成各待测容器与编码。

默认源为确定性合成多音信号（不依赖商业曲目），可用 --source 指定自有无损音频。
APE 仅在提供 --mac / MAC_EXE 时由 15 秒片段单独编码，不再复制整曲 APE。
生成后推到 :core:data 测试目标包 external files 的 playback/ 目录：
  pwsh push.ps1 -Package com.yichao.evilgodxu.core.data.test -SourceDir generated/playback -TargetSubdir playback -Include '*'
"""

from __future__ import annotations

import argparse
import os
import subprocess
import sys
import tempfile
from pathlib import Path

from synth_source import resolve_source
from tool_env import find_ffmpeg

HERE = Path(__file__).resolve().parent

JOBS: list[tuple[str, list[str]]] = [
    ("01-wav-pcm16.wav", ["-c:a", "pcm_s16le"]),
    ("02-wav-pcm24.wav", ["-c:a", "pcm_s24le"]),
    ("03-wav-pcm32.wav", ["-c:a", "pcm_s32le"]),
    ("04-wav-float32.wav", ["-c:a", "pcm_f32le"]),
    ("05-wav-pcm8.wav", ["-c:a", "pcm_u8"]),
    ("06-wav-pcm24-mono.wav", ["-af", "pan=mono|c0=0.5*c0+0.5*c1", "-c:a", "pcm_s24le"]),
    ("07-aiff-pcm8.aiff", ["-c:a", "pcm_s8", "-f", "aiff"]),
    ("08-aiff-pcm16.aiff", ["-c:a", "pcm_s16be", "-f", "aiff"]),
    ("09-aiff-pcm24.aiff", ["-c:a", "pcm_s24be", "-f", "aiff"]),
    ("10-aiff-pcm32.aiff", ["-c:a", "pcm_s32be", "-f", "aiff"]),
    ("11-aifc-sowt16.aifc", ["-c:a", "pcm_s16le", "-f", "aiff"]),
    ("12-aifc-fl32.aifc", ["-c:a", "pcm_f32be", "-f", "aiff"]),
    ("13-aifc-fl64.aifc", ["-c:a", "pcm_f64be", "-f", "aiff"]),
    ("14-aifc-ulaw.aifc", ["-c:a", "pcm_mulaw", "-f", "aiff"]),
    ("15-aifc-alaw.aifc", ["-c:a", "pcm_alaw", "-f", "aiff"]),
    ("16-aifc-ima4.aifc", ["-c:a", "adpcm_ima_qt", "-f", "aiff"]),
    ("17-flac-16.flac", ["-c:a", "flac", "-sample_fmt", "s16"]),
    ("18-flac-24.flac", ["-c:a", "flac", "-sample_fmt", "s32"]),
    ("19-flac-ogg.oga", ["-c:a", "flac", "-f", "ogg"]),
    ("20-alac-16.m4a", ["-c:a", "alac", "-sample_fmt", "s16p"]),
    ("21-alac-24.m4a", ["-c:a", "alac"]),
    ("26-mp3-320.mp3", ["-c:a", "libmp3lame", "-b:a", "320k"]),
    ("27-mp3-128-44k.mp3", ["-ar", "44100", "-c:a", "libmp3lame", "-b:a", "128k"]),
    ("28-opus-128.opus", ["-c:a", "libopus", "-b:a", "128k", "-application", "audio"]),
    ("29-opus-128.mka", ["-c:a", "libopus", "-b:a", "128k", "-application", "audio", "-f", "matroska"]),
    ("30-aac-256.m4a", ["-c:a", "aac", "-b:a", "256k", "-f", "mp4"]),
    ("31-aac-128.aac", ["-c:a", "aac", "-b:a", "128k", "-f", "adts"]),
    ("32-aac-128-3gp.3gp", ["-c:a", "aac", "-b:a", "128k", "-f", "3gp"]),
    ("33-flac-24.mka", ["-c:a", "flac", "-f", "matroska"]),
    ("34-alac-24.mka", ["-c:a", "alac", "-f", "matroska"]),
]

# (输出名, 临时源 WAV 编码, MAC 压缩级别)
APE_JOBS = [
    ("22-ape-16-normal.ape", "pcm_s16le", "-c2000"),
    ("23-ape-24-normal.ape", "pcm_s24le", "-c2000"),
    ("24-ape-24-high.ape", "pcm_s24le", "-c4000"),
    ("25-ape-8-mono.ape", "pcm_u8", "-c2000"),
]


def main() -> int:
    parser = argparse.ArgumentParser(description="生成 15 秒全格式播放测试夹具")
    parser.add_argument("--source", help="源音频路径（默认使用合成多音信号）")
    parser.add_argument("--start", type=float, default=0.0, help="截取起点（秒，默认 0）")
    parser.add_argument("--force", action="store_true", help="覆盖已有输出")
    parser.add_argument("--ffmpeg", help="ffmpeg 路径（默认查 FFMPEG 环境变量与 PATH）")
    parser.add_argument("--mac", help="可选 Monkey's Audio MAC.exe 路径（用于生成 APE）")
    parser.add_argument("--out-dir", type=Path, default=HERE / "generated" / "playback")
    args = parser.parse_args()

    ffmpeg = find_ffmpeg(args.ffmpeg)
    mac = args.mac or os.environ.get("MAC_EXE")
    if mac:
        mac_path = Path(mac).expanduser().resolve()
        if not mac_path.is_file():
            raise FileNotFoundError(f"MAC.exe 不存在：{mac_path}")
        mac = str(mac_path)

    out_dir = args.out_dir.resolve()
    out_dir.mkdir(parents=True, exist_ok=True)
    source = resolve_source(args.source, out_dir / ".cache", seconds=max(20.0, args.start + 20.0))
    trim = ["-ss", str(args.start)] if args.start > 0 else []
    base = [ffmpeg, "-y", "-hide_banner", "-loglevel", "error", *trim, "-i", str(source), "-t", "15",
            "-map_metadata", "-1", "-map_chapters", "-1"]

    failures: list[str] = []
    for name, codec_args in JOBS:
        out = out_dir / name
        if out.exists() and not args.force:
            print(f"跳过已存在：{name}")
            continue
        try:
            subprocess.run([*base, *codec_args, str(out)], check=True)
            print(f"生成：{out.name}（{out.stat().st_size} 字节）")
        except subprocess.CalledProcessError as exc:
            failures.append(name)
            print(f"失败：{name}（ffmpeg 退出码 {exc.returncode}）", file=sys.stderr)

    if mac:
        with tempfile.TemporaryDirectory(prefix="playback-ape-") as tmp:
            wavs: dict[str, Path] = {}
            for _, fmt, _ in APE_JOBS:
                if fmt not in wavs:
                    wav = Path(tmp) / f"clip-{fmt}.wav"
                    subprocess.run([*base, "-c:a", fmt, str(wav)], check=True)
                    wavs[fmt] = wav
            for name, fmt, level in APE_JOBS:
                out = out_dir / name
                if out.exists() and not args.force:
                    print(f"跳过已存在：{name}")
                    continue
                subprocess.run([mac, str(wavs[fmt]), str(out), level], check=True)
                print(f"生成 APE：{name}（{out.stat().st_size} 字节）")
    else:
        print("跳过 APE（4 项）：未提供 --mac / MAC_EXE；其余格式照常生成")

    if failures:
        print(f"共 {len(failures)} 个作业失败：{', '.join(failures)}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
