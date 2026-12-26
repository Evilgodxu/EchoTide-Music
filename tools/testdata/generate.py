#!/usr/bin/env python3
# Copyright (C) 2026 Evilgodxu. Licensed under AGPL-3.0 (see repository LICENSE).
"""生成频谱、端到端与无损对照用的标准合成夹具（输出到 generated/ 根目录，对应真机 bench/）。

所有音频均由整数频率正弦公式合成（无第三方录音版权）：
1. 五频顺序正弦（200 / 1 kHz / 4 kHz / 8 kHz / 16 kHz，48 kHz 立体声）：
   - tone-36s.opus（36s，Opus 128k）、spectrum-tone-120s.opus（120s，Opus 128k）
   - tone-120s.m4a（120s，AAC-LC 128k）、tone-120s.opus（120s，Opus 128k）
2. 三组无损 FLAC/ALAC 对照对（同一临时 WAV 编码两次，保证解码后 PCM 逐位一致）：
   - tone-120s.flac / tone-120s-alac.m4a：16 bit / 44.1 kHz 立体声，120 s（常规帧）
   - hires-60s.flac / hires-60s-alac.m4a：24 bit / 96 kHz 立体声，60 s（单帧 PCM > 64 KB）
   - multi-60s.flac / multi-60s-alac.m4a：24 bit / 48 kHz 5.1 六声道，60 s（声道数不为 2）

依赖 Python 3.11+ 与带 libopus / aac / flac / alac 编码器的 ffmpeg。
默认不覆盖已有文件；确需重建时加 --force。
"""

from __future__ import annotations

import argparse
import subprocess
import tempfile
from pathlib import Path

from synth_source import write_tone_wav
from tool_env import find_ffmpeg

HERE = Path(__file__).resolve().parent
FIVE_TONES = (200.0, 1_000.0, 4_000.0, 8_000.0, 16_000.0)

# 频率矩阵统一用元组，便于直接作 WAV 缓存键复用同一份输入
FIVE_TONE_STEREO_SEQ = tuple(((freq,), (freq,)) for freq in FIVE_TONES)
STEREO_MIX = ((FIVE_TONES, FIVE_TONES),)
CH6_SINGLE_TONES = ((80.0,), (120.0,), (160.0,), (40.0,), (220.0,), (260.0,))
CH6_SEGMENTS = (CH6_SINGLE_TONES,)

# 输出名 -> (ffmpeg 编码参数, 每段秒数, 每段各声道频率元组, 采样率, 位深, 幅度)
Job = tuple[list[str], float, tuple, int, int, float]
JOBS: dict[str, Job] = {
    "tone-36s.opus": (
        ["-c:a", "libopus", "-b:a", "128k", "-application", "audio"], 7.2,
        FIVE_TONE_STEREO_SEQ, 48_000, 16, 0.5,
    ),
    "spectrum-tone-120s.opus": (
        ["-c:a", "libopus", "-b:a", "128k", "-application", "audio"], 24.0,
        FIVE_TONE_STEREO_SEQ, 48_000, 16, 0.5,
    ),
    "tone-120s.opus": (
        ["-c:a", "libopus", "-b:a", "128k", "-application", "audio"], 24.0,
        FIVE_TONE_STEREO_SEQ, 48_000, 16, 0.5,
    ),
    "tone-120s.m4a": (
        ["-c:a", "aac", "-b:a", "128k", "-movflags", "+faststart"], 24.0,
        FIVE_TONE_STEREO_SEQ, 48_000, 16, 0.5,
    ),
    "tone-120s.flac": (
        ["-c:a", "flac", "-sample_fmt", "s16"], 120.0, STEREO_MIX, 44_100, 16, 0.45,
    ),
    "tone-120s-alac.m4a": (
        ["-c:a", "alac", "-sample_fmt", "s16p"], 120.0, STEREO_MIX, 44_100, 16, 0.45,
    ),
    "hires-60s.flac": (
        ["-c:a", "flac", "-sample_fmt", "s32"], 60.0, STEREO_MIX, 96_000, 24, 0.4,
    ),
    "hires-60s-alac.m4a": (
        ["-c:a", "alac", "-sample_fmt", "s32p"], 60.0, STEREO_MIX, 96_000, 24, 0.4,
    ),
    "multi-60s.flac": (
        ["-c:a", "flac", "-sample_fmt", "s32"], 60.0, CH6_SEGMENTS, 48_000, 24, 0.2,
    ),
    "multi-60s-alac.m4a": (
        ["-c:a", "alac", "-sample_fmt", "s32p"], 60.0, CH6_SEGMENTS, 48_000, 24, 0.2,
    ),
}


def main() -> int:
    parser = argparse.ArgumentParser(description="生成标准合成频谱与无损对照夹具")
    parser.add_argument("--force", action="store_true", help="覆盖已有输出")
    parser.add_argument("--ffmpeg", help="ffmpeg 可执行文件路径（默认查 FFMPEG 环境变量与 PATH）")
    parser.add_argument("--out-dir", type=Path, default=HERE / "generated")
    args = parser.parse_args()

    ffmpeg = find_ffmpeg(args.ffmpeg)
    out_dir = args.out_dir.resolve()
    out_dir.mkdir(parents=True, exist_ok=True)

    with tempfile.TemporaryDirectory(prefix="echotide-tone-") as tmp:
        wav_cache: dict[tuple, Path] = {}
        for name, (codec_args, segment_seconds, channel_freqs, rate, bits, amplitude) in JOBS.items():
            out = out_dir / name
            if out.exists() and not args.force:
                print(f"跳过已存在：{out}")
                continue
            key = (segment_seconds, channel_freqs, rate, bits, amplitude)
            wav_path = wav_cache.get(key)
            if wav_path is None:
                wav_path = Path(tmp) / f"source-{len(wav_cache)}.wav"
                write_tone_wav(wav_path, channel_freqs, segment_seconds, rate=rate, bits=bits, amplitude=amplitude)
                wav_cache[key] = wav_path
            subprocess.run(
                [ffmpeg, "-y", "-loglevel", "error", "-i", str(wav_path), "-map_metadata", "-1", *codec_args, str(out)],
                check=True,
            )
            print(f"生成：{out.name}（{out.stat().st_size} 字节）")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
