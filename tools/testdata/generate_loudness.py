#!/usr/bin/env python3
# Copyright (C) 2026 Evilgodxu. Licensed under AGPL-3.0 (see repository LICENSE).
"""全格式响度/频谱夹具生成器。

默认使用确定性合成源，不依赖外部歌曲；可通过 --source 换成自有无损音频做对照基准。
APE 编码器 MAC.exe 不随仓库分发，仅在显式传入 --mac 或设置 MAC_EXE 时生成 APE；
HE-AAC 需外部编码器，不在默认 ffmpeg 作业里伪造或从个人设备拉取。
"""

from __future__ import annotations

import argparse
import os
import subprocess
import sys
import tempfile
from pathlib import Path

from synth_source import resolve_source, write_r128_sine_wav
from tool_env import find_ffmpeg

HERE = Path(__file__).resolve().parent

# (文件名, ffmpeg 编码参数列表)
JOBS: list[tuple[str, list[str]]] = [
    ("01-WAV-24bit.wav", ["-c:a", "pcm_s24le"]),
    ("02-WAV-16bit.wav", ["-c:a", "pcm_s16le"]),
    ("03-WAV-float32.wav", ["-c:a", "pcm_f32le"]),
    ("04-WAV-32bit.wav", ["-c:a", "pcm_s32le"]),
    ("05-FLAC-24bit.flac", ["-c:a", "flac", "-sample_fmt", "s32"]),
    ("06-FLAC-16bit.flac", ["-c:a", "flac", "-sample_fmt", "s16"]),
    ("07-MP3-320k.mp3", ["-c:a", "libmp3lame", "-b:a", "320k"]),
    ("08-Opus-128k.opus", ["-c:a", "libopus", "-b:a", "128k"]),
    ("09-Vorbis-q6.ogg", ["-c:a", "libvorbis", "-q:a", "6"]),
    ("10-ALAC.m4a", ["-c:a", "alac"]),
    ("11-AAC-LC-256k.m4a", ["-c:a", "aac", "-b:a", "256k", "-f", "mp4"]),
    ("12-AAC-LC-128k.aac", ["-c:a", "aac", "-b:a", "128k", "-f", "adts"]),
    ("13-AAC-LC-128k-44k.aac", ["-ar", "44100", "-c:a", "aac", "-b:a", "128k", "-f", "adts"]),
    ("14-FLAC-ogg.oga", ["-c:a", "flac", "-f", "ogg"]),
    ("15-Opus-128k.mka", ["-c:a", "libopus", "-b:a", "128k", "-f", "matroska"]),
    ("16-AAC-128k.3gp", ["-c:a", "aac", "-b:a", "128k", "-f", "3gp"]),
    ("18-Opus-256k.opus", ["-c:a", "libopus", "-b:a", "256k", "-vbr", "on", "-application", "audio"]),
    ("20-WAV-mono-24bit.wav", ["-af", "pan=mono|c0=0.5*c0+0.5*c1", "-c:a", "pcm_s24le"]),
    ("21-FLAC-mono.flac", ["-af", "pan=mono|c0=0.5*c0+0.5*c1", "-c:a", "flac", "-sample_fmt", "s32"]),
    ("22-MP3-mono-320k.mp3", ["-af", "pan=mono|c0=0.5*c0+0.5*c1", "-c:a", "libmp3lame", "-b:a", "320k"]),
    ("23-Opus-mono-64k.opus", ["-af", "pan=mono|c0=0.5*c0+0.5*c1", "-c:a", "libopus", "-b:a", "64k"]),
    ("24-AAC-LC-mono-128k.m4a", ["-af", "pan=mono|c0=0.5*c0+0.5*c1", "-c:a", "aac", "-b:a", "128k"]),
    ("40-AIFF-8bit.aiff", ["-c:a", "pcm_s8", "-f", "aiff"]),
    ("41-AIFF-16bit.aiff", ["-c:a", "pcm_s16be", "-f", "aiff"]),
    ("42-AIFF-24bit.aiff", ["-c:a", "pcm_s24be", "-f", "aiff"]),
    ("43-AIFF-32bit.aiff", ["-c:a", "pcm_s32be", "-f", "aiff"]),
    ("44-AIFC-sowt16.aifc", ["-c:a", "pcm_s16le", "-f", "aiff"]),
    ("45-AIFC-fl32.aifc", ["-c:a", "pcm_f32be", "-f", "aiff"]),
    ("46-AIFC-fl64.aifc", ["-c:a", "pcm_f64be", "-f", "aiff"]),
    ("47-AIFC-ulaw.aifc", ["-c:a", "pcm_mulaw", "-f", "aiff"]),
    ("48-AIFC-alaw.aifc", ["-c:a", "pcm_alaw", "-f", "aiff"]),
    ("49-AIFC-ima4.aifc", ["-c:a", "adpcm_ima_qt", "-f", "aiff"]),
]

ID3_TAG = bytes([
    0x49, 0x44, 0x33, 0x03, 0x00, 0x00, 0x00, 0x00, 0x00, 0x0B,
    0x54, 0x49, 0x54, 0x32, 0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x78,
])


def run_ffmpeg(ffmpeg: str, args: list[str]) -> None:
    subprocess.run([ffmpeg, "-y", "-hide_banner", "-loglevel", "error", *args], check=True)


def encode_ape_variants(mac: str, ffmpeg: str, source: Path, out_dir: Path, force: bool, tmp: Path) -> list[str]:
    specs = [
        ("50-APE-16bit-normal.ape", "pcm_s16le", "2", "-c2000"),
        ("51-APE-24bit-normal.ape", "pcm_s24le", None, "-c2000"),
        ("52-APE-16bit-mono.ape", "pcm_s16le", "1", "-c2000"),
        ("53-APE-8bit-mono.ape", "pcm_u8", "1", "-c2000"),
        ("54-APE-24bit-high.ape", "pcm_s24le", None, "-c4000"),
    ]
    inputs: dict[str, Path] = {}
    for _, fmt, channels, _ in specs:
        key = f"{fmt}-{channels}"
        if key not in inputs:
            wav = tmp / f"mac-input-{key}.wav"
            args = ["-i", str(source)]
            if channels:
                args += ["-ac", channels]
            args += ["-c:a", fmt, str(wav)]
            run_ffmpeg(ffmpeg, args)
            inputs[key] = wav
    written = []
    for name, fmt, channels, level in specs:
        target = out_dir / name
        if target.exists() and not force:
            print(f"跳过已存在：{name}")
            continue
        subprocess.run([mac, str(inputs[f"{fmt}-{channels}"]), str(target), level], check=True)
        written.append(name)
        print(f"生成 APE：{name}（{target.stat().st_size} 字节）")
    return written


def main() -> int:
    parser = argparse.ArgumentParser(description="生成全格式响度/频谱测试夹具")
    parser.add_argument("--source", help="自有源音频路径（默认使用合成多音信号）")
    parser.add_argument("--seconds", type=float, default=120.0, help="合成源时长（秒，默认 120）")
    parser.add_argument("--force", action="store_true", help="覆盖已有输出")
    parser.add_argument("--ffmpeg", help="ffmpeg 路径（默认查 FFMPEG 环境变量与 PATH）")
    parser.add_argument("--mac", help="可选 Monkey's Audio MAC.exe 路径（用于生成 APE）")
    parser.add_argument("--out-dir", type=Path, default=HERE / "generated" / "loudness")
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
    source = resolve_source(args.source, out_dir / ".cache", seconds=args.seconds)
    base = ["-i", str(source), "-map_metadata", "-1", "-map_chapters", "-1"]

    failures: list[str] = []
    for name, codec_args in JOBS:
        target = out_dir / name
        if target.exists() and not args.force:
            print(f"跳过已存在：{name}")
            continue
        try:
            run_ffmpeg(ffmpeg, [*base, *codec_args, str(target)])
            print(f"生成：{name}（{target.stat().st_size} 字节）")
        except subprocess.CalledProcessError as exc:
            failures.append(name)
            print(f"失败：{name}（ffmpeg 退出码 {exc.returncode}）", file=sys.stderr)

    plain_aac = out_dir / "12-AAC-LC-128k.aac"
    tagged = out_dir / "17-AAC-LC-128k-id3.aac"
    if plain_aac.is_file() and (args.force or not tagged.exists()):
        tagged.write_bytes(ID3_TAG + plain_aac.read_bytes())
        print(f"生成：{tagged.name}（{tagged.stat().st_size} 字节）")

    # ITU-R BS.1770 标准 1 kHz 立体声校准正弦：用于直接核对积分响度目标（-23 / -10 LUFS）
    for name, target_lufs in (("r128-1k-stereo-m23lufs.wav", -23.0), ("r128-1k-stereo-m10lufs.wav", -10.0)):
        cal_target = out_dir / name
        if args.force or not cal_target.exists():
            write_r128_sine_wav(cal_target, lufs=target_lufs, seconds=30.0)
            print(f"生成 R128 校准正弦：{name}（目标 {target_lufs} LUFS）")

    if mac:
        with tempfile.TemporaryDirectory(prefix="echotide-ape-") as tmp:
            encode_ape_variants(mac, ffmpeg, source, out_dir, args.force, Path(tmp))
    else:
        print("跳过 APE：未提供 --mac / MAC_EXE（Monkey's Audio 编码器许可非开源，不随仓库分发）")

    if failures:
        print(f"共 {len(failures)} 个作业失败：{', '.join(failures)}", file=sys.stderr)
        return 1
    print(f"夹具目录：{out_dir}（可用 -Include 或 push.ps1 按需推真机）")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
