// FLAC 帧解码实现。
//
// 只出整数样本，位流读取复用 codec_common/MsbBitReader（FLAC 全流都是 MSB 在前）。
// 帧头 CRC-8 用于对齐帧头，帧尾 CRC-16 与补位位用于整帧校验，坏帧一律拒收，
// 由 decodeResynced 重同步——与官方 1.5.0 的处理一致。
// 32 位流的侧声道需要 33 位，单独走 int64 缓冲，其余路径仍是 int32。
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

/** 帧尾 CRC-16 的查表；多项式 0x8005，与官方 crc.c 一致 */
constexpr int32_t kCrc16TableCount = 8;
constexpr int32_t kCrc16TableSize = 256;

/**
 * 8 张 256 项表对应一次处理 8 字节（slicing-by-8）。
 * 表在解码器构造时按需生成：4 KB 留在可写内存里，比放进只读段更省包体。
 */
void BuildCrc16Tables(uint16_t* tables) {
    for (int32_t index = 0; index < kCrc16TableSize; ++index) {
        uint16_t crc = static_cast<uint16_t>(index << 8);
        for (int32_t bit = 0; bit < 8; ++bit) {
            crc = (crc & 0x8000) != 0 ? static_cast<uint16_t>((crc << 1) ^ 0x8005)
                                      : static_cast<uint16_t>(crc << 1);
        }
        tables[index] = crc;
    }
    for (int32_t table = 1; table < kCrc16TableCount; ++table) {
        const uint16_t* previous = tables + (table - 1) * kCrc16TableSize;
        uint16_t* current = tables + table * kCrc16TableSize;
        for (int32_t index = 0; index < kCrc16TableSize; ++index) {
            current[index] = static_cast<uint16_t>((previous[index] << 8) ^
                                                   tables[previous[index] >> 8]);
        }
    }
}

uint16_t Crc16(const uint8_t* data, int32_t length, const uint16_t* tables) {
    uint16_t crc = 0;
    int32_t offset = 0;
    for (; offset + 8 <= length; offset += 8) {
        uint64_t word;
        std::memcpy(&word, data + offset, sizeof(word));
        word = __builtin_bswap64(word);
        crc = static_cast<uint16_t>(crc ^ (word >> 48));
        crc = static_cast<uint16_t>(tables[7 * kCrc16TableSize + (crc >> 8)] ^
                                    tables[6 * kCrc16TableSize + (crc & 0xFF)] ^
                                    tables[5 * kCrc16TableSize + ((word >> 40) & 0xFF)] ^
                                    tables[4 * kCrc16TableSize + ((word >> 32) & 0xFF)] ^
                                    tables[3 * kCrc16TableSize + ((word >> 24) & 0xFF)] ^
                                    tables[2 * kCrc16TableSize + ((word >> 16) & 0xFF)] ^
                                    tables[1 * kCrc16TableSize + ((word >> 8) & 0xFF)] ^
                                    tables[word & 0xFF]);
    }
    for (; offset < length; ++offset) {
        crc = static_cast<uint16_t>(tables[(crc >> 8) ^ data[offset]] ^ (crc << 8));
    }
    return crc;
}

int32_t* AllocSamples(int32_t count) {
    return static_cast<int32_t*>(std::calloc(static_cast<size_t>(count), sizeof(int32_t)));
}

int64_t* AllocWideSamples(int32_t count) {
    return static_cast<int64_t*>(std::calloc(static_cast<size_t>(count), sizeof(int64_t)));
}

/** 阶数是编译期常量时内层累加会被完全展开，省掉每样本的循环与下标计算 */
template <int32_t kOrder>
void RestoreLpcOrder(int32_t* samples, int32_t count, const int32_t* coefficients,
                     int32_t shift) {
    for (int32_t index = kOrder; index < count; ++index) {
        int64_t sum = 0;
        for (int32_t tap = 0; tap < kOrder; ++tap) {
            sum += static_cast<int64_t>(coefficients[tap]) * samples[index - 1 - tap];
        }
        samples[index] += static_cast<int32_t>(sum >> shift);
    }
}

using LpcRestoreFn = void (*)(int32_t*, int32_t, const int32_t*, int32_t);

/**
 * 常见阶数走展开版本，其余走通用循环。
 * 用表分发而不是在每个 case 里直调，避免编译器把特化各自内联造成体积膨胀。
 */
constexpr int32_t kLpcUnrolledOrder = 12;
constexpr LpcRestoreFn kLpcRestore[kLpcUnrolledOrder + 1] = {
        nullptr,
        &RestoreLpcOrder<1>,  &RestoreLpcOrder<2>,  &RestoreLpcOrder<3>,
        &RestoreLpcOrder<4>,  &RestoreLpcOrder<5>,  &RestoreLpcOrder<6>,
        &RestoreLpcOrder<7>,  &RestoreLpcOrder<8>,  &RestoreLpcOrder<9>,
        &RestoreLpcOrder<10>, &RestoreLpcOrder<11>, &RestoreLpcOrder<12>,
};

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
      skippedBytes_(0),
      sideInUse_(false) {
    channels_ = static_cast<int32_t**>(std::calloc(static_cast<size_t>(channelCount_),
                                                   sizeof(int32_t*)));
    channelSamples_ = AllocSamples(maxBlockSize_ * channelCount_);
    for (int32_t index = 0; index < channelCount_; ++index) {
        channels_[index] = channelSamples_ + index * maxBlockSize_;
    }
    residual_ = AllocSamples(maxBlockSize_);
    coefficients_ = AllocSamples(kMaxLpcOrder);
    side_ = AllocWideSamples(maxBlockSize_);
    BuildCrc16Tables(crcTables_);
}

FlacDecoderCore::~FlacDecoderCore() {
    std::free(channels_);
    std::free(channelSamples_);
    std::free(residual_);
    std::free(coefficients_);
    std::free(side_);
}

void FlacDecoderCore::ensureCapacity(int32_t blockSize) {
    if (blockSize <= maxBlockSize_) return;
    std::free(channelSamples_);
    std::free(residual_);
    std::free(side_);
    maxBlockSize_ = blockSize;
    channelSamples_ = AllocSamples(maxBlockSize_ * channelCount_);
    for (int32_t index = 0; index < channelCount_; ++index) {
        channels_[index] = channelSamples_ + index * maxBlockSize_;
    }
    residual_ = AllocSamples(maxBlockSize_);
    side_ = AllocWideSamples(maxBlockSize_);
}

int32_t FlacDecoderCore::decode(const uint8_t* data, int32_t length) {
    consumed_ = 0;
    if (data == nullptr || length <= 0) return kEmptyFrame;
    reader_.reset(data, length * 8);
    int32_t status = readFrameHeader(data);
    if (status != kOk) return status;
    status = readSubframes(assignment_);
    if (status != kOk) return status;

    // 子帧结束补齐到字节，补位必须为 0，再跟两字节 CRC-16；CRC 覆盖整帧
    const int32_t padBits = (8 - (reader_.position() & 7)) & 7;
    if (padBits > 0 && reader_.read(padBits) != 0) return kFrameCorrupt;
    const int32_t frameBytes = reader_.position() / 8;
    if (frameBytes + 2 > length) return kStreamTruncated;
    const uint16_t expected = static_cast<uint16_t>(reader_.read(16));
    if (Crc16(data, frameBytes, crcTables_) != expected) return kFrameCorrupt;
    consumed_ = frameBytes + 2;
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
    const bool variableBlockSize = reader_.read(1) != 0;

    const int32_t blockSizeCode = static_cast<int32_t>(reader_.read(4));
    const int32_t sampleRateCode = static_cast<int32_t>(reader_.read(4));
    const int32_t assignment = static_cast<int32_t>(reader_.read(4));
    const int32_t sizeCode = static_cast<int32_t>(reader_.read(3));
    if (reader_.read(1) != 0) return kHeaderOutOfRange;

    int32_t status = readCodedNumber(variableBlockSize);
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
    // 输出接口与 PcmWriter 都按 STREAMINFO 的声道数工作，帧内改声道无法安全落盘，整帧拒收
    if (frameChannels != channelCount_) return kStateMismatch;

    // 帧头到 CRC 字节为止按字节对齐，逐字节算校验
    const int32_t headerBytes = reader_.position() / 8;
    const uint8_t expected = static_cast<uint8_t>(reader_.read(8));
    if (Crc8(data, headerBytes) != expected) return kHeaderOutOfRange;

    assignment_ = assignment;
    return kOk;
}

int32_t FlacDecoderCore::readCodedNumber(bool variableBlockSize) {
    const uint32_t first = reader_.read(8);
    int32_t extraBytes = 0;
    uint64_t value = first;
    if (first < 0x80) {
        extraBytes = 0;
    } else if ((first & 0xE0) == 0xC0) {
        extraBytes = 1;
        value = first & 0x1F;
    } else if ((first & 0xF0) == 0xE0) {
        extraBytes = 2;
        value = first & 0x0F;
    } else if ((first & 0xF8) == 0xF0) {
        extraBytes = 3;
        value = first & 0x07;
    } else if ((first & 0xFC) == 0xF8) {
        extraBytes = 4;
        value = first & 0x03;
    } else if ((first & 0xFE) == 0xFC) {
        extraBytes = 5;
        value = first & 0x01;
    } else if (first == 0xFE) {
        extraBytes = 6;
        value = 0;
    } else {
        return kHeaderOutOfRange;
    }
    for (int32_t index = 0; index < extraBytes; ++index) {
        const uint32_t next = reader_.read(8);
        if ((next & 0xC0) != 0x80) return kHeaderOutOfRange;
        value = (value << 6) | (next & 0x3F);
    }
    // RFC 9639 9.1.5：编码需为最短形式；帧号最多 31 位（6 字节），样本号最多 36 位（7 字节）
    int32_t minimalExtra;
    if (value <= 0x7FULL) {
        minimalExtra = 0;
    } else if (value <= 0x7FFULL) {
        minimalExtra = 1;
    } else if (value <= 0xFFFFULL) {
        minimalExtra = 2;
    } else if (value <= 0x1FFFFFULL) {
        minimalExtra = 3;
    } else if (value <= 0x3FFFFFFULL) {
        minimalExtra = 4;
    } else if (value <= 0x7FFFFFFFULL) {
        minimalExtra = 5;
    } else if (value <= 0xFFFFFFFFFULL) {
        minimalExtra = 6;
    } else {
        return kHeaderOutOfRange;
    }
    if (minimalExtra != extraBytes) return kHeaderOutOfRange;
    if (!variableBlockSize && extraBytes > 5) return kHeaderOutOfRange;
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
        if (reader_.read(8) == 0) return kHeaderOutOfRange;
    } else if (code == 13 || code == 14) {
        if (reader_.read(16) == 0) return kHeaderOutOfRange;
    }
    return kOk;
}

int32_t FlacDecoderCore::readSubframes(int32_t assignment) {
    sideInUse_ = false;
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

    // 立体声解相关：侧声道多一位，32 位流里放在 int64 缓冲，还原后仍落在 frameBits_ 范围内
    if (assignment == 8) {
        int32_t* left = channels_[0];
        int32_t* right = channels_[1];
        if (sideInUse_) {
            for (int32_t index = 0; index < blockSize_; ++index) {
                right[index] = static_cast<int32_t>(static_cast<int64_t>(left[index]) - side_[index]);
            }
        } else {
            for (int32_t index = 0; index < blockSize_; ++index) {
                right[index] = left[index] - right[index];
            }
        }
    } else if (assignment == 9) {
        int32_t* left = channels_[0];
        int32_t* right = channels_[1];
        if (sideInUse_) {
            for (int32_t index = 0; index < blockSize_; ++index) {
                left[index] = static_cast<int32_t>(side_[index] + static_cast<int64_t>(right[index]));
            }
        } else {
            for (int32_t index = 0; index < blockSize_; ++index) {
                left[index] = left[index] + right[index];
            }
        }
    } else if (assignment == 10) {
        int32_t* mid = channels_[0];
        int32_t* right = channels_[1];
        for (int32_t index = 0; index < blockSize_; ++index) {
            const int64_t sideValue = sideInUse_ ? side_[index] : right[index];
            const int64_t merged = ((static_cast<int64_t>(mid[index]) << 1) | (sideValue & 1));
            mid[index] = static_cast<int32_t>((merged + sideValue) >> 1);
            right[index] = static_cast<int32_t>((merged - sideValue) >> 1);
        }
    }
    return validateSamples();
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
    if (bits < 1 || bits > 33) return kHeaderOutOfRange;

    // 32 位流的侧声道是 33 位，放不进 int32：整条子帧解码与还原都改走 int64 缓冲
    const bool wide = channelBits > 32;
    int32_t* samples = wide ? nullptr : channels_[channel];
    int64_t* wideSamples = side_;
    if (wide) sideInUse_ = true;

    int32_t status = kOk;
    if (type == 0) {
        if (wide) {
            const int64_t value = readWideSigned(bits);
            for (int32_t index = 0; index < blockSize_; ++index) wideSamples[index] = value;
        } else {
            const int32_t value = reader_.readSigned(bits);
            for (int32_t index = 0; index < blockSize_; ++index) samples[index] = value;
        }
    } else if (type == 1) {
        if (wide) {
            for (int32_t index = 0; index < blockSize_; ++index) {
                wideSamples[index] = readWideSigned(bits);
            }
        } else {
            for (int32_t index = 0; index < blockSize_; ++index) {
                samples[index] = reader_.readSigned(bits);
            }
        }
    } else if (type >= 8 && type <= 12) {
        const int32_t order = type - 8;
        if (order >= blockSize_) return kHeaderOutOfRange;
        if (wide) {
            for (int32_t index = 0; index < order; ++index) {
                wideSamples[index] = readWideSigned(bits);
            }
            status = readResidual(residual_, blockSize_ - order, order);
            if (status == kOk) {
                restoreFixedWide(residual_, wideSamples + order, blockSize_ - order, order);
            }
        } else {
            for (int32_t index = 0; index < order; ++index) {
                samples[index] = reader_.readSigned(bits);
            }
            status = readResidual(samples + order, blockSize_ - order, order);
            if (status == kOk) restoreFixed(samples, blockSize_, order);
        }
    } else if (type >= 32) {
        const int32_t order = (type & 0x1F) + 1;
        if (order >= blockSize_) return kHeaderOutOfRange;
        if (wide) {
            for (int32_t index = 0; index < order; ++index) {
                wideSamples[index] = readWideSigned(bits);
            }
        } else {
            for (int32_t index = 0; index < order; ++index) {
                samples[index] = reader_.readSigned(bits);
            }
        }
        // 字段顺序是精度、移位量、系数；移位量在系数之前，写反会让整帧样本全错
        const int32_t precisionCode = static_cast<int32_t>(reader_.read(4));
        // 4 位精度码 15 对应的 16 位系数没有定义，官方按坏帧处理
        if (precisionCode == 15) return kHeaderOutOfRange;
        const int32_t precision = precisionCode + 1;
        // 移位量是有符号 5 位，负值非法
        const int32_t shift = static_cast<int32_t>(reader_.readSigned(5));
        if (shift < 0) return kHeaderOutOfRange;
        for (int32_t index = 0; index < order; ++index) {
            coefficients_[index] = reader_.readSigned(precision);
        }
        if (wide) {
            status = readResidual(residual_, blockSize_ - order, order);
            if (status == kOk) {
                restoreLpcWide(residual_, wideSamples + order, blockSize_ - order, coefficients_,
                               order, shift);
            }
        } else {
            status = readResidual(samples + order, blockSize_ - order, order);
            if (status == kOk) restoreLpc(samples, blockSize_, coefficients_, order, shift);
        }
    } else {
        return kUnsupportedElement;
    }

    // 被移出的低位补回
    if (status == kOk && wasted > 0) {
        if (wide) {
            for (int32_t index = 0; index < blockSize_; ++index) wideSamples[index] <<= wasted;
        } else {
            for (int32_t index = 0; index < blockSize_; ++index) samples[index] <<= wasted;
        }
    }
    return status;
}

int64_t FlacDecoderCore::readWideSigned(int32_t bits) {
    int64_t value = 0;
    int32_t remaining = bits;
    while (remaining > 0) {
        // 按 24 位分块，避免一次性取到 32 位以上
        const int32_t take = remaining > 24 ? 24 : remaining;
        value = (value << take) | static_cast<int64_t>(reader_.read(take));
        remaining -= take;
    }
    if (bits < 64) {
        const int64_t signBit = int64_t{1} << (bits - 1);
        value = (value ^ signBit) - signBit;
    }
    return value;
}

int32_t FlacDecoderCore::readResidual(int32_t* out, int32_t count, int32_t order) {
    const int32_t method = static_cast<int32_t>(reader_.read(2));
    if (method > 1) return kUnsupportedElement;
    const int32_t partitionOrder = static_cast<int32_t>(reader_.read(4));
    const int32_t partitions = 1 << partitionOrder;
    const int32_t partitionSize = blockSize_ >> partitionOrder;
    if (partitionSize == 0) return kHeaderOutOfRange;
    // RFC 9639 9.2.7：分区大小必须严格大于预测阶数，首分区至少要有一个残差样本
    if (partitionSize <= order) return kHeaderOutOfRange;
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
        int32_t index = 0;
        while (index < length) {
            // 批量路径：一个 64 位窗口里连续解多个码字，装不下再退回单样本
            if (reader_.bitsLeft() >= 64) {
                uint64_t window = reader_.peek64();
                int32_t packed = 0;
                int32_t consumed = 0;
                const int32_t remaining = length - index;
                while (packed < remaining && window != 0) {
                    const int32_t run = __builtin_clzll(window);
                    const int32_t need = run + 1 + static_cast<int32_t>(parameter);
                    // 跨出窗口的码字交给单样本路径，避免用移位补进来的假 0 当商
                    if (consumed + need > 64) break;
                    const int32_t shift = run + 1;
                    const uint64_t rest = shift == 64 ? 0 : (window << shift);
                    const uint64_t remainder =
                            parameter == 0 ? 0 : (rest >> (64 - parameter));
                    const uint64_t value =
                            (static_cast<uint64_t>(run) << parameter) | remainder;
                    // 残差须可放入 32 位有符号补码且不能等于最小负值（折叠值 0xFFFFFFFF）
                    if (value >= 0xFFFFFFFFULL) return kFrameCorrupt;
                    out[produced + packed] = (value & 1u) != 0
                                                     ? -static_cast<int32_t>((value + 1) >> 1)
                                                     : static_cast<int32_t>(value >> 1);
                    ++packed;
                    consumed += need;
                    if (need == 64) break;
                    window <<= need;
                }
                if (packed > 0) {
                    reader_.skip(consumed);
                    produced += packed;
                    index += packed;
                    continue;
                }
            }
            uint64_t unsignedValue = 0;
            if (!reader_.readRice(parameter, &unsignedValue)) return kStreamTruncated;
            if (unsignedValue >= 0xFFFFFFFFULL) return kFrameCorrupt;
            out[produced++] = (unsignedValue & 1u) != 0
                                      ? -static_cast<int32_t>((unsignedValue + 1) >> 1)
                                      : static_cast<int32_t>(unsignedValue >> 1);
            ++index;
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
    if (order >= 1 && order <= kLpcUnrolledOrder) {
        kLpcRestore[order](samples, count, coefficients, shift);
        return;
    }
    for (int32_t index = order; index < count; ++index) {
        int64_t sum = 0;
        for (int32_t tap = 0; tap < order; ++tap) {
            sum += static_cast<int64_t>(coefficients[tap]) * samples[index - 1 - tap];
        }
        samples[index] += static_cast<int32_t>(sum >> shift);
    }
}

void FlacDecoderCore::restoreFixedWide(const int32_t* residual, int64_t* samples,
                                       int32_t count, int32_t order) {
    for (int32_t index = 0; index < count; ++index) {
        int64_t predicted = 0;
        switch (order) {
            case 0:
                break;
            case 1:
                predicted = samples[index - 1];
                break;
            case 2:
                predicted = 2 * samples[index - 1] - samples[index - 2];
                break;
            case 3:
                predicted = 3 * samples[index - 1] - 3 * samples[index - 2] + samples[index - 3];
                break;
            default:
                predicted = 4 * samples[index - 1] - 6 * samples[index - 2] +
                            4 * samples[index - 3] - samples[index - 4];
                break;
        }
        samples[index] = residual[index] + predicted;
    }
}

void FlacDecoderCore::restoreLpcWide(const int32_t* residual, int64_t* samples, int32_t count,
                                     const int32_t* coefficients, int32_t order, int32_t shift) {
    for (int32_t index = 0; index < count; ++index) {
        int64_t sum = 0;
        for (int32_t tap = 0; tap < order; ++tap) {
            sum += static_cast<int64_t>(coefficients[tap]) * samples[index - 1 - tap];
        }
        samples[index] = static_cast<int64_t>(residual[index]) + (sum >> shift);
    }
}

int32_t FlacDecoderCore::validateSamples() const {
    const int32_t shift = 32 - frameBits_;
    const int32_t lower = INT32_MIN >> shift;
    const int32_t upper = INT32_MAX >> shift;
    for (int32_t channel = 0; channel < channelCount_; ++channel) {
        const int32_t* samples = channels_[channel];
        for (int32_t index = 0; index < blockSize_; ++index) {
            if (samples[index] < lower || samples[index] > upper) return kFrameCorrupt;
        }
    }
    return kOk;
}

}  // namespace echotide
