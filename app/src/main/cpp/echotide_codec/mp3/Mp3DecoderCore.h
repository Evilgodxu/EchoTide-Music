// MP3（MPEG-1/2/2.5 Layer III）帧解码：帧头 → 侧信息 → 位储池 → Huffman →
// 反量化 → 立体声 → 重排序 → 混叠消除 → 混合滤波器组 → 多相合成。
//
// 不解容器、不裁样本：编码器延迟与填充由容器与接收器负责，本核只把一帧解成浮点平面。
// 帧间有状态（位储池、重叠窗、合成窗历史），实例由单个解码线程独占。
#ifndef ECHOTIDE_CODEC_MP3_DECODER_CORE_H_
#define ECHOTIDE_CODEC_MP3_DECODER_CORE_H_

#include <cstdint>

#include "../codec_common/CodecStatus.h"
#include "../codec_common/MsbBitReader.h"
#include "Mp3Tables.h"

namespace echotide {

/** 容器下发的流参数，只用于校验与缓冲定尺；真正的参数每帧从帧头重新读 */
struct Mp3Config {
    int32_t channelCount;
    int32_t sampleRate;
};

class Mp3DecoderCore {
public:
    explicit Mp3DecoderCore(const Mp3Config& config);
    ~Mp3DecoderCore();

    Mp3DecoderCore(const Mp3DecoderCore&) = delete;
    Mp3DecoderCore& operator=(const Mp3DecoderCore&) = delete;

    /**
     * 解一帧；成功返回本帧每声道样本数，失败返回 Status 负值。
     * data 只需含本帧，长度可以多给（末尾属于后续帧也无妨）。
     */
    int32_t decode(const uint8_t* data, int32_t length);

    /** 上一帧实际消耗的字节数（含帧头与填充位），用于在流里逐帧前进 */
    int32_t consumedBytes() const { return consumed_; }

    int32_t channelCount() const { return channelCount_; }
    int32_t sampleRate() const { return sampleRate_; }
    int32_t sampleCount() const { return frameSamples_; }

    /** 本帧解出的浮点平面，范围 [-1, 1] */
    const float* const* channels() const { return planePointers_; }

    /** 跳转后复位帧间状态：位储池、重叠窗、合成窗历史 */
    void reset();

private:
    static constexpr int32_t kMaxChannels = 2;
    static constexpr int32_t kMaxGranules = 2;
    static constexpr int32_t kGranuleLines = 576;
    static constexpr int32_t kMaxFrameSamples = kMaxGranules * kGranuleLines;
    static constexpr int32_t kSlotsPerGranule = 18;
    static constexpr int32_t kMaxSlots = kMaxGranules * kSlotsPerGranule;
    static constexpr int32_t kBandCount = 32;
    static constexpr int32_t kShortBandCount = 13;
    static constexpr int32_t kMaxScalefactors = 40;

    /** 位储池最多回溯的字节数 */
    static constexpr int32_t kReservoirBytes = 511;
    /** 单帧最大字节数：320 kbps / 32 kHz 的 Layer III 帧 */
    static constexpr int32_t kMaxFrameBytes = 1441;
    /** 位读取器的尾部零填充 */
    static constexpr int32_t kReaderPadding = 8;

    struct FrameHeader {
        int32_t version;  // 1 / 2 / 25
        int32_t bitrateKbps;
        int32_t sampleRate;
        int32_t channelMode;  // 0 立体声 1 联合立体声 2 双声道 3 单声道
        int32_t modeExtension;
        int32_t hasCrc;
        int32_t frameBytes;
        int32_t channelCount;
        int32_t granuleCount;
        int32_t sideInfoBytes;
    };

    struct GranuleChannel {
        int32_t part23Length;
        int32_t bigValues;
        int32_t globalGain;
        int32_t scalefacCompress;
        int32_t blockType;
        int32_t mixedBlock;
        int32_t tableSelect[3];
        int32_t subblockGain[3];
        int32_t regionPairs[3];
        int32_t preflag;
        int32_t scalefacScale;
        int32_t count1Table;
    };

    struct SideInfo {
        int32_t mainDataBegin;
        int32_t scfsi[kMaxChannels][4];
        GranuleChannel granule[kMaxGranules][kMaxChannels];
    };

    int32_t readHeader(const uint8_t* data, int32_t length);
    void readSideInfo(MsbBitReader& reader);
    int32_t loadMainData(const uint8_t* data, int32_t mainDataStart, int32_t mainDataBytes,
                         int32_t mainDataBegin, MsbBitReader& reader);
    void storeReservoir(int32_t mainDataBytes);

    int32_t readScalefactors(GranuleChannel& granule, int32_t channel, MsbBitReader& reader,
                             bool firstGranule);
    void computeExponents(const GranuleChannel& granule, int32_t channel);
    int32_t readHuffman(const GranuleChannel& granule, int32_t channel, MsbBitReader& reader,
                        int32_t dataEndBits);
    void stereoProcess(const GranuleChannel& left, const GranuleChannel& right);
    void reorderShort(const GranuleChannel& granule, int32_t channel);
    /**
     * 最后一个非零频域线所在的子带之后一位：其后的子带全是零，
     * IMDCT 与去混叠不必算，只搬一次重叠窗。
     */
    int32_t subbandLimit(int32_t channel) const;
    void aliasReduce(const GranuleChannel& granule, int32_t channel);
    void hybridFilterbank(const GranuleChannel& granule, int32_t channel, int32_t slotBase,
                          int32_t subbandLimit);
    void polyphaseSynthesis(int32_t channel, int32_t slotCount);

    /** 短块、混合块的带划分：混合块的低频带按长块处理 */
    void bandLayout(const GranuleChannel& granule, int32_t* longEnd, int32_t* shortStart) const;

    const int32_t channelCount_;
    const int32_t sampleRate_;
    const int32_t bandIndex_;
    const bool lsf_;

    FrameHeader header_;
    SideInfo side_;

    /** 位储池：前帧尾部在主数据之前，当前帧主数据紧随其后 */
    uint8_t reservoir_[kReservoirBytes + kMaxFrameBytes + kReaderPadding];
    int32_t reservoirBytes_ = 0;

    /** 比例因子：长块最多 22 组，短块 3 窗 × 13 带 */
    int32_t scalefac_[kMaxChannels][kMaxScalefactors];
    /** 第一个粒度的比例因子：第二个粒度按 scfsi 复用它 */
    int32_t scalefacFirst_[kMaxChannels][kMaxScalefactors];
    /** LSF 下比例因子取到上限即为非法的强度立体声位置 */
    uint64_t isIllegal_[kMaxChannels] = {};

    /** 反量化后的频域线，按 [声道][576] 排布 */
    float lines_[kMaxChannels][kGranuleLines];

    /** 每个频域线的指数增益 2^(exponent/4)，与 lines_ 一一对应；逐粒预计算，免去逐样本 ldexp */
    float scales_[kGranuleLines];

    /** 混合滤波器组输出：[声道][36 个时间槽][32 个带] */
    float subbandTime_[kMaxChannels][kMaxSlots][kBandCount];

    /** 混合滤波器组的重叠半窗 [声道][32][18] */
    float overlap_[kMaxChannels][kBandCount][kSlotsPerGranule];

    /** 多相合成的 512 点延迟线，每槽前移 32 [声道][512] */
    float synthesis_[kMaxChannels][512];

    float planes_[kMaxChannels][kMaxFrameSamples];
    const float* planePointers_[kMaxChannels];

    /** 常量矩阵与窗：构造时算好，解码期只做乘加 */
    float rotateMatrix_[kBandCount][kBandCount];
    float imdctMatrix_[36][18];
    float shortImdctMatrix_[12][6];
    float longWindow_[4][36];
    float shortWindow_[12];
    float isTableLsf_[2][2][32];

    int32_t frameSamples_ = 0;
    int32_t consumed_ = 0;
};

}  // namespace echotide

#endif  // ECHOTIDE_CODEC_MP3_DECODER_CORE_H_
