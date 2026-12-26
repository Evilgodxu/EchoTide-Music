#!/usr/bin/env python3
# Copyright (C) 2026 Evilgodxu. Licensed under AGPL-3.0 (see repository LICENSE).
"""确定性合成测试源：全部信号由数学公式生成，不引用任何第三方录音或商业曲目。"""

from __future__ import annotations

import argparse
import math
import wave
from pathlib import Path
from typing import Sequence

RATE = 48_000
CHANNELS = 2
CYCLE_SECONDS = 12

# 四组整数 Hz 和弦在 12 秒整周期边界连续，切点加短淡入淡出避免咔哒声
CHORDS = (
    (196, 247, 294),
    (220, 277, 330),
    (247, 311, 370),
    (233, 294, 349),
)


def write_synthetic_wav(path: Path, seconds: float = 60.0, rate: int = RATE, bits: int = 24) -> Path:
    """写 48 kHz 立体声 24 bit WAV；12 秒周期块只算一次，长源直接复用字节块。"""
    path.parent.mkdir(parents=True, exist_ok=True)
    cycle_frames = rate * CYCLE_SECONDS
    seg_frames = cycle_frames // len(CHORDS)
    fade_frames = int(rate * 0.015)
    max_value = (1 << (bits - 1)) - 1
    bytes_per_frame = 3 * CHANNELS

    block = bytearray(cycle_frames * bytes_per_frame)
    seed = 0x5EED2026
    offset = 0
    for n in range(cycle_frames):
        seg_index = n // seg_frames
        seg_pos = n % seg_frames
        fade_in = min(1.0, (seg_pos + 1) / fade_frames)
        fade_out = min(1.0, (seg_frames - seg_pos) / fade_frames)
        envelope = min(fade_in, fade_out)
        beat_pos = n % int(rate * 0.5)
        perc_env = max(0.0, 1.0 - beat_pos / (rate * 0.06))
        seed = (seed * 1103515245 + 12345) & 0x7FFFFFFF
        noise = (seed / 0x7FFFFFFF - 0.5) * 0.16 * perc_env

        t = n / rate
        freqs = CHORDS[seg_index]
        base = sum(math.sin(2.0 * math.pi * f * t) for f in freqs) / len(freqs)
        bass = math.sin(2.0 * math.pi * (freqs[0] // 2) * t) * 0.35
        pan = 0.18 * math.sin(2.0 * math.pi * (n // cycle_frames + 1) * (n / cycle_frames))

        left = max(-0.95, min(0.95, (0.48 * base * envelope + bass * 0.5 * envelope + noise) * (1.0 - pan)))
        right = max(-0.95, min(0.95, (0.48 * base * envelope + bass * 0.5 * envelope - noise) * (1.0 + pan)))
        block[offset:offset + 3] = int(round(left * max_value)).to_bytes(3, "little", signed=True)
        block[offset + 3:offset + 6] = int(round(right * max_value)).to_bytes(3, "little", signed=True)
        offset += 6

    total_frames = int(rate * seconds)
    cycle_bytes = bytes(block)
    with wave.open(str(path), "wb") as wav:
        wav.setnchannels(CHANNELS)
        wav.setsampwidth(3)
        wav.setframerate(rate)
        remaining = total_frames
        while remaining > 0:
            take = min(cycle_frames, remaining)
            wav.writeframesraw(cycle_bytes[:take * bytes_per_frame])
            remaining -= take
    return path


def bs1770_stereo_sine_amplitude(lufs: float) -> float:
    """ITU-R BS.1770-4 立体声同相 1 kHz 正弦的峰值幅度（线性满幅为 1.0）。

    两声道均方值相加为 A²，而 K 加权在 1 kHz 处的 +0.691 dB 增益恰好抵消公式的 -0.691 dB 偏置，
    故积分响度满足 LUFS = 20·log10(A)（与 FFmpeg ebur128 实测一致）。
    """
    return 10.0 ** (lufs / 20.0)


def write_r128_sine_wav(path: Path, lufs: float = -23.0, seconds: float = 30.0, rate: int = 48_000) -> Path:
    """写标准 1 kHz 立体声校准正弦 24 bit WAV，用于直接校验响度计读数。"""
    amplitude = bs1770_stereo_sine_amplitude(lufs)
    if amplitude >= 0.99:
        raise ValueError(f"响度过高导致幅度接近满幅：{lufs} LUFS")
    path.parent.mkdir(parents=True, exist_ok=True)
    block_frames = rate // 10  # 1 kHz 在 0.1 s 内恰含 100 个整周期
    block = bytearray(block_frames * 6)
    max_value = (1 << 23) - 1
    for i in range(block_frames):
        value = int(round(amplitude * math.sin(2.0 * math.pi * 1000.0 * i / rate) * max_value))
        raw = value.to_bytes(3, "little", signed=True)
        offset = i * 6
        block[offset:offset + 3] = raw
        block[offset + 3:offset + 6] = raw
    repeats = round(seconds * 10)
    with wave.open(str(path), "wb") as wav:
        wav.setnchannels(2)
        wav.setsampwidth(3)
        wav.setframerate(rate)
        wav.writeframes(bytes(block) * repeats)
    return path


def write_tone_wav(
    path: Path,
    channel_freqs_per_segment: Sequence[Sequence[Sequence[float]]],
    segment_seconds: float,
    *,
    rate: int = 48_000,
    bits: int = 16,
    amplitude: float = 0.4,
) -> Path:
    """按 0.1 s 周期块写多声道分段纯音 WAV。

    每个元素对应一段各声道要混音的频率元组（频率需为 10 Hz 的整数倍以保证 0.1 s 精确周期），
    每段时长须为 0.1 s 的整数倍；块只算一次再整块重复，生成速度快且逐样本确定。
    """
    if not channel_freqs_per_segment:
        raise ValueError("channel_freqs_per_segment 不能为空")
    channels = len(channel_freqs_per_segment[0])
    if channels < 1:
        raise ValueError("声道数必须大于 0")
    repeats_per_segment = round(segment_seconds * 10)
    if repeats_per_segment <= 0 or abs(segment_seconds * 10 - repeats_per_segment) > 1e-6:
        raise ValueError(f"segment_seconds 必须是 0.1 s 的整数倍：{segment_seconds}")

    sampwidth = bits // 8
    max_value = (1 << (bits - 1)) - 1
    block_frames = rate // 10
    bytes_per_frame = channels * sampwidth

    path.parent.mkdir(parents=True, exist_ok=True)
    with wave.open(str(path), "wb") as wav:
        wav.setnchannels(channels)
        wav.setsampwidth(sampwidth)
        wav.setframerate(rate)
        for channel_freqs in channel_freqs_per_segment:
            if len(channel_freqs) != channels:
                raise ValueError("各段的声道数必须一致")
            for ch_freqs in channel_freqs:
                if not isinstance(ch_freqs, (tuple, list)):
                    raise ValueError("每个声道的频率必须是元组/列表")
                for freq in ch_freqs:
                    if abs(freq * 0.1 - round(freq * 0.1)) > 1e-6:
                        raise ValueError(f"频率须为 10 Hz 的整数倍以保证周期无缝：{freq}")
            seg_block = bytearray(block_frames * bytes_per_frame)
            for n in range(block_frames):
                t = n / rate
                frame_offset = n * bytes_per_frame
                for ch in range(channels):
                    freqs = channel_freqs[ch]
                    value = sum(math.sin(2.0 * math.pi * f * t) for f in freqs) / max(1, len(freqs))
                    scaled = max(-0.95, min(0.95, value * amplitude)) * max_value
                    seg_block[frame_offset + ch * sampwidth:frame_offset + (ch + 1) * sampwidth] = int(
                        round(scaled)
                    ).to_bytes(sampwidth, "little", signed=True)
            wav.writeframesraw(bytes(seg_block) * repeats_per_segment)
    return path


def resolve_source(source: str | None, work_dir: Path, seconds: float = 60.0) -> Path:
    if source:
        path = Path(source).expanduser().resolve()
        if not path.is_file():
            raise FileNotFoundError(f"指定的源音频不存在：{path}")
        return path
    return write_synthetic_wav(work_dir / "synthetic-source.wav", seconds=seconds)


def main() -> int:
    parser = argparse.ArgumentParser(description="生成确定性合成测试源 WAV（不依赖外部歌曲）")
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--seconds", type=float, default=60.0)
    parser.add_argument(
        "--lufs",
        type=float,
        help="指定后改为输出标准 BS.1770 1 kHz 立体声正弦（目标积分响度 LUFS），而非多音和弦源",
    )
    args = parser.parse_args()
    out = args.out.resolve()
    if args.lufs is not None:
        write_r128_sine_wav(out, lufs=args.lufs, seconds=args.seconds)
        print(f"生成 R128 校准正弦：{out}（目标 {args.lufs} LUFS，{out.stat().st_size} 字节）")
    else:
        write_synthetic_wav(out, args.seconds)
        print(f"生成合成源：{out}（{out.stat().st_size} 字节）")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
