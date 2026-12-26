// MSB 在前的位流读取器，一次取位不超过 32 位。
//
// 越界读按 0 补齐而不是读残留字节：同一条流不会因前一条数据而解出不同结果。
// 缓冲尾部须留出 kPadding 字节的零，取位窗口才不需要逐位判断边界。
#ifndef ECHOTIDE_CODEC_MSB_BIT_READER_H_
#define ECHOTIDE_CODEC_MSB_BIT_READER_H_

#include <cstdint>
#include <cstring>

namespace echotide {

class MsbBitReader {
public:
    /** 取位窗口最多越过数据末尾的字节数，调用方须在尾部补齐这么多 0 */
    static constexpr int32_t kPadding = 8;

    MsbBitReader() : data_(nullptr), sizeBits_(0), pos_(0) {}

    MsbBitReader(const uint8_t* data, int32_t sizeBits) { reset(data, sizeBits); }

    void reset(const uint8_t* data, int32_t sizeBits) {
        data_ = data;
        sizeBits_ = sizeBits;
        pos_ = 0;
        cachedWordByte_ = -1;
    }

    int32_t position() const { return pos_; }

    int32_t sizeBits() const { return sizeBits_; }

    int32_t bitsLeft() const { return sizeBits_ - pos_; }

    /** 对齐到下一个字节边界，用于 ADTS 之类的字节对齐字段 */
    void align() { pos_ = (pos_ + 7) & ~7; }

    /** 可为负，用于归还已读位 */
    void seek(int32_t position) { pos_ = position; }

    void skip(int32_t count) { pos_ += count; }

    uint32_t read(int32_t count) {
        const uint32_t value = peek(count);
        pos_ += count;
        return value;
    }

    /** 按补码读取有符号定长字段 */
    int32_t readSigned(int32_t count) {
        const uint32_t raw = read(count);
        if (count >= 32) return static_cast<int32_t>(raw);
        const uint32_t signBit = 1u << (count - 1);
        return static_cast<int32_t>((raw ^ signBit) - signBit);
    }

    uint32_t peek(int32_t count) const {
        if (count <= 0) return 0;
        const int32_t bitOffset = pos_ & 7;
        if (pos_ >= 0 && pos_ + count <= sizeBits_) {
            // 尾部补齐 8 字节，0..7 位偏移下的 32 位取位都落在缓冲内。
            // 同一字节窗口内的连续取位复用同一份 64 位字：Huffman 每符号两次取位，
            // 逐次 memcpy+bswap 的开销比解码本身还大，故按字节偏移缓存，跨字节时才重取。
            const int32_t byteOffset = pos_ >> 3;
            if (byteOffset != cachedWordByte_) {
                uint64_t word;
                std::memcpy(&word, data_ + byteOffset, sizeof(word));
                cachedWord_ = __builtin_bswap64(word);
                cachedWordByte_ = byteOffset;
            }
            const uint32_t mask = count == 32 ? 0xFFFFFFFFu : ((1u << count) - 1u);
            return static_cast<uint32_t>(cachedWord_ >> (64 - bitOffset - count)) & mask;
        }
        // 越界与尾部：逐位取，缺失的位按 0 补
        uint32_t result = 0;
        for (int32_t index = 0; index < count; ++index) {
            const int32_t bit = pos_ + index;
            uint32_t bitValue = 0;
            if (bit >= 0 && bit < sizeBits_) {
                bitValue = (data_[bit >> 3] >> (7 - (bit & 7))) & 1u;
            }
            result = (result << 1) | bitValue;
        }
        return result;
    }

    /**
     * 读一元码并返回 0 的个数（FLAC 的 Rice 商），位置越过结尾的 1。
     * 剩余位里没有 1 时返回 -1，位置不动：这类码字长度没有上限，
     * 只能由位流边界判定结束，不能拿固定阈值把合法的大商当坏流。
     */
    int32_t readUnaryZeros() {
        int32_t zeros = 0;
        while (true) {
            const int32_t remaining = sizeBits_ - pos_;
            if (remaining <= 0) return -1;
            // 越界位按 0 补，故窗口为 0 且不足 32 位即说明剩下的位全是 0
            const uint32_t window = peek(32);
            if (window != 0) {
                const int32_t run = __builtin_clz(window);
                pos_ += run + 1;
                return zeros + run;
            }
            if (remaining < 32) return -1;
            pos_ += 32;
            zeros += 32;
        }
    }

    /**
     * 读一个 Rice 码字：一元商 + parameter 位余数，返回未 zigzag 的原始值。
     * 32 位窗口内装得下时只取一次位（多数码字如此），装不下再走逐段路径。
     * 位流不足时返回 false，位置不动。
     */
    bool readRice(uint32_t parameter, uint64_t* value) {
        if (sizeBits_ - pos_ >= 32) {
            const uint32_t window = peek(32);
            if (window != 0) {
                const int32_t run = __builtin_clz(window);
                const int32_t need = run + 1 + static_cast<int32_t>(parameter);
                if (need <= 32) {
                    // 商与结束位占满整个窗口时余数为空（只在 parameter 为 0 时出现）
                    const int32_t shift = run + 1;
                    const uint32_t rest = shift == 32 ? 0u : (window << shift);
                    const uint64_t remainder =
                            parameter == 0 ? 0 : static_cast<uint64_t>(rest) >> (32 - parameter);
                    *value = (static_cast<uint64_t>(run) << parameter) | remainder;
                    pos_ += need;
                    return true;
                }
            }
        }
        const int32_t quotient = readUnaryZeros();
        if (quotient < 0) return false;
        *value = (static_cast<uint64_t>(quotient) << parameter) | read(parameter);
        return true;
    }

    /** 当前位起连续 1 的个数（ALAC 的 Golomb 前缀）；满 32 位返回 32 */
    int32_t leadingOnes() const {
        const uint32_t inverted = ~peek(32);
        return inverted == 0 ? 32 : __builtin_clz(inverted);
    }

    /**
     * 取 64 位窗口，pos 不在字节边界时拼上下一字节的高位。
     * 调用方须保证 bitsLeft() >= 64：此时第 9 个字节最多落在尾部补零区。
     */
    uint64_t peek64() const {
        const int32_t byteOffset = pos_ >> 3;
        const int32_t bitOffset = pos_ & 7;
        uint64_t word;
        std::memcpy(&word, data_ + byteOffset, sizeof(word));
        word = __builtin_bswap64(word);
        if (bitOffset == 0) return word;
        const uint64_t next = data_[byteOffset + 8];
        return (word << bitOffset) | (next >> (8 - bitOffset));
    }

private:
    const uint8_t* data_;
    int32_t sizeBits_;
    int32_t pos_;
    /** 缓存的 64 位取位窗口与它对应的字节偏移；-1 表示需要重取 */
    mutable uint64_t cachedWord_ = 0;
    mutable int32_t cachedWordByte_ = -1;
};

}  // namespace echotide

#endif  // ECHOTIDE_CODEC_MSB_BIT_READER_H_
