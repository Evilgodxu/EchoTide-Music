#include "OpusRangeDecoder.h"

namespace echotide {
namespace {

/** 区间解码器的固定参数，取自 RFC 6716 第 4.1 节 */
constexpr int32_t kSymbolBits = 8;
constexpr int32_t kCodeBits = 32;
constexpr int32_t kCodeExtra = 7;
constexpr uint32_t kCodeTop = 1u << 31;
constexpr uint32_t kCodeBottom = 1u << 23;
constexpr int32_t kUintBits = 8;

/** 原始位窗口一次最多能取出的位数，与参考实现的 32 位窗口一致 */
constexpr int32_t kWindowSize = 32;

}  // namespace

int32_t OpusRangeDecoder::integerLog(uint32_t value) {
    // 等价于 EC_ILOG：0 返回 0，其余返回最高有效位的位置 + 1
    int32_t result = 0;
    if (value & 0xFFFF0000u) { value >>= 16; result += 16; }
    if (value & 0x0000FF00u) { value >>= 8; result += 8; }
    if (value & 0x000000F0u) { value >>= 4; result += 4; }
    if (value & 0x0000000Cu) { value >>= 2; result += 2; }
    if (value & 0x00000002u) { result += 1; }
    return result + static_cast<int32_t>(value != 0);
}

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
    range_ = 1u << kCodeExtra;
    value_ = range_ - 1 - static_cast<uint32_t>(remainder_ >> (kSymbolBits - kCodeExtra));
    totalBits_ = kCodeBits + 1 - ((kCodeBits - kCodeExtra) / kSymbolBits) * kSymbolBits;
    error_ = false;
    normalize();
}

int32_t OpusRangeDecoder::readByte() {
    return offset_ < storage_ ? data_[offset_++] : 0;
}

int32_t OpusRangeDecoder::readByteFromEnd() {
    return endOffset_ < storage_ ? data_[storage_ - ++endOffset_] : 0;
}

void OpusRangeDecoder::normalize() {
    while (range_ <= kCodeBottom) {
        totalBits_ += kSymbolBits;
        range_ <<= kSymbolBits;
        uint32_t symbol = static_cast<uint32_t>(remainder_);
        remainder_ = readByte();
        symbol = ((symbol << kSymbolBits) | static_cast<uint32_t>(remainder_)) >>
                 (kSymbolBits - kCodeExtra);
        value_ = ((value_ << kSymbolBits) + (0xFFu & ~symbol)) & (kCodeTop - 1);
    }
}

uint32_t OpusRangeDecoder::decode(uint32_t ft) {
    const uint32_t scale = range_ / ft;
    scale_ = scale;
    const uint32_t quotient = value_ / scale;
    const uint32_t capped = quotient + 1 < ft ? quotient + 1 : ft;
    return ft - capped;
}

uint32_t OpusRangeDecoder::decodeBinary(int32_t ftb) {
    const uint32_t scale = range_ >> ftb;
    scale_ = scale;
    const uint32_t quotient = value_ / scale;
    const uint32_t limit = 1u << ftb;
    const uint32_t capped = quotient + 1 < limit ? quotient + 1 : limit;
    return limit - capped;
}

void OpusRangeDecoder::update(uint32_t fl, uint32_t fh, uint32_t ft) {
    const uint32_t scale = scale_;
    const uint32_t subtract = scale * (ft - fh);
    value_ -= subtract;
    range_ = fl > 0 ? scale * (fh - fl) : range_ - subtract;
    normalize();
}

int32_t OpusRangeDecoder::decodeBitLogp(int32_t logp) {
    const uint32_t range = range_;
    const uint32_t value = value_;
    const uint32_t split = range >> logp;
    const bool one = value < split;
    if (!one) value_ = value - split;
    range_ = one ? split : range - split;
    normalize();
    return one ? 1 : 0;
}

int32_t OpusRangeDecoder::decodeIcdf(const uint8_t* icdf, int32_t ftb) {
    uint32_t range = range_;
    const uint32_t value = value_;
    const uint32_t scale = range >> ftb;
    int32_t symbol = -1;
    uint32_t previous;
    uint32_t bound;
    do {
        previous = range;
        bound = scale * icdf[++symbol];
        range = bound;
    } while (value < bound);
    value_ = value - bound;
    range_ = previous - bound;
    normalize();
    return symbol;
}

uint32_t OpusRangeDecoder::decodeRawBits(int32_t bits) {
    uint32_t window = endWindow_;
    int32_t available = endWindowBits_;
    if (available < bits) {
        do {
            window |= static_cast<uint32_t>(readByteFromEnd()) << available;
            available += kSymbolBits;
        } while (available <= kWindowSize - kSymbolBits);
    }
    const uint32_t mask = bits >= 32 ? 0xFFFFFFFFu : ((1u << bits) - 1u);
    const uint32_t result = window & mask;
    endWindow_ = window >> bits;
    endWindowBits_ = available - bits;
    totalBits_ += bits;
    return result;
}

uint32_t OpusRangeDecoder::decodeUint(uint32_t ft) {
    if (ft <= 1) return 0;
    uint32_t limit = ft - 1;
    int32_t bits = integerLog(limit);
    if (bits > kUintBits) {
        bits -= kUintBits;
        const uint32_t ftHigh = (limit >> bits) + 1;
        const uint32_t high = decode(ftHigh);
        update(high, high + 1, ftHigh);
        const uint32_t result = (high << bits) | decodeRawBits(bits);
        if (result <= limit) return result;
        error_ = true;
        return limit;
    }
    const uint32_t symbol = decode(limit + 1);
    update(symbol, symbol + 1, limit + 1);
    return symbol;
}

int32_t OpusRangeDecoder::tell() const {
    return totalBits_ - integerLog(range_);
}

int32_t OpusRangeDecoder::tellFractional() const {
    uint32_t nbits = static_cast<uint32_t>(totalBits_) << kOpusBitResolution;
    int32_t log = integerLog(range_);
    uint32_t remainder = range_ >> (log - 16);
    // RFC 的迭代写法：每次把 log 的小数部分推进一位
    for (int32_t i = kOpusBitResolution; i-- > 0;) {
        remainder = (remainder * remainder) >> 15;
        const int32_t bit = static_cast<int32_t>(remainder >> 16);
        log = (log << 1) | bit;
        remainder >>= bit;
    }
    return static_cast<int32_t>(nbits - static_cast<uint32_t>(log));
}

}  // namespace echotide
