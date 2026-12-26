#!/usr/bin/env python3
# Copyright (C) 2026 Evilgodxu. Licensed under AGPL-3.0 (see repository LICENSE).
"""生成 FLAC 夹具与配套的期望 PCM。

机器上没有 flac/ffmpeg，夹具由本脚本按 FLAC 位流规范手写生成：
单声道文件里 CONSTANT / VERBATIM / FIXED(2) / LPC(1) 各占一块，
立体声文件走左/侧分配（子帧 0 为左声道、子帧 1 为 L-R）。
夹具是否合法由真机上的平台解码器反向验证：instrumented 测试先用 MediaCodec
解同一文件，结果必须等于本脚本写出的 PCM。

用法：python3 tools/flac_fixture/generate.py
产物：core/audio/src/test/resources/audio/ 下的 *.flac 与同名 *.pcm（16 位小端交错）
"""

import hashlib
import math
import os
import random
import struct

RATE = 44100
BITS = 16
BLOCK = 2048

# 块长 2048 = 256 << 3，采样率 44100，位深 16
BLOCK_SIZE_CODE = 11
SAMPLE_RATE_CODE = 9
SAMPLE_SIZE_CODE = 4


class BitWriter:
    def __init__(self):
        self.bits = []

    def write(self, value, count):
        for index in range(count - 1, -1, -1):
            self.bits.append((value >> index) & 1)

    def write_signed(self, value, count):
        self.write(value & ((1 << count) - 1), count)

    def write_unary(self, zeros):
        self.bits.extend([0] * zeros)
        self.bits.append(1)

    def bytes(self):
        padded = self.bits + [0] * ((8 - len(self.bits) % 8) % 8)
        out = bytearray()
        for index in range(0, len(padded), 8):
            byte = 0
            for bit in padded[index:index + 8]:
                byte = (byte << 1) | bit
            out.append(byte)
        return bytes(out)


def crc8(data):
    crc = 0
    for byte in data:
        crc ^= byte
        for _ in range(8):
            crc = ((crc << 1) ^ 0x07) & 0xFF if crc & 0x80 else (crc << 1) & 0xFF
    return crc


def crc16(data):
    crc = 0
    for byte in data:
        crc ^= byte << 8
        for _ in range(8):
            crc = ((crc << 1) ^ 0x8005) & 0xFFFF if crc & 0x8000 else (crc << 1) & 0xFFFF
    return crc


def zigzag(value):
    return value << 1 if value >= 0 else ((-value) << 1) - 1


def choose_rice_k(residuals, limit):
    best_k, best_bits = 0, None
    for k in range(0, limit + 1):
        bits = sum((zigzag(value) >> k) + 1 + k for value in residuals)
        if best_bits is None or bits < best_bits:
            best_k, best_bits = k, bits
    return best_k


def write_residual(writer, residuals):
    """单分区；最优 Rice 参数超过 14 时改用方法 1（5 位参数），否则方法 0（4 位参数）"""
    k = choose_rice_k(residuals, 30)
    method = 1 if k > 14 else 0
    writer.write(method, 2)
    writer.write(0, 4)
    writer.write(k, 4 if method == 0 else 5)
    for value in residuals:
        unsigned = zigzag(value)
        writer.write_unary(unsigned >> k)
        if k:
            writer.write(unsigned & ((1 << k) - 1), k)


def write_subframe(writer, samples, kind, bits):
    writer.write(0, 1)
    if kind == "constant":
        writer.write(0, 6)
        writer.write(0, 1)
        writer.write_signed(samples[0], bits)
        return
    if kind == "verbatim":
        writer.write(1, 6)
        writer.write(0, 1)
        for sample in samples:
            writer.write_signed(sample, bits)
        return
    if kind.startswith("fixed"):
        order = int(kind[5:])
        writer.write(8 + order, 6)
        writer.write(0, 1)
        for sample in samples[:order]:
            writer.write_signed(sample, bits)
        residuals = []
        for index in range(order, len(samples)):
            if order == 0:
                predicted = 0
            elif order == 1:
                predicted = samples[index - 1]
            elif order == 2:
                predicted = 2 * samples[index - 1] - samples[index - 2]
            elif order == 3:
                predicted = 3 * samples[index - 1] - 3 * samples[index - 2] + samples[index - 3]
            else:
                predicted = (4 * samples[index - 1] - 6 * samples[index - 2]
                             + 4 * samples[index - 3] - samples[index - 4])
            residuals.append(samples[index] - predicted)
        write_residual(writer, residuals)
        return
    if kind == "lpc1":
        order, precision, shift = 1, 2, 0
        # 系数取 1、移位取 0：预测即前一样本，不引入定点缩放，便于与平台对拍
        coefficient = 1
        writer.write(32 + order - 1, 6)
        writer.write(0, 1)
        writer.write_signed(samples[0], bits)
        # 字段顺序：精度、移位量、系数
        writer.write(precision - 1, 4)
        writer.write(shift, 5)
        writer.write_signed(coefficient, precision)
        residuals = []
        for index in range(order, len(samples)):
            total = sum(coefficient * samples[index - 1 - tap] for tap in range(order))
            residuals.append(samples[index] - (total >> shift))
        write_residual(writer, residuals)
        return
    raise ValueError(kind)


def utf8_number(value):
    if value < 0x80:
        return bytes([value])
    if value < 0x800:
        return bytes([0xC0 | (value >> 6), 0x80 | (value & 0x3F)])
    if value < 0x10000:
        return bytes([0xE0 | (value >> 12), 0x80 | ((value >> 6) & 0x3F), 0x80 | (value & 0x3F)])
    return bytes([0xF0 | (value >> 18), 0x80 | ((value >> 12) & 0x3F),
                  0x80 | ((value >> 6) & 0x3F), 0x80 | (value & 0x3F)])


def build_frame(block_size, assignment, subframes, frame_number,
                sample_size_code=SAMPLE_SIZE_CODE):
    header = BitWriter()
    header.write(0b11111111111110, 14)
    header.write(0, 1)  # 保留位
    header.write(0, 1)  # 固定块长
    header.write(BLOCK_SIZE_CODE, 4)
    header.write(SAMPLE_RATE_CODE, 4)
    header.write(assignment, 4)
    header.write(sample_size_code, 3)
    header.write(0, 1)  # 保留位
    head = bytearray(header.bytes()) + utf8_number(frame_number)
    head.append(crc8(bytes(head)))

    writer = BitWriter()
    for samples, kind, subframe_bits in subframes:
        write_subframe(writer, samples, kind, subframe_bits)
    payload = writer.bytes()

    frame = bytearray(head) + payload
    frame += struct.pack('>H', crc16(bytes(frame)))
    return bytes(frame)


def build_stream(channel_data, kinds_by_block, assignment, bits=BITS,
                 sample_size_code=SAMPLE_SIZE_CODE, pcm_format='<h'):
    total = len(channel_data[0])
    interleaved = bytearray()
    for index in range(total):
        for channel in channel_data:
            interleaved += struct.pack(pcm_format, channel[index])

    info = bytearray()
    info += struct.pack('>HH', BLOCK, BLOCK)
    info += b'\x00' * 6
    packed = (RATE << 44) | ((len(channel_data) - 1) << 41) | ((bits - 1) << 36) | total
    info += packed.to_bytes(8, 'big')
    info += hashlib.md5(bytes(interleaved)).digest()

    out = bytearray(b'fLaC')
    out.append(0x80)  # 最后一个元数据块 + STREAMINFO
    out += len(info).to_bytes(3, 'big')
    out += info

    for block_index, start in enumerate(range(0, total, BLOCK)):
        chunk = [channel[start:start + BLOCK] for channel in channel_data]
        kinds = kinds_by_block[block_index % len(kinds_by_block)]
        if assignment < 8:
            subframes = [(chunk[channel], kinds[channel], bits) for channel in range(len(chunk))]
        elif assignment == 8:  # 左/侧：子帧 0 为左，子帧 1 为 L-R
            side = [l - r for l, r in zip(chunk[0], chunk[1])]
            subframes = [(chunk[0], kinds[0], bits), (side, kinds[1], bits + 1)]
        elif assignment == 9:  # 右/侧：子帧 0 为 L-R，子帧 1 为右
            side = [l - r for l, r in zip(chunk[0], chunk[1])]
            subframes = [(side, kinds[0], bits + 1), (chunk[1], kinds[1], bits)]
        else:  # 中/侧：子帧 0 为 (L+R)>>1，子帧 1 为 L-R
            mid = [(l + r) >> 1 for l, r in zip(chunk[0], chunk[1])]
            side = [l - r for l, r in zip(chunk[0], chunk[1])]
            subframes = [(mid, kinds[0], bits), (side, kinds[1], bits + 1)]
        out += build_frame(len(chunk[0]), assignment, subframes, block_index, sample_size_code)

    return bytes(out), bytes(interleaved)


def emit(out_dir, name, channel_data, kinds, assignment, bits=BITS,
         sample_size_code=SAMPLE_SIZE_CODE, pcm_format='<h'):
    flac, pcm = build_stream(channel_data, kinds, assignment, bits, sample_size_code, pcm_format)
    with open(os.path.join(out_dir, name + '.flac'), 'wb') as handle:
        handle.write(flac)
    with open(os.path.join(out_dir, name + '.pcm'), 'wb') as handle:
        handle.write(pcm)
    print(f'{name}.flac {len(flac)} B, {name}.pcm {len(pcm)} B')


def main():
    out_dir = sys.argv[1] if len(sys.argv) > 1 else os.path.join(
        os.path.dirname(os.path.abspath(__file__)), '..', '..',
        'core', 'audio', 'src', 'test', 'resources', 'audio',
    )
    rng = random.Random(20261210)
    total = BLOCK * 4

    kinds = ['constant', 'verbatim', 'fixed2', 'lpc1']
    for kind in kinds:
        if kind == 'constant':
            samples = [12345] * total
        elif kind == 'verbatim':
            samples = [rng.randint(-30000, 30000) for _ in range(total)]
        elif kind == 'fixed2':
            samples = [int(12000 * math.sin(index * 0.031)) for index in range(total)]
        else:
            samples = [int(9000 * math.sin(index * 0.017) + 2000 * math.sin(index * 0.31))
                       for index in range(total)]
        emit(out_dir, 'flac-' + kind + '-mono16', [samples], [[kind]], 0)

    left = [int(11000 * math.sin(index * 0.021)) for index in range(total)]
    right = [int(7000 * math.sin(index * 0.013) + 3000 * math.sin(index * 0.05))
             for index in range(total)]
    emit(out_dir, 'flac-stereo16-leftside', [left, right], [['verbatim', 'fixed1']], 8)

    # 回归夹具：整块静音里夹一个满幅脉冲，Rice 商会被推到远超 32。
    # 合法流的一元码没有固定上限，曾把这个商当坏流误判（真机听歌中途解码失败）。
    impulse = [0] * total
    impulse[total // 2] = 32767
    emit(out_dir, 'flac-fixed1-impulse-mono16', [impulse], [['fixed1']], 0)

    # 回归夹具：32 位立体声走中/侧分配，侧声道需要 33 位。
    # 曾整帧按"位深越界"拒收，真机上 32 位 FLAC 全部解不出来。
    peak = (1 << 31) - 1
    left32 = [max(-peak - 1, min(peak, int(1.6e9 * math.sin(index * 0.011)))) for index in range(total)]
    right32 = [max(-peak - 1, min(peak,
                                  int(1.1e9 * math.sin(index * 0.007) + 4.0e8 * math.sin(index * 0.19))))
               for index in range(total)]
    emit(out_dir, 'flac-stereo32-midside', [left32, right32],
         [['verbatim', 'verbatim'], ['fixed2', 'fixed2']], 10,
         bits=32, sample_size_code=7, pcm_format='<i')


if __name__ == '__main__':
    main()
