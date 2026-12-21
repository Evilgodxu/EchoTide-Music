// Opus 的区间解码器（RFC 6716 4.1）。
//
// 所有算术都是位精确的 32 位无符号整数：val 与 rng 的每一次更新都决定
// 后面读到的符号，差一个字节就会让整帧解错。
// 原始位（raw bits）从帧尾向前读，与区间码的数据可以重叠，这是规范允许的。
#ifndef ECHOTIDE_CODEC_OPUS_RANGE_DECODER_H_
#define ECHOTIDE_CODEC_OPUS_RANGE_DECODER_H_

#include <cstdint>

namespace echotide {

/** 1/8 位精度，CELT 的比特分配按这个单位计算 */
constexpr int32_t kOpusBitResolution = 3;

/**
 * 热路径：每帧要取上千个符号，decode/update/normalize 若按普通函数跨 TU 调用，
 * 函数调用与栈帧开销会和算术本身同量级，故全部定义在头文件里内联。
 */
class OpusRangeDecoder {
public:
    OpusRangeDecoder() : data_(nullptr) { reset(nullptr, 0); }

    OpusRangeDecoder(const uint8_t* data, int32_t length) { reset(data, length); }

    void reset(const uint8_t* data, int32_t length);

    /** 读一个 n 元符号，返回 [0, ft) 内的值；尚未用 update 收窄区间 */
    uint32_t decode(uint32_t ft) {
        const uint32_t scale = range_ / ft;
        scale_ = scale;
        const uint32_t quotient = value_ / scale;
        const uint32_t capped = quotient + 1 < ft ? quotient + 1 : ft;
        return ft - capped;
    }

    /** 与 decode() 相同，但 ft 是 2 的幂，省一次除法 */
    uint32_t decodeBinary(int32_t ftb) {
        const uint32_t scale = range_ >> ftb;
        scale_ = scale;
        const uint32_t quotient = value_ / scale;
        const uint32_t limit = 1u << ftb;
        const uint32_t capped = quotient + 1 < limit ? quotient + 1 : limit;
        return limit - capped;
    }

    /** 用已选符号的累积区间 [fl, fh)/ft 更新状态 */
    void update(uint32_t fl, uint32_t fh, uint32_t ft) {
        const uint32_t scale = scale_;
        const uint32_t subtract = scale * (ft - fh);
        value_ -= subtract;
        range_ = fl > 0 ? scale * (fh - fl) : range_ - subtract;
        normalize();
    }

    /** 读一个概率为 1/(1<<logp) 的 1；等价于 (fl,fh,ft)=(0,(1<<logp)-1,1<<logp) 的 0 */
    int32_t decodeBitLogp(int32_t logp) {
        const uint32_t range = range_;
        const uint32_t value = value_;
        const uint32_t split = range >> logp;
        const bool one = value < split;
        if (!one) value_ = value - split;
        range_ = one ? split : range - split;
        normalize();
        return one ? 1 : 0;
    }

    /** 按逆累积分布表读一个符号；表以 0 结尾，ftb 为表的位宽 */
    int32_t decodeIcdf(const uint8_t* icdf, int32_t ftb) {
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

    /** 读 bits 个原始位（从帧尾向前） */
    uint32_t decodeRawBits(int32_t bits) {
        uint32_t window = endWindow_;
        int32_t available = endWindowBits_;
        if (available < bits) {
            do {
                window |= static_cast<uint32_t>(readByteFromEnd()) << available;
                available += 8;
            } while (available <= 32 - 8);
        }
        const uint32_t mask = bits >= 32 ? 0xFFFFFFFFu : ((1u << bits) - 1u);
        const uint32_t result = window & mask;
        endWindow_ = window >> bits;
        endWindowBits_ = available - bits;
        totalBits_ += bits;
        return result;
    }

    /** 读 [0, ft) 内的均匀分布整数，ft 可以到 2^32-1 */
    uint32_t decodeUint(uint32_t ft) {
        if (ft <= 1) return 0;
        uint32_t limit = ft - 1;
        int32_t bits = integerLog(limit);
        if (bits > 8) {
            bits -= 8;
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

    /** 已解码位数的上界（整位） */
    int32_t tell() const { return totalBits_ - integerLog(range_); }

    /** 已解码位数的上界（1/8 位） */
    int32_t tellFractional() const {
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

    /** 当前区间大小，PLC 与 anti-collapse 的伪随机种子要用 */
    uint32_t range() const { return range_; }

    /** 帧的字节数（tell 的预算按 8 倍计算） */
    int32_t storage() const { return storage_; }

    /**
     * 过渡包尾部带冗余帧时，主层只能读到剩余字节：raw bits 与越界补零都按收缩后的长度算。
     */
    void shrinkStorage(int32_t bytes) {
        storage_ -= bytes;
        if (storage_ < 0) storage_ = 0;
        if (offset_ > storage_) offset_ = storage_;
    }

    /** 静音帧把已用位数直接推到帧尾，后续的原始位读取仍按实际数据 */
    void forceTell(int32_t bits) { totalBits_ += bits - tell(); }

    bool failed() const { return error_; }

private:
    static int32_t integerLog(uint32_t value) {
        // 等价于 EC_ILOG：0 返回 0，其余返回最高有效位的位置 + 1
        int32_t result = 0;
        if (value & 0xFFFF0000u) { value >>= 16; result += 16; }
        if (value & 0x0000FF00u) { value >>= 8; result += 8; }
        if (value & 0x000000F0u) { value >>= 4; result += 4; }
        if (value & 0x0000000Cu) { value >>= 2; result += 2; }
        if (value & 0x00000002u) { result += 1; }
        return result + static_cast<int32_t>(value != 0);
    }

    int32_t readByte() { return offset_ < storage_ ? data_[offset_++] : 0; }

    int32_t readByteFromEnd() {
        return endOffset_ < storage_ ? data_[storage_ - ++endOffset_] : 0;
    }

    void normalize() {
        while (range_ <= (1u << 23)) {
            totalBits_ += 8;
            range_ <<= 8;
            uint32_t symbol = static_cast<uint32_t>(remainder_);
            remainder_ = readByte();
            symbol = ((symbol << 8) | static_cast<uint32_t>(remainder_)) >> 1;
            value_ = ((value_ << 8) + (0xFFu & ~symbol)) & ((1u << 31) - 1);
        }
    }

    const uint8_t* data_;
    int32_t storage_;
    int32_t offset_;
    int32_t endOffset_;
    uint32_t endWindow_;
    int32_t endWindowBits_;
    /** decode()/decodeBinary() 算出的 1/range，update() 必须沿用同一个商 */
    uint32_t scale_;
    uint32_t range_;
    uint32_t value_;
    int32_t remainder_;
    int32_t totalBits_;
    bool error_;
};

}  // namespace echotide

#endif  // ECHOTIDE_CODEC_OPUS_RANGE_DECODER_H_