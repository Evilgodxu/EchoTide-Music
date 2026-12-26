#!/usr/bin/env python3
# Copyright (C) 2026 Evilgodxu. Licensed under AGPL-3.0 (see repository LICENSE).
"""tools 下开源脚本的零第三方依赖自测：python -m unittest discover -s tools/tests -v"""

from __future__ import annotations

import hashlib
import struct
import sys
import tempfile
import unittest
import wave
from pathlib import Path

TOOLS = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(TOOLS / "testdata"))
sys.path.insert(0, str(TOOLS / "opus-bench"))
sys.path.insert(0, str(TOOLS / "apk-optimizer"))

from synth_source import bs1770_stereo_sine_amplitude, write_r128_sine_wav, write_synthetic_wav  # noqa: E402
from generate import JOBS as BENCH_JOBS  # noqa: E402
from ogg_to_bit import extract_opus_packets  # noqa: E402
from apkopt.cli import _DEFAULT_RELEASE_DIRS  # noqa: E402


def make_page(packets: list[bytes], sequence: int) -> bytes:
    segments = bytes(len(p) for p in packets)
    header = b"OggS" + bytes([0, 2 if sequence == 0 else 0]) + struct.pack("<qIIi", 0, 1, sequence, 0)
    return header + bytes([len(packets)]) + segments + b"".join(packets)


class ToolsTests(unittest.TestCase):
    def test_synthetic_wav_is_deterministic_24bit_stereo(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            a = write_synthetic_wav(Path(tmp) / "a.wav", seconds=1.0)
            b = write_synthetic_wav(Path(tmp) / "b.wav", seconds=1.0)
            self.assertEqual(hashlib.sha256(a.read_bytes()).hexdigest(), hashlib.sha256(b.read_bytes()).hexdigest())
            with wave.open(str(a), "rb") as wav:
                self.assertEqual(wav.getnchannels(), 2)
                self.assertEqual(wav.getsampwidth(), 3)
                self.assertEqual(wav.getframerate(), 48000)
                self.assertEqual(wav.getnframes(), 48000)

    def test_ogg_extractor_skips_headers_and_frames_packets(self) -> None:
        page0 = make_page([b"OpusHead\x01\x02", b"OpusTags"], 0)
        # 每个包长度 < 255，一页内多个包用非末段 lacing 分隔
        header = b"OggS" + bytes([0, 0]) + struct.pack("<qIIi", 960, 1, 1, 0)
        page1 = header + bytes([2]) + bytes([3, 4]) + b"abc" + b"defg"
        packets = extract_opus_packets(page0 + page1)
        self.assertEqual(packets, [b"abc", b"defg"])

    def test_ogg_extractor_rejects_truncated_stream(self) -> None:
        with self.assertRaises(ValueError):
            extract_opus_packets(b"OggS\x00")

    def test_apkopt_searches_both_release_variants(self) -> None:
        self.assertIn("app/build/outputs/apk/release", _DEFAULT_RELEASE_DIRS)
        self.assertIn("app/build/outputs/apk/fullRelease", _DEFAULT_RELEASE_DIRS)

    def test_r128_sine_amplitude_matches_analytic_loudness_formula(self) -> None:
        self.assertAlmostEqual(bs1770_stereo_sine_amplitude(-23.0), 10 ** (-23.0 / 20.0), places=12)
        amp = bs1770_stereo_sine_amplitude(-23.0)
        with tempfile.TemporaryDirectory() as tmp:
            out = write_r128_sine_wav(Path(tmp) / "r128.wav", lufs=-23.0, seconds=1.0)
            with wave.open(str(out), "rb") as wav:
                self.assertEqual(wav.getnchannels(), 2)
                self.assertEqual(wav.getsampwidth(), 3)
                self.assertEqual(wav.getframerate(), 48_000)
                self.assertEqual(wav.getnframes(), 48_000)
                pcm = wav.readframes(48_000)
        first_left = int.from_bytes(pcm[0:3], "little", signed=True)
        peak = max(abs(int.from_bytes(pcm[i:i + 3], "little", signed=True)) for i in range(0, len(pcm), 6))
        self.assertEqual(first_left, 0)
        expected_peak = round(amp * ((1 << 23) - 1))
        self.assertAlmostEqual(peak / expected_peak, 1.0, places=4)

    def test_bench_job_set_covers_all_standard_androidtest_fixtures(self) -> None:
        required = {
            "tone-36s.opus", "spectrum-tone-120s.opus", "tone-120s.m4a", "tone-120s.opus",
            "tone-120s.flac", "tone-120s-alac.m4a", "hires-60s.flac", "hires-60s-alac.m4a",
            "multi-60s.flac", "multi-60s-alac.m4a",
        }
        self.assertTrue(required.issubset(BENCH_JOBS.keys()))
        # 无损对照对必须使用同一份临时 WAV 缓存键（同段长/频率矩阵/采样率/位深/幅度）
        for flac_name, alac_name in (
            ("tone-120s.flac", "tone-120s-alac.m4a"),
            ("hires-60s.flac", "hires-60s-alac.m4a"),
            ("multi-60s.flac", "multi-60s-alac.m4a"),
        ):
            self.assertEqual(BENCH_JOBS[flac_name][1:], BENCH_JOBS[alac_name][1:])


if __name__ == "__main__":
    unittest.main()
