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

class OpusRangeDecoder {
public:
    OpusRangeDecoder() : data_(nullptr) { reset(nullptr, 0); }

    OpusRangeDecoder(const uint8_t* data, int32_t length) { reset(data, length); }

    void reset(const uint8_t* data, int32_t length);

    /** 读一个 n 元符号，返回 [0, ft) 内的值；尚未用 update 收窄区间 */
    uint32_t decode(uint32_t ft);

    /** 与 decode() 相同，但 ft 是 2 的幂，省一次除法 */
    uint32_t decodeBinary(int32_t ftb);

    /** 用已选符号的累积区间 [fl, fh)/ft 更新状态 */
    void update(uint32_t fl, uint32_t fh, uint32_t ft);

    /** 读一个概率为 1/(1<<logp) 的 1；等价于 (fl,fh,ft)=(0,(1<<logp)-1,1<<logp) 的 0 */
    int32_t decodeBitLogp(int32_t logp);

    /** 按逆累积分布表读一个符号；表以 0 结尾，ftb 为表的位宽 */
    int32_t decodeIcdf(const uint8_t* icdf, int32_t ftb);

    /** 读 bits 个原始位（从帧尾向前） */
    uint32_t decodeRawBits(int32_t bits);

    /** 读 [0, ft) 内的均匀分布整数，ft 可以到 2^32-1 */
    uint32_t decodeUint(uint32_t ft);

    /** 已解码位数的上界（整位） */
    int32_t tell() const;

    /** 已解码位数的上界（1/8 位） */
    int32_t tellFractional() const;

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
    static int32_t integerLog(uint32_t value);

    int32_t readByte();
    int32_t readByteFromEnd();
    void normalize();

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
