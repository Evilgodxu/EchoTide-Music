#include "OpusRangeDecoder.h"

namespace echotide {

void OpusRangeDecoder::reset(const uint8_t* data, int32_t length) {
    data_ = data;
    storage_ = length;
    offset_ = 0;
    endOffset_ = 0;
    endWindow_ = 0;
    endWindowBits_ = 0;
    scale_ = 1;
    // 初始化时先读一个字节：高 7 位进入 value_，最低位留给第一次重归一化
    remainder_ = readByte();
    range_ = 1u << 7;
    value_ = range_ - 1 - static_cast<uint32_t>(remainder_ >> 1);
    totalBits_ = 32 + 1 - ((32 - 7) / 8) * 8;
    error_ = false;
    normalize();
}

}  // namespace echotide