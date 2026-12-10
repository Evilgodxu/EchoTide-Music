// FLAC 帧解码实现。
//
// 只出整数样本，位流读取复用 codec_common/MsbBitReader（FLAC 全流都是 MSB 在前）。
// 帧头 CRC-8 逐帧校验，用来抓错帧对齐；帧尾 CRC-16 不校验——它要多扫一遍整帧，
// 正确性由真机比对测试守。
// 算术依赖 -fwrapv：预测累加按 32 位回绕，与编码端一致。
#include "FlacDecoderCore.h"

#include <cstdlib>
#include <cstring>

namespace echotide {

namespace {

constexpr uint32_t kSyncCode = 0x3FFE;
constexpr int32_t kMaxLpcOrder = 32;
/** wasted bits 的一元前缀上限；合法值不超过位深减一 */
constexpr int32_t kMaxWastedBits = 32;
/** 最短帧头：定长字段 4 字节 + 帧号 1 字节 + CRC-8 1 字节 */
constexpr int32_t kMinFrameHeaderBytes = 6;

uint8_t Crc8(const uint8_t* data, int32_t length) {
    uint8_t crc = 0;
    for (int32_t index = 0; index < length; ++index) {
        crc ^= data[index];
        for (int32_t bit = 0; bit < 8; ++bit) {
            crc = (crc & 0x80) != 0 ? static_cast<uint8_t>((crc << 1) ^ 0x07)
                                    : static_cast<uint8_t>(crc << 1);
        }
    }
    return crc;
}

int32_t* AllocSamples(int32_t count) {
    return static_cast<int32_t*>(std::calloc(static_cast<size_t>(count), sizeof(int32_t)));
}

}  // namespace

FlacDecoderCore::FlacDecoderCore(const FlacConfig& config)
    : sampleRate_(config.sampleRate),
      channelCount_(config.channelCount),
      bitsPerSample_(config.bitsPerSample),
      maxBlockSize_(config.maxBlockSize > 0 ? config.maxBlockSize : 4096),
      blockSize_(0),
      frameBits_(config.bitsPerSample),
      assignment_(0),
      consumed_(0),
      skippedBytes_(0) {
    channels_ = static_cast<int32_t**>(std::calloc(static_cast<size_t>(channelCount_),
                                                   sizeof(int32_t*)));
    channelSamples_ = AllocSamples(maxBlockSize_ * channelCount_);
    for (int32_t index = 0; index < channelCount_; ++index) {
        channels_[index] = channelSamples_ + index * maxBlockSize_;
    }
    residual_ = AllocSamples(maxBlockSize_);
    coefficients_ = AllocSamples(kMaxLpcOrder);
}

FlacDecoderCore::~FlacDecoderCore() {
    std::free(channels_);
    std::free(channelSamples_);
    std::free(residual_);
    std::free(coefficients_);
}

void FlacDecoderCore::ensureCapacity(int32_t blockSize) {
    if (blockSize <= maxBlockSize_) return;
    std::free(channelSamples_);
    std::free(residual_);
    maxBlockSize_ = blockSize;
    channelSamples_ = AllocSamples(maxBlockSize_ * channelCount_);
    for (int32_t index = 0; index < channelCount_; ++index) {
        channels_[index] = channelSamples_ + index * maxBlockSize_;
    }
    residual_ = AllocSamples(maxBlockSize_);
}

int32_t FlacDecoderCore::decode(const uint8_t* data, int32_t length) {
    consumed_ = 0;
    if (data == nullptr || length <= 0) return kEmptyFrame;
    reader_.reset(data, length * 8);
    int32_t status = readFrameHeader(data);
    if (status != kOk) return status;
    status = readSubframes(assignment_);
    if (status != kOk) return status;

    // 子帧结束补齐到字节，再跟两字节 CRC-16
    consumed_ = (reader_.position() + 7) / 8 + 2;
    if (consumed_ > length) {
        consumed_ = 0;
        return kStreamTruncated;
    }
    return blockSize_;
}

int32_t FlacDecoderCore::decodeResynced(const uint8_t* data, int32_t length, int32_t from) {
    skippedBytes_ = 0;
    if (data == nullptr || length <= 0 || from < 0 || from >= length) return kEmptyFrame;
    int32_t cursor = from;
    while (cursor < length) {
        const int32_t decoded = decode(data + cursor, length - cursor);
        if (decoded >= 0) {
            skippedBytes_ = cursor - from;
            return decoded;
        }
        cursor = findNextFrame(data, length, cursor + 1);
        if (cursor < 0) break;
    }
    return kFrameSyncLost;
}

int32_t FlacDecoderCore::findNextFrame(const uint8_t* data, int32_t length, int32_t from) {
    // 探测帧头会改写块长/位深/分配方式；没找到时恢复，静音帧还要靠上一帧的块长
    const int32_t savedBlockSize = blockSize_;
    const int32_t savedFrameBits = frameBits_;
    const int32_t savedAssignment = assignment_;
    for (int32_t offset = from; offset + kMinFrameHeaderBytes <= length; ++offset) {
        if (data[offset] != 0xFF || (data[offset + 1] & 0xFE) != 0xF8) continue;
        reader_.reset(data + offset, (length - offset) * 8);
        if (readFrameHeader(data + offset) == kOk) return offset;
    }
    blockSize_ = savedBlockSize;
    frameBits_ = savedFrameBits;
    assignment_ = savedAssignment;
    return -1;
}

int32_t FlacDecoderCore::prepareSilence() {
    if (blockSize_ <= 0) return kStateMismatch;
    const size_t bytes = static_cast<size_t>(blockSize_) * sizeof(int32_t);
    for (int32_t channel = 0; channel < channelCount_; ++channel) {
        std::memset(channels_[channel], 0, bytes);
    }
    consumed_ = 0;
    return blockSize_;
}

int32_t FlacDecoderCore::readFrameHeader(const uint8_t* data) {
    if (reader_.read(14) != kSyncCode) return kUnsupportedElement;
    if (reader_.read(1) != 0) return kHeaderOutOfRange;
    reader_.read(1);  // 块长是否变长：帧号与样本号都按 UTF-8 变长读，此处无需区分

    const int32_t blockSizeCode = static_cast<int32_t>(reader_.read(4));
    const int32_t sampleRateCode = static_cast<int32_t>(reader_.read(4));
    const int32_t assignment = static_cast<int32_t>(reader_.read(4));
    const int32_t sizeCode = static_cast<int32_t>(reader_.read(3));
    if (reader_.read(1) != 0) return kHeaderOutOfRange;

    int32_t status = readCodedNumber();
    if (status != kOk) return status;
    status = resolveBlockSize(blockSizeCode);
    if (status != kOk) return status;
    status = resolveSampleRate(sampleRateCode);
    if (status != kOk) return status;

    switch (sizeCode) {
        case 0:
            frameBits_ = bitsPerSample_;
            break;
        case 1:
            frameBits_ = 8;
            break;
        case 2:
            frameBits_ = 12;
            break;
        case 4:
            frameBits_ = 16;
            break;
        case 5:
            frameBits_ = 20;
            break;
        case 6:
            frameBits_ = 24;
            break;
        case 7:
            frameBits_ = 32;
            break;
        default:
            return kHeaderOutOfRange;
    }

    if (assignment > 10) return kUnsupportedElement;
    const int32_t frameChannels = assignment < 8 ? assignment + 1 : 2;
    if (frameChannels != channelCount_) return kStateMismatch;

    // 帧头到 CRC 字节为止按字节对齐，逐字节算校验
    const int32_t headerBytes = reader_.position() / 8;
    const uint8_t expected = static_cast<uint8_t>(reader_.read(8));
    if (Crc8(data, headerBytes) != expected) return kHeaderOutOfRange;

    assignment_ = assignment;
    return kOk;
}

int32_t FlacDecoderCore::readCodedNumber() {
    const uint32_t first = reader_.read(8);
    if (first < 0x80) return kOk;
    int32_t extraBytes;
    if ((first & 0xE0) == 0xC0) {
        extraBytes = 1;
    } else if ((first & 0xF0) == 0xE0) {
        extraBytes = 2;
    } else if ((first & 0xF8) == 0xF0) {
        extraBytes = 3;
    } else if ((first & 0xFC) == 0xF8) {
        extraBytes = 4;
    } else if ((first & 0xFE) == 0xFC) {
        extraBytes = 5;
    } else if (first == 0xFE) {
        extraBytes = 6;
    } else {
        return kHeaderOutOfRange;
    }
    for (int32_t index = 0; index < extraBytes; ++index) {
        if ((reader_.read(8) & 0xC0) != 0x80) return kHeaderOutOfRange;
    }
    return kOk;
}

int32_t FlacDecoderCore::resolveBlockSize(int32_t code) {
    int32_t blockSize;
    if (code == 0) {
        return kHeaderOutOfRange;
    } else if (code == 1) {
        blockSize = 192;
    } else if (code <= 5) {
        blockSize = 576 << (code - 2);
    } else if (code == 6) {
        blockSize = static_cast<int32_t>(reader_.read(8)) + 1;
    } else if (code == 7) {
        blockSize = static_cast<int32_t>(reader_.read(16)) + 1;
    } else {
        blockSize = 256 << (code - 8);
    }
    if (blockSize < 1 || blockSize > 65535) return kHeaderOutOfRange;
    ensureCapacity(blockSize);
    blockSize_ = blockSize;
    return kOk;
}

int32_t FlacDecoderCore::resolveSampleRate(int32_t code) {
    if (code == 15) return kHeaderOutOfRange;
    // 采样率随 STREAMINFO 与帧头一致，解码只需要位流结构正确，多余字段读到即弃
    if (code == 12) {
        reader_.read(8);
    } else if (code == 13 || code == 14) {
        reader_.read(16);
    }
    return kOk;
}

int32_t FlacDecoderCore::readSubframes(int32_t assignment) {
    for (int32_t channel = 0; channel < channelCount_; ++channel) {
        int32_t channelBits = frameBits_;
        if (assignment == 8) {
            channelBits = channel == 0 ? frameBits_ : frameBits_ + 1;
        } else if (assignment == 9) {
            channelBits = channel == 0 ? frameBits_ + 1 : frameBits_;
        } else if (assignment == 10) {
            channelBits = channel == 0 ? frameBits_ : frameBits_ + 1;
        }
        const int32_t status = readSubframe(channel, channelBits);
        if (status != kOk) return status;
    }

    // 立体声解相关：侧声道比主声道多一位，还原后仍落在 frameBits_ 范围内
    if (assignment == 8) {
        int32_t* left = channels_[0];
        int32_t* side = channels_[1];
        for (int32_t index = 0; index < blockSize_; ++index) {
            side[index] = left[index] - side[index];
        }
    } else if (assignment == 9) {
        int32_t* side = channels_[0];
        int32_t* right = channels_[1];
        for (int32_t index = 0; index < blockSize_; ++index) {
            side[index] = side[index] + right[index];
        }
    } else if (assignment == 10) {
        int32_t* mid = channels_[0];
        int32_t* side = channels_[1];
        for (int32_t index = 0; index < blockSize_; ++index) {
            const int64_t merged = ((static_cast<int64_t>(mid[index]) << 1) | (side[index] & 1));
            const int64_t sideValue = side[index];
            mid[index] = static_cast<int32_t>((merged + sideValue) >> 1);
            side[index] = static_cast<int32_t>((merged - sideValue) >> 1);
        }
    }
    return kOk;
}

int32_t FlacDecoderCore::readSubframe(int32_t channel, int32_t channelBits) {
    if (reader_.read(1) != 0) return kHeaderOutOfRange;

    const int32_t type = static_cast<int32_t>(reader_.read(6));
    int32_t wasted = 0;
    if (reader_.read(1) != 0) {
        while (reader_.read(1) == 0) {
            if (++wasted > kMaxWastedBits) return kHeaderOutOfRange;
        }
        wasted += 1;
    }
    const int32_t bits = channelBits - wasted;
    if (bits < 1 || bits > 32) return kHeaderOutOfRange;

    int32_t* samples = channels_[channel];
    int32_t status = kOk;
    if (type == 0) {
        const int32_t value = reader_.readSigned(bits);
        for (int32_t index = 0; index < blockSize_; ++index) samples[index] = value;
    } else if (type == 1) {
        for (int32_t index = 0; index < blockSize_; ++index) samples[index] = reader_.readSigned(bits);
    } else if (type >= 8 && type <= 12) {
        const int32_t order = type - 8;
        if (order > blockSize_) return kHeaderOutOfRange;
        for (int32_t index = 0; index < order; ++index) samples[index] = reader_.readSigned(bits);
        status = readResidual(samples + order, blockSize_ - order, order);
        if (status == kOk) restoreFixed(samples, blockSize_, order);
    } else if (type >= 32) {
        const int32_t order = (type & 0x1F) + 1;
        if (order > blockSize_) return kHeaderOutOfRange;
        for (int32_t index = 0; index < order; ++index) samples[index] = reader_.readSigned(bits);
        const int32_t precision = static_cast<int32_t>(reader_.read(4)) + 1;
        if (precision > 32) return kHeaderOutOfRange;
        // 字段顺序是精度、移位量、系数；移位量在系数之前，写反会让整帧样本全错
        const int32_t shift = static_cast<int32_t>(reader_.read(5));
        for (int32_t index = 0; index < order; ++index) {
            coefficients_[index] = reader_.readSigned(precision);
        }
        status = readResidual(samples + order, blockSize_ - order, order);
        if (status == kOk) restoreLpc(samples, blockSize_, coefficients_, order, shift);
    } else {
        return kUnsupportedElement;
    }

    // 被移出的低位补回
    if (status == kOk && wasted > 0) {
        for (int32_t index = 0; index < blockSize_; ++index) samples[index] <<= wasted;
    }
    return status;
}

int32_t FlacDecoderCore::readResidual(int32_t* out, int32_t count, int32_t order) {
    const int32_t method = static_cast<int32_t>(reader_.read(2));
    if (method > 1) return kUnsupportedElement;
    const int32_t partitionOrder = static_cast<int32_t>(reader_.read(4));
    const int32_t partitions = 1 << partitionOrder;
    const int32_t partitionSize = blockSize_ >> partitionOrder;
    if (partitionSize == 0) return kHeaderOutOfRange;
    // 首分区要先扣掉预测阶数；阶数大于分区长度是自相矛盾的码流，继续写会越界
    if (partitionSize < order) return kHeaderOutOfRange;
    if (partitionSize * partitions - order != count) return kHeaderOutOfRange;

    const int32_t parameterBits = method == 0 ? 4 : 5;
    const uint32_t escape = method == 0 ? 0xFu : 0x1Fu;
    int32_t produced = 0;
    for (int32_t partition = 0; partition < partitions; ++partition) {
        const int32_t length = partition == 0 ? partitionSize - order : partitionSize;
        // 分区长度之和已由上面的等式核定，这里再守一道，坏流不得越过输出缓冲
        if (produced + length > count) return kHeaderOutOfRange;
        const uint32_t parameter = reader_.read(parameterBits);
        if (parameter == escape) {
            const int32_t rawBits = static_cast<int32_t>(reader_.read(5));
            for (int32_t index = 0; index < length; ++index) {
                out[produced++] = rawBits == 0 ? 0 : reader_.readSigned(rawBits);
            }
            continue;
        }
        for (int32_t index = 0; index < length; ++index) {
            const int32_t quotient = reader_.readUnaryZeros();
            if (quotient < 0) return kStreamTruncated;
            const uint64_t unsignedValue =
                    (static_cast<uint64_t>(quotient) << parameter) | reader_.read(parameter);
            out[produced++] = (unsignedValue & 1u) != 0
                                      ? -static_cast<int32_t>((unsignedValue + 1) >> 1)
                                      : static_cast<int32_t>(unsignedValue >> 1);
        }
    }
    return produced == count ? kOk : kHeaderOutOfRange;
}

void FlacDecoderCore::restoreFixed(int32_t* samples, int32_t count, int32_t order) {
    switch (order) {
        case 0:
            return;
        case 1:
            for (int32_t index = 1; index < count; ++index) samples[index] += samples[index - 1];
            return;
        case 2:
            for (int32_t index = 2; index < count; ++index) {
                samples[index] += 2 * samples[index - 1] - samples[index - 2];
            }
            return;
        case 3:
            for (int32_t index = 3; index < count; ++index) {
                samples[index] += 3 * samples[index - 1] - 3 * samples[index - 2] +
                                  samples[index - 3];
            }
            return;
        default:
            for (int32_t index = 4; index < count; ++index) {
                samples[index] += 4 * samples[index - 1] - 6 * samples[index - 2] +
                                  4 * samples[index - 3] - samples[index - 4];
            }
            return;
    }
}

void FlacDecoderCore::restoreLpc(int32_t* samples, int32_t count, const int32_t* coefficients,
                                 int32_t order, int32_t shift) {
    for (int32_t index = order; index < count; ++index) {
        int64_t sum = 0;
        for (int32_t tap = 0; tap < order; ++tap) {
            sum += static_cast<int64_t>(coefficients[tap]) * samples[index - 1 - tap];
        }
        samples[index] += static_cast<int32_t>(sum >> shift);
    }
}

}  // namespace echotide
