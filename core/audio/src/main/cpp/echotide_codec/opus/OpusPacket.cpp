#include "OpusPacket.h"

#include "../codec_common/CodecStatus.h"

namespace echotide {
namespace {

int32_t ReadFrameLength(const uint8_t* data, int32_t length, int32_t* offset) {
    if (*offset >= length) return -1;
    const int32_t first = data[(*offset)++];
    if (first < 252) return first;
    if (*offset >= length) return -1;
    return first + 4 * data[(*offset)++];
}

/** 按 config 查模式、带宽与帧长；帧长以 48 kHz 样本数表示 */
void ResolveConfig(int32_t config, OpusMode* mode, int32_t* bandwidth, int32_t* frameSamples) {
    // 带宽统一成 0=NB, 1=MB, 2=WB, 3=SWB, 4=FB，三种模式的 config 段各自映射到这里
    if (config < 12) {
        *mode = OpusMode::kSilkOnly;
        *bandwidth = config >> 2;
        const int32_t samples[] = {480, 960, 1920, 2880};
        *frameSamples = samples[config & 3];
    } else if (config < 16) {
        *mode = OpusMode::kHybrid;
        *bandwidth = config < 14 ? 3 : 4;
        *frameSamples = (config & 1) == 0 ? 480 : 960;
    } else {
        *mode = OpusMode::kCeltOnly;
        const int32_t celtBandwidth[] = {0, 2, 3, 4};
        *bandwidth = celtBandwidth[(config - 16) >> 2];
        const int32_t samples[] = {120, 240, 480, 960};
        *frameSamples = samples[config & 3];
    }
}

}  // namespace

int32_t ParseOpusPacket(const uint8_t* data, int32_t length, OpusPacket* packet) {
    if (data == nullptr || length < 1) return kEmptyFrame;
    const int32_t toc = data[0];
    const int32_t config = toc >> 3;
    const int32_t stereo = (toc >> 2) & 1;
    const int32_t code = toc & 3;
    ResolveConfig(config, &packet->mode, &packet->bandwidth, &packet->frameSamples);
    packet->stereo = stereo;
    packet->frameCount = 0;

    int32_t offset = 1;
    int32_t payloadEnd = length;
    switch (code) {
        case 0: {
            packet->frameCount = 1;
            packet->frameLength[0] = length - 1;
            packet->frameOffset[0] = 1;
            break;
        }
        case 1: {
            const int32_t payload = length - 1;
            // [R3] 两帧等长，故负载必须能被 2 整除
            if ((payload & 1) != 0) return kHeaderOutOfRange;
            packet->frameCount = 2;
            packet->frameLength[0] = payload / 2;
            packet->frameLength[1] = payload / 2;
            packet->frameOffset[0] = 1;
            packet->frameOffset[1] = 1 + payload / 2;
            break;
        }
        case 2: {
            const int32_t first = ReadFrameLength(data, length, &offset);
            if (first < 0) return kStreamTruncated;
            const int32_t second = payloadEnd - offset - first;
            // [R4] 第一帧不能超过长度字段之后的剩余负载
            if (second < 0) return kHeaderOutOfRange;
            packet->frameCount = 2;
            packet->frameLength[0] = first;
            packet->frameLength[1] = second;
            packet->frameOffset[0] = offset;
            packet->frameOffset[1] = offset + first;
            break;
        }
        case 3: {
            if (length < 2) return kStreamTruncated;
            const int32_t control = data[offset++];
            const int32_t vbr = (control >> 7) & 1;
            const int32_t padding = (control >> 6) & 1;
            const int32_t count = control & 0x3F;
            if (count == 0) return kHeaderOutOfRange;
            if (count * packet->frameSamples > 5760) return kHeaderOutOfRange;  // [R5] 120 ms
            if (padding) {
                // RFC 8251 4：按剩余长度直接扣减填充，累加计数器会在超大包上溢出
                int32_t remaining = length - offset;
                int32_t value;
                do {
                    if (remaining <= 0) return kHeaderOutOfRange;
                    value = data[offset++];
                    --remaining;
                    remaining -= value == 255 ? 254 : value;
                    if (remaining < 0) return kHeaderOutOfRange;
                } while (value == 255);
                payloadEnd = offset + remaining;
            }
            packet->frameCount = count;
            if (vbr) {
                int32_t total = 0;
                for (int32_t i = 0; i < count - 1; ++i) {
                    const int32_t frameLength = ReadFrameLength(data, payloadEnd, &offset);
                    if (frameLength < 0) return kStreamTruncated;
                    packet->frameLength[i] = frameLength;
                    total += frameLength;
                }
                packet->frameLength[count - 1] = payloadEnd - offset - total;
                if (packet->frameLength[count - 1] < 0) return kHeaderOutOfRange;
                int32_t cursor = offset;
                for (int32_t i = 0; i < count; ++i) {
                    packet->frameOffset[i] = cursor;
                    cursor += packet->frameLength[i];
                }
            } else {
                const int32_t payload = payloadEnd - offset;
                if (payload % count != 0) return kHeaderOutOfRange;
                const int32_t frameLength = payload / count;
                for (int32_t i = 0; i < count; ++i) {
                    packet->frameLength[i] = frameLength;
                    packet->frameOffset[i] = offset + i * frameLength;
                }
            }
            break;
        }
        default:
            return kHeaderOutOfRange;
    }

    for (int32_t i = 0; i < packet->frameCount; ++i) {
        if (packet->frameLength[i] > 1275) return kHeaderOutOfRange;  // [R2]
    }
    return packet->frameCount;
}

int32_t ParseOpusHead(const uint8_t* data, int32_t length, OpusHead* head) {
    if (data == nullptr || length < 19) return kStreamTruncated;
    if (data[0] != 'O' || data[1] != 'p' || data[2] != 'u' || data[3] != 's' ||
        data[4] != 'H' || data[5] != 'e' || data[6] != 'a' || data[7] != 'd') {
        return kHeaderOutOfRange;
    }
    head->version = data[8];
    if ((head->version & 0xF0) != 0) return kUnsupportedElement;
    head->channelCount = data[9];
    if (head->channelCount < 1 || head->channelCount > 8) return kUnsupportedElement;
    head->preSkip = data[10] | (data[11] << 8);
    head->inputSampleRate = data[12] | (data[13] << 8) | (data[14] << 16) | (data[15] << 24);
    head->outputGain = static_cast<int16_t>(data[16] | (data[17] << 8));
    head->mappingFamily = data[18];
    head->streamCount = 1;
    head->coupledCount = 0;
    for (int32_t i = 0; i < 8; ++i) head->channelMapping[i] = static_cast<uint8_t>(i);
    if (head->mappingFamily == 0) return 0;
    if (head->mappingFamily != 1) return kUnsupportedElement;
    if (length < 21 + head->channelCount) return kStreamTruncated;
    head->streamCount = data[19];
    head->coupledCount = data[20];
    for (int32_t i = 0; i < head->channelCount && i < 8; ++i) {
        head->channelMapping[i] = data[21 + i];
    }
    return 0;
}

}  // namespace echotide
