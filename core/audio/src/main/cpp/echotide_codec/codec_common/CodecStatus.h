// 解码器的统一状态码。
//
// 全部解码器共用同一套负返回值，JNI 桥与 Kotlin 侧只需要一份翻译表。
#ifndef ECHOTIDE_CODEC_CODEC_STATUS_H_
#define ECHOTIDE_CODEC_CODEC_STATUS_H_

#include <cstdint>

namespace echotide {

enum Status : int32_t {
    kOk = 0,
    /** 帧长为 0 或缓冲指针为空 */
    kEmptyFrame = -1,
    /** 位流在解出预期内容之前结束 */
    kStreamTruncated = -2,
    /** 位流出现实现不认识的语法元素 */
    kUnsupportedElement = -3,
    /** 帧头字段越界：位数、样本数、阶数等 */
    kHeaderOutOfRange = -4,
    /** 输出缓冲不够放下本帧 */
    kOutputTooSmall = -5,
    /** 解码器内部状态与流不匹配 */
    kStateMismatch = -6,
    /** 句柄无效或已销毁 */
    kInvalidHandle = -7,
    /** 整个输入区间里找不到可解的帧 */
    kFrameSyncLost = -8,
    /** 帧内容校验失败：帧尾 CRC-16、补位非零、或样本超出帧头声明的位深 */
    kFrameCorrupt = -9,
};

}  // namespace echotide

#endif  // ECHOTIDE_CODEC_CODEC_STATUS_H_
