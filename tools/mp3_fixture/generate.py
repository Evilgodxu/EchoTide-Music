#!/usr/bin/env python3
# Copyright (C) 2026 Evilgodxu. Licensed under AGPL-3.0 (see repository LICENSE).
"""MP3（Layer III）测试夹具生成器。

素材由本脚本按固定公式合成（正弦 + 低幅噪声，可选点击），因此每次运行结果一致；
用 ffmpeg 的 libmp3lame 编码成各档参数，并写 WAV 源样本供互相关对齐。
真机测试不依赖本脚本解析标签：编码器延迟与填充以容器（media3 Format）给的值为准，
再用"裁掉后样本数恰好等于源样本数"这条断言反证容器与本核都没漏、没重。

用法：python tools/mp3_fixture/generate.py [输出目录]
默认输出到 core/audio/src/test/resources/audio/，需 PATH 中的 ffmpeg 含 libmp3lame。
"""

import json
import math
import os
import shutil
import subprocess
import sys
import tempfile
import wave

SECONDS = 2.0
CLICK_HZ = 3


def synth(rate, channels, seconds, clicks=False):
    """确定性素材：两个正弦 + 低幅噪声，可选点击（用于逼出短块）。"""
    count = int(rate * seconds)
    frames = bytearray()
    seed = 12345
    for n in range(count):
        t = n / rate
        left = 0.35 * math.sin(2 * math.pi * 440 * t) + 0.2 * math.sin(2 * math.pi * 3100 * t)
        right = 0.35 * math.sin(2 * math.pi * 554 * t) + 0.15 * math.sin(2 * math.pi * 1700 * t)
        if clicks and n % int(rate / CLICK_HZ) < 64:
            left += 0.6
            right -= 0.6
        for value in (left, right)[:channels]:
            seed = (seed * 1103515245 + 12345) & 0x7FFFFFFF
            noise = ((seed / 0x7FFFFFFF) - 0.5) * 0.004
            sample = max(-1.0, min(1.0, value + noise))
            frames += int(round(sample * 32767)).to_bytes(2, "little", signed=True)
    return bytes(frames)


def write_wav(path, pcm, rate, channels):
    with wave.open(path, "wb") as handle:
        handle.setnchannels(channels)
        handle.setsampwidth(2)
        handle.setframerate(rate)
        handle.writeframes(pcm)


def encode(source_wav, out_path, bitrate=None, vbr_quality=None):
    ffmpeg = shutil.which("ffmpeg") or os.environ.get("FFMPEG")
    if not ffmpeg:
        raise SystemExit("找不到 ffmpeg，请加入 PATH 或设置 FFMPEG 环境变量")
    args = [ffmpeg, "-y", "-loglevel", "error", "-i", source_wav,
            "-c:a", "libmp3lame", "-map_metadata", "-1"]
    if vbr_quality is None:
        args += ["-b:a", f"{bitrate}k"]
    else:
        args += ["-q:a", str(vbr_quality)]
    subprocess.run(args + [out_path], check=True)


def main():
    out_dir = sys.argv[1] if len(sys.argv) > 1 else os.path.normpath(os.path.join(
        os.path.dirname(os.path.abspath(__file__)), "..", "..",
        "core", "audio", "src", "test", "resources", "audio",
    ))
    os.makedirs(out_dir, exist_ok=True)

    # (文件名, 采样率, 声道, 码率 kbps, 是否点击, VBR 质量)
    cases = [
        ("mp3-m1-44100-joint-cbr128.mp3", 44100, 2, 128, False, None),
        ("mp3-m1-48000-stereo-cbr320.mp3", 48000, 2, 320, False, None),
        ("mp3-m1-32000-mono-cbr32.mp3", 32000, 1, 32, False, None),
        ("mp3-m1-44100-transients.mp3", 44100, 2, 128, True, None),
        ("mp3-m1-44100-bass-transient.mp3", 44100, 2, 64, True, None),
        ("mp3-m1-44100-vbr-v6.mp3", 44100, 2, None, False, 6),
        ("mp3-m2-22050-stereo-cbr64.mp3", 22050, 2, 64, False, None),
        ("mp3-m2-24000-mono-cbr48.mp3", 24000, 1, 48, False, None),
        ("mp3-m25-11025-stereo-cbr32.mp3", 11025, 2, 32, False, None),
        ("mp3-m25-8000-mono-cbr16.mp3", 8000, 1, 16, False, None),
    ]

    metadata = {}
    temp_dir = tempfile.mkdtemp(prefix="mp3fixture-")
    for name, rate, channels, bitrate, clicks, vbr in cases:
        pcm = synth(rate, channels, SECONDS, clicks=clicks)
        source_wav = os.path.join(temp_dir, name.replace(".mp3", ".wav"))
        write_wav(source_wav, pcm, rate, channels)
        out_path = os.path.join(out_dir, name)
        encode(source_wav, out_path, bitrate=bitrate, vbr_quality=vbr)
        metadata[name] = {
            "sampleRate": rate,
            "channelCount": channels,
            "bitrateKbps": bitrate if vbr is None else -1,
            "sourceSamples": len(pcm) // (2 * channels),
            "bytes": os.path.getsize(out_path),
        }
        print(f"{name}: {metadata[name]['bytes']} B")

    # 截断负例：末帧缺 3 字节
    full = open(os.path.join(out_dir, cases[0][0]), "rb").read()
    with open(os.path.join(out_dir, "mp3-truncated.mp3"), "wb") as handle:
        handle.write(full[:-3])
    metadata["mp3-truncated.mp3"] = dict(metadata[cases[0][0]], bytes=len(full) - 3)

    # gapless：独立 1 秒素材与源 PCM，测试据此反证首尾裁剪不漏不重
    gapless_pcm = synth(44100, 2, 1.0)
    with open(os.path.join(out_dir, "mp3-gapless-source.pcm"), "wb") as handle:
        handle.write(gapless_pcm)
    gapless_wav = os.path.join(temp_dir, "gapless.wav")
    write_wav(gapless_wav, gapless_pcm, 44100, 2)
    encode(gapless_wav, os.path.join(out_dir, "mp3-gapless.mp3"), bitrate=128)
    metadata["mp3-gapless.mp3"] = {
        "sampleRate": 44100,
        "channelCount": 2,
        "bitrateKbps": 128,
        "sourceSamples": len(gapless_pcm) // 4,
        "bytes": os.path.getsize(os.path.join(out_dir, "mp3-gapless.mp3")),
        "sourcePcm": "mp3-gapless-source.pcm",
    }
    print(f"mp3-gapless.mp3: source={metadata['mp3-gapless.mp3']['sourceSamples']} 样本")

    with open(os.path.join(out_dir, "mp3-fixtures.json"), "w", encoding="utf-8") as handle:
        json.dump(metadata, handle, ensure_ascii=False, indent=2, sort_keys=True)
        handle.write("\n")


if __name__ == "__main__":
    main()
