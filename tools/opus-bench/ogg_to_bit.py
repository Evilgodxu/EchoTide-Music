#!/usr/bin/env python3
# Copyright (C) 2026 Evilgodxu. Licensed under AGPL-3.0 (see repository LICENSE).
"""把 Ogg Opus 里的音频包抽成官方测试向量的 .bit 格式（大端长度 + 4 字节序号 + 包体）。"""
import argparse
import struct
from pathlib import Path


def read_packets(data: bytes) -> list[bytes]:
    packets: list[bytes] = []
    current = bytearray()
    offset = 0
    while offset < len(data):
        if len(data) - offset < 27 or data[offset:offset + 4] != b"OggS":
            raise ValueError(f"lost Ogg sync at {offset}")
        segments = data[offset + 26]
        header_end = offset + 27 + segments
        if header_end > len(data):
            raise ValueError(f"truncated Ogg segment table at {offset}")
        table = data[offset + 27:header_end]
        payload = header_end
        for lacing in table:
            if payload + lacing > len(data):
                raise ValueError(f"truncated Ogg payload at {offset}")
            current += data[payload:payload + lacing]
            payload += lacing
            if lacing < 255:
                packets.append(bytes(current))
                current.clear()
        offset = payload
    if current:
        raise ValueError("truncated packet at end of stream")
    return packets


def extract_opus_packets(data: bytes) -> list[bytes]:
    packets = read_packets(data)
    if packets and packets[0].startswith(b"OpusHead"):
        packets = packets[1:]
    if packets and packets[0].startswith(b"OpusTags"):
        packets = packets[1:]
    return packets


def main() -> None:
    parser = argparse.ArgumentParser(description="Ogg Opus 转官方 .bit 测试向量格式")
    parser.add_argument("source", type=Path)
    parser.add_argument("target", type=Path)
    args = parser.parse_args()
    packets = extract_opus_packets(args.source.read_bytes())
    args.target.parent.mkdir(parents=True, exist_ok=True)
    with args.target.open("wb") as out:
        for sequence, packet in enumerate(packets):
            out.write(struct.pack(">II", len(packet), sequence))
            out.write(packet)
    print(f"{args.source.name}: {len(packets)} packets -> {args.target}")


if __name__ == "__main__":
    main()