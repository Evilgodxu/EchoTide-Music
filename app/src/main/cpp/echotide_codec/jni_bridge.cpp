// 解码库的 JNI 桥：只做参数搬运与句柄转换，解码与 PCM 写出都在 native。
//
// 句柄即解码器对象的指针，由 Kotlin 侧持有；destroy 之后句柄立即失效，
// 调用方必须在同一处保证不会再使用它。
// 多格式扩展方式：新增一个解码器类，加一组入口或按格式分派，Kotlin 侧共用同一份状态码表。
//
// 有损核（MP3 / Opus / AAC）受 ECHOTIDE_LOSSY_CODECS 控制：关闭时这一组入口整块不编，
// 平台 MediaCodec 顶上；Kotlin 侧先问 lossyCodecsBuilt 再决定要不要走自研核。
#include <jni.h>

#include <cmath>
#include <cstdint>
#include <cstdlib>
#include <cstring>
#include <new>

#include "codec_common/CodecStatus.h"
#include "codec_common/MsbBitReader.h"
#include "codec_common/PcmWriter.h"
#include "alac/AlacDecoderCore.h"
#include "ape/ApeDecoderCore.h"
#include "flac/FlacDecoderCore.h"
#include "pcm/PcmDecoderCore.h"
#include "resample/ResamplerCore.h"
#if defined(ECHOTIDE_LOSSY_CODECS)
#include "aac/AacDecoderCore.h"
#include "mp3/Mp3DecoderCore.h"
#include "opus/OpusDecoderCore.h"
#include "opus/OpusPacket.h"
#endif

namespace {

template <typename T>
T* fromHandle(jlong handle) {
    return reinterpret_cast<T*>(handle);
}

#if defined(ECHOTIDE_LOSSY_CODECS)
/**
 * Opus 解码句柄：解码核输出交错浮点，另存增益、预跳过与上一帧结果。
 * 预跳过在这里扣掉，Kotlin 侧拿到的就是可直接播放的 PCM。
 */
struct OpusHandle {
    echotide::OpusDecoderCore core;
    int32_t channels = 2;
    float gain = 1.0f;
    int32_t preSkipRemaining = 0;
    int32_t samples = 0;
    float pcm[2 * echotide::OpusDecoderCore::kMaxFrameSamples];
};
#endif

/**
 * 在 malloc 的存储上就地构造。
 * 不用全局 operator new：那会把 libc++ 的 new/delete、terminate 与异常表整套拖进包里。
 */
template <typename T, typename... Args>
T* AllocDecoder(Args&&... args) {
    void* storage = std::malloc(sizeof(T));
    if (storage == nullptr) return nullptr;
    return new (storage) T(args...);
}

template <typename T>
void FreeDecoder(T* decoder) {
    if (decoder == nullptr) return;
    decoder->~T();
    std::free(decoder);
}

/**
 * 把一个 Java 字节数组的片段拷进本线程的复用缓冲：解码核要连续内存，Java 数组不保证可直取。
 * 缓冲按见过的最大帧长增长后不再回收，同一线程上的各格式共用。
 * 尾部补零是 MsbBitReader 的取位窗口约定：窗口最多越过数据末尾 kPadding 字节。
 */
uint8_t* CopyToScratch(JNIEnv* env, jbyteArray data, jint offset, jint length) {
    static thread_local uint8_t* scratch = nullptr;
    static thread_local int32_t capacity = 0;
    const int32_t needed = length + echotide::MsbBitReader::kPadding;
    if (needed > capacity) {
        std::free(scratch);
        scratch = static_cast<uint8_t*>(std::malloc(static_cast<size_t>(needed)));
        capacity = scratch == nullptr ? 0 : needed;
        if (scratch == nullptr) return nullptr;
    }
    env->GetByteArrayRegion(data, offset, length, reinterpret_cast<jbyte*>(scratch));
    std::memset(scratch + length, 0, static_cast<size_t>(echotide::MsbBitReader::kPadding));
    return scratch;
}

}  // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_createAlac(
        JNIEnv* env, jobject thiz, jint frameLength, jint bitDepth, jint pb, jint mb, jint kb,
        jint channelCount) {
    (void) env;
    (void) thiz;
    echotide::AlacConfig config;
    config.frameLength = frameLength;
    config.bitDepth = bitDepth;
    config.pb = pb;
    config.mb = mb;
    config.kb = kb;
    config.channelCount = channelCount;
    return reinterpret_cast<jlong>(AllocDecoder<echotide::AlacDecoderCore>(config));
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_decodeAlac(
        JNIEnv* env, jobject thiz, jlong handle, jbyteArray data, jint length) {
    (void) thiz;
    auto* decoder = fromHandle<echotide::AlacDecoderCore>(handle);
    if (decoder == nullptr) return echotide::kInvalidHandle;
    if (length <= 0) return echotide::kEmptyFrame;
    // 直接写入解码核的帧缓冲，免去一次中转拷贝
    env->GetByteArrayRegion(data, 0, length,
                            reinterpret_cast<jbyte*>(decoder->writableInput(length)));
    return decoder->decodeInput(length);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_writePcmAlac(
        JNIEnv* env, jobject thiz, jlong handle, jobject out, jint encoding) {
    (void) thiz;
    auto* decoder = fromHandle<echotide::AlacDecoderCore>(handle);
    if (decoder == nullptr) return echotide::kInvalidHandle;
    const int32_t samples = decoder->sampleCount();
    if (samples <= 0) return echotide::kStateMismatch;
    auto* destination = static_cast<uint8_t*>(env->GetDirectBufferAddress(out));
    if (destination == nullptr) return echotide::kOutputTooSmall;

    const auto pcmEncoding = static_cast<echotide::PcmEncoding>(encoding);
    const int32_t channelCount = decoder->channelCount();
    const int32_t byteCount = echotide::PcmFrameByteCount(samples, channelCount, pcmEncoding);
    if (env->GetDirectBufferCapacity(out) < byteCount) return echotide::kOutputTooSmall;
    echotide::WritePcm(decoder->channels(), samples, channelCount, decoder->bitDepth(),
                       pcmEncoding, destination);
    return byteCount;
}

extern "C" JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_destroyAlac(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    FreeDecoder(fromHandle<echotide::AlacDecoderCore>(handle));
}

// —— FLAC ——

extern "C" JNIEXPORT jlong JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_createFlac(
        JNIEnv* env, jobject thiz, jint sampleRate, jint channelCount, jint bitsPerSample,
        jint maxBlockSize) {
    (void) env;
    (void) thiz;
    echotide::FlacConfig config;
    config.sampleRate = sampleRate;
    config.channelCount = channelCount;
    config.bitsPerSample = bitsPerSample;
    config.maxBlockSize = maxBlockSize;
    return reinterpret_cast<jlong>(AllocDecoder<echotide::FlacDecoderCore>(config));
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_decodeFlac(
        JNIEnv* env, jobject thiz, jlong handle, jbyteArray data, jint offset, jint length) {
    (void) thiz;
    auto* decoder = fromHandle<echotide::FlacDecoderCore>(handle);
    if (decoder == nullptr) return echotide::kInvalidHandle;
    if (length <= 0 || offset < 0) return echotide::kEmptyFrame;
    // 帧头要校验 CRC-8，需要连续内存，故先拷到本线程的复用缓冲
    const uint8_t* frame = CopyToScratch(env, data, offset, length);
    if (frame == nullptr) return echotide::kOutputTooSmall;
    return decoder->decode(frame, length);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_decodeFlacResynced(
        JNIEnv* env, jobject thiz, jlong handle, jbyteArray data, jint offset, jint length) {
    (void) thiz;
    auto* decoder = fromHandle<echotide::FlacDecoderCore>(handle);
    if (decoder == nullptr) return echotide::kInvalidHandle;
    if (length <= 0 || offset < 0) return echotide::kEmptyFrame;
    const uint8_t* window = CopyToScratch(env, data, offset, length);
    if (window == nullptr) return echotide::kOutputTooSmall;
    return decoder->decodeResynced(window, length, 0);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_flacSkippedBytes(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    auto* decoder = fromHandle<echotide::FlacDecoderCore>(handle);
    if (decoder == nullptr) return echotide::kInvalidHandle;
    return decoder->skippedBytes();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_flacPrepareSilence(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    auto* decoder = fromHandle<echotide::FlacDecoderCore>(handle);
    if (decoder == nullptr) return echotide::kInvalidHandle;
    return decoder->prepareSilence();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_flacConsumedBytes(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    auto* decoder = fromHandle<echotide::FlacDecoderCore>(handle);
    if (decoder == nullptr) return echotide::kInvalidHandle;
    return decoder->consumedBytes();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_writePcmFlac(
        JNIEnv* env, jobject thiz, jlong handle, jobject out, jint encoding) {
    (void) thiz;
    auto* decoder = fromHandle<echotide::FlacDecoderCore>(handle);
    if (decoder == nullptr) return echotide::kInvalidHandle;
    const int32_t samples = decoder->sampleCount();
    if (samples <= 0) return echotide::kStateMismatch;
    auto* destination = static_cast<uint8_t*>(env->GetDirectBufferAddress(out));
    if (destination == nullptr) return echotide::kOutputTooSmall;
    const auto pcmEncoding = static_cast<echotide::PcmEncoding>(encoding);
    const int32_t channelCount = decoder->channelCount();
    const int32_t byteCount = echotide::PcmFrameByteCount(samples, channelCount, pcmEncoding);
    if (env->GetDirectBufferCapacity(out) < byteCount) return echotide::kOutputTooSmall;
    echotide::WritePcm(decoder->channels(), samples, channelCount, decoder->bitDepth(),
                       pcmEncoding, destination);
    return byteCount;
}

extern "C" JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_destroyFlac(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    FreeDecoder(fromHandle<echotide::FlacDecoderCore>(handle));
}

// —— APE ——

extern "C" JNIEXPORT jlong JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_createApe(
        JNIEnv* env, jobject thiz, jint fileVersion, jint programVersion,
        jint compressionLevel, jint formatFlags, jint sampleRate, jint channelCount,
        jint bitsPerSample, jint maxBlockSize) {
    (void) env;
    (void) thiz;
    echotide::ApeConfig config{};
    config.fileVersion = fileVersion;
    config.programVersion = programVersion;
    config.compressionLevel = compressionLevel;
    config.formatFlags = formatFlags;
    config.sampleRate = sampleRate;
    config.channelCount = channelCount;
    config.bitsPerSample = bitsPerSample;
    config.maxBlockSize = maxBlockSize;
    auto* decoder = AllocDecoder<echotide::ApeDecoderCore>(config);
    if (decoder == nullptr) return 0;
    if (!decoder->isValid()) {
        FreeDecoder(decoder);
        return 0;
    }
    return reinterpret_cast<jlong>(decoder);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_decodeApe(
        JNIEnv* env, jobject thiz, jlong handle, jbyteArray data, jint offset, jint length,
        jint skipBytes, jint frameBlocks) {
    (void) thiz;
    auto* decoder = fromHandle<echotide::ApeDecoderCore>(handle);
    if (decoder == nullptr) return echotide::kInvalidHandle;
    if (length <= 0 || offset < 0) return echotide::kEmptyFrame;
    const uint8_t* frame = CopyToScratch(env, data, offset, length);
    if (frame == nullptr) return echotide::kOutputTooSmall;
    return decoder->decode(frame, length, frameBlocks, skipBytes);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_writePcmApe(
        JNIEnv* env, jobject thiz, jlong handle, jobject out, jint encoding) {
    (void) thiz;
    auto* decoder = fromHandle<echotide::ApeDecoderCore>(handle);
    if (decoder == nullptr) return echotide::kInvalidHandle;
    const int32_t samples = decoder->sampleCount();
    if (samples <= 0) return echotide::kStateMismatch;
    auto* destination = static_cast<uint8_t*>(env->GetDirectBufferAddress(out));
    if (destination == nullptr) return echotide::kOutputTooSmall;
    const auto pcmEncoding = static_cast<echotide::PcmEncoding>(encoding);
    const int32_t channelCount = decoder->channelCount();
    const int32_t byteCount = echotide::PcmFrameByteCount(samples, channelCount, pcmEncoding);
    if (env->GetDirectBufferCapacity(out) < byteCount) return echotide::kOutputTooSmall;
    echotide::WritePcm(decoder->channels(), samples, channelCount, decoder->bitDepth(),
                       pcmEncoding, destination);
    return byteCount;
}

extern "C" JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_destroyApe(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    FreeDecoder(fromHandle<echotide::ApeDecoderCore>(handle));
}

// 有损核是否编进了本库：Kotlin 侧据此决定走自研核还是平台解码器，两边只认这一位
extern "C" JNIEXPORT jboolean JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_lossyCodecsBuiltNative(
        JNIEnv* env, jobject thiz) {
    (void) env;
    (void) thiz;
#if defined(ECHOTIDE_LOSSY_CODECS)
    return JNI_TRUE;
#else
    return JNI_FALSE;
#endif
}

#if defined(ECHOTIDE_LOSSY_CODECS)
// —— MP3 ——

extern "C" JNIEXPORT jlong JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_createMp3(
        JNIEnv* env, jobject thiz, jint sampleRate, jint channelCount) {
    (void) env;
    (void) thiz;
    echotide::Mp3Config config;
    config.sampleRate = sampleRate;
    config.channelCount = channelCount;
    return reinterpret_cast<jlong>(AllocDecoder<echotide::Mp3DecoderCore>(config));
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_decodeMp3(
        JNIEnv* env, jobject thiz, jlong handle, jbyteArray data, jint offset, jint length) {
    (void) thiz;
    auto* decoder = fromHandle<echotide::Mp3DecoderCore>(handle);
    if (decoder == nullptr) return echotide::kInvalidHandle;
    if (length <= 0 || offset < 0) return echotide::kEmptyFrame;
    const uint8_t* frame = CopyToScratch(env, data, offset, length);
    if (frame == nullptr) return echotide::kOutputTooSmall;
    return decoder->decode(frame, length);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_mp3ConsumedBytes(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    auto* decoder = fromHandle<echotide::Mp3DecoderCore>(handle);
    if (decoder == nullptr) return echotide::kInvalidHandle;
    return decoder->consumedBytes();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_writePcmMp3(
        JNIEnv* env, jobject thiz, jlong handle, jobject out, jint encoding) {
    (void) thiz;
    auto* decoder = fromHandle<echotide::Mp3DecoderCore>(handle);
    if (decoder == nullptr) return echotide::kInvalidHandle;
    const int32_t samples = decoder->sampleCount();
    if (samples <= 0) return echotide::kStateMismatch;
    auto* destination = static_cast<uint8_t*>(env->GetDirectBufferAddress(out));
    if (destination == nullptr) return echotide::kOutputTooSmall;

    const auto pcmEncoding = static_cast<echotide::PcmEncoding>(encoding);
    const int32_t channelCount = decoder->channelCount();
    const int32_t byteCount = echotide::PcmFrameByteCount(samples, channelCount, pcmEncoding);
    if (env->GetDirectBufferCapacity(out) < byteCount) return echotide::kOutputTooSmall;
    echotide::WritePcmFloat(decoder->channels(), samples, channelCount, pcmEncoding, destination);
    return byteCount;
}

extern "C" JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_destroyMp3(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    FreeDecoder(fromHandle<echotide::Mp3DecoderCore>(handle));
}

// —— Opus ——

extern "C" JNIEXPORT jlong JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_createOpus(
        JNIEnv* env, jobject thiz, jbyteArray csd, jint fallbackChannels, jint outputChannels) {
    (void) thiz;
    int32_t channels = fallbackChannels;
    int32_t preSkip = 0;
    int32_t outputGainQ8 = 0;
    if (csd != nullptr) {
        const jsize length = env->GetArrayLength(csd);
        if (length > 0) {
            // OpusHead 最长 19 + 2 + 8 字节，留一点余量
            uint8_t headBytes[32];
            if (length > static_cast<jsize>(sizeof(headBytes))) return 0;
            env->GetByteArrayRegion(csd, 0, length, reinterpret_cast<jbyte*>(headBytes));
            echotide::OpusHead head{};
            if (echotide::ParseOpusHead(headBytes, length, &head) != 0) return 0;
            if (head.channelCount < 1 || head.channelCount > 2) return 0;
            if (head.mappingFamily == 1) {
                // 只接单流、声道映射为恒等的 1–2 声道；其余交给系统解码器
                if (head.streamCount != 1 || head.coupledCount != head.channelCount - 1) {
                    return 0;
                }
                for (int32_t i = 0; i < head.channelCount; ++i) {
                    if (head.channelMapping[i] != i) return 0;
                }
            }
            channels = head.channelCount;
            preSkip = head.preSkip;
            outputGainQ8 = head.outputGain;
        }
    }
    if (channels < 1 || channels > 2) return 0;
    // 分析路径可要求直接出单声道：CELT/SILK 在频域或合成后降混，省掉一次 IMDCT
    if (outputChannels < 0 || outputChannels > 2) return 0;
    if (outputChannels > 0) channels = outputChannels;
    auto* handle = AllocDecoder<OpusHandle>();
    if (handle == nullptr) return 0;
    handle->channels = channels;
    handle->core.reset(channels);
    handle->gain = static_cast<float>(std::pow(10.0, outputGainQ8 / (20.0 * 256.0)));
    handle->preSkipRemaining = preSkip;
    return reinterpret_cast<jlong>(handle);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_decodeOpus(
        JNIEnv* env, jobject thiz, jlong handle, jbyteArray data, jint offset, jint length) {
    (void) thiz;
    auto* decoder = fromHandle<OpusHandle>(handle);
    if (decoder == nullptr) return echotide::kInvalidHandle;
    if (length <= 0 || offset < 0) return echotide::kEmptyFrame;
    uint8_t* packet = CopyToScratch(env, data, offset, length);
    if (packet == nullptr) return echotide::kOutputTooSmall;

    int32_t samples = decoder->core.decodePacket(packet, length, decoder->pcm);
    if (samples < 0) return samples;
    const int32_t channelCount = decoder->channels;
    if (decoder->gain != 1.0f) {
        const int32_t total = samples * channelCount;
        for (int32_t i = 0; i < total; ++i) decoder->pcm[i] *= decoder->gain;
    }
    if (decoder->preSkipRemaining > 0) {
        if (decoder->preSkipRemaining >= samples) {
            decoder->preSkipRemaining -= samples;
            samples = 0;
        } else {
            const int32_t skip = decoder->preSkipRemaining;
            std::memmove(decoder->pcm, decoder->pcm + skip * channelCount,
                         sizeof(float) * static_cast<size_t>((samples - skip) * channelCount));
            samples -= skip;
            decoder->preSkipRemaining = 0;
        }
    }
    decoder->samples = samples;
    return samples;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_concealOpus(
        JNIEnv* env, jobject thiz, jlong handle, jint frameSamples) {
    (void) env;
    (void) thiz;
    auto* decoder = fromHandle<OpusHandle>(handle);
    if (decoder == nullptr) return echotide::kInvalidHandle;
    // 丢包补多长由调用方定，与 libopus 的 opus_decode(NULL) 一致
    decoder->core.setConcealSamples(frameSamples);
    int32_t samples = decoder->core.concealPacket(decoder->pcm);
    if (samples < 0) return samples;
    const int32_t channelCount = decoder->channels;
    if (decoder->gain != 1.0f) {
        const int32_t total = samples * channelCount;
        for (int32_t i = 0; i < total; ++i) decoder->pcm[i] *= decoder->gain;
    }
    if (decoder->preSkipRemaining > 0) {
        if (decoder->preSkipRemaining >= samples) {
            decoder->preSkipRemaining -= samples;
            samples = 0;
        } else {
            const int32_t skip = decoder->preSkipRemaining;
            std::memmove(decoder->pcm, decoder->pcm + skip * channelCount,
                         sizeof(float) * static_cast<size_t>((samples - skip) * channelCount));
            samples -= skip;
            decoder->preSkipRemaining = 0;
        }
    }
    decoder->samples = samples;
    return samples;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_writePcmOpus(
        JNIEnv* env, jobject thiz, jlong handle, jobject out, jint encoding) {
    (void) thiz;
    auto* decoder = fromHandle<OpusHandle>(handle);
    if (decoder == nullptr) return echotide::kInvalidHandle;
    auto* destination = static_cast<uint8_t*>(env->GetDirectBufferAddress(out));
    if (destination == nullptr) return echotide::kOutputTooSmall;
    const auto pcmEncoding = static_cast<echotide::PcmEncoding>(encoding);
    const int32_t byteCount = echotide::PcmFrameByteCount(decoder->samples, decoder->channels,
                                                          pcmEncoding);
    if (byteCount > 0 && env->GetDirectBufferCapacity(out) < byteCount) {
        return echotide::kOutputTooSmall;
    }
    echotide::WritePcmFloatInterleaved(decoder->pcm, decoder->samples, decoder->channels,
                                       pcmEncoding, destination);
    return byteCount;
}

extern "C" JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_destroyOpus(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    FreeDecoder(fromHandle<OpusHandle>(handle));
}

// —— AAC ——
//
// 码流参数来自容器的 AudioSpecificConfig。media3 对裸 .aac 也会合成这份 ASC，
// 并把帧头剥掉，所以这里只有一条路：裸访问单元 + ASC。

extern "C" JNIEXPORT jlong JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_createAac(
        JNIEnv* env, jobject thiz, jbyteArray csd, jint outputChannels, jboolean adts) {
    (void) thiz;
    echotide::AacConfig aacConfig;
    aacConfig.outputChannels = outputChannels;
    aacConfig.adts = adts == JNI_TRUE;
    uint8_t* config = nullptr;
    if (csd != nullptr) {
        const jsize length = env->GetArrayLength(csd);
        // ADTS 不带 csd 也能开；RAW 没有 csd 就没法确定码流参数
        if (length > 0) {
            config = CopyToScratch(env, csd, 0, length);
            if (config == nullptr) return 0;
            aacConfig.csd = config;
            aacConfig.csdSize = length;
        }
    }
    if (!aacConfig.adts && config == nullptr) return 0;
    auto* core = AllocDecoder<echotide::AacDecoderCore>(aacConfig);
    if (core == nullptr || !core->isOpen()) {
        FreeDecoder(core);
        return 0;
    }
    return reinterpret_cast<jlong>(core);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_decodeAac(
        JNIEnv* env, jobject thiz, jlong handle, jbyteArray data, jint offset, jint length) {
    (void) thiz;
    auto* core = fromHandle<echotide::AacDecoderCore>(handle);
    if (core == nullptr) return echotide::kInvalidHandle;
    if (length <= 0 || offset < 0) return echotide::kEmptyFrame;
    const uint8_t* frame = CopyToScratch(env, data, offset, length);
    if (frame == nullptr) return echotide::kOutputTooSmall;
    return core->decode(frame, length);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_aacSampleRate(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    auto* core = fromHandle<echotide::AacDecoderCore>(handle);
    if (core == nullptr) return echotide::kInvalidHandle;
    return core->sampleRate();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_aacChannelCount(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    auto* core = fromHandle<echotide::AacDecoderCore>(handle);
    if (core == nullptr) return echotide::kInvalidHandle;
    return core->channelCount();
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_writePcmAac(
        JNIEnv* env, jobject thiz, jlong handle, jobject out, jint encoding) {
    (void) thiz;
    auto* core = fromHandle<echotide::AacDecoderCore>(handle);
    if (core == nullptr) return echotide::kInvalidHandle;
    const int32_t samples = core->sampleCount();
    if (samples <= 0) return echotide::kStateMismatch;
    auto* destination = static_cast<uint8_t*>(env->GetDirectBufferAddress(out));
    if (destination == nullptr) return echotide::kOutputTooSmall;

    const auto pcmEncoding = static_cast<echotide::PcmEncoding>(encoding);
    const int32_t channelCount = core->channelCount();
    const int32_t byteCount = echotide::PcmFrameByteCount(samples, channelCount, pcmEncoding);
    if (env->GetDirectBufferCapacity(out) < byteCount) return echotide::kOutputTooSmall;
    // 核输出浮点，满刻度 ±1，过冲原样保留；窄位深的量化由 PcmWriter 统一处理
    echotide::WritePcmFloat(core->channels(), samples, channelCount, pcmEncoding, destination);
    return byteCount;
}

extern "C" JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_resetAac(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    auto* core = fromHandle<echotide::AacDecoderCore>(handle);
    if (core != nullptr) core->reset();
}

extern "C" JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_destroyAac(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    FreeDecoder(fromHandle<echotide::AacDecoderCore>(handle));
}

#endif  // ECHOTIDE_LOSSY_CODECS

// —— 线性 PCM 与 AIFF-C ——
//
// 线性 PCM 由核直接把 Java 数组按整帧拷进内部输入缓冲，写出时按目标编码一次遍历完成；
// G.711/IMA4 走 CopyToScratch（位流含定长块，但保留该约定便于统一）。

extern "C" JNIEXPORT jlong JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_createPcmCore(
        JNIEnv* env, jobject thiz, jint sourceFormat, jint channelCount) {
    (void) env;
    (void) thiz;
    return reinterpret_cast<jlong>(echotide::PcmDecoderCore::create(sourceFormat, channelCount));
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_decodePcmCore(
        JNIEnv* env, jobject thiz, jlong handle, jbyteArray data, jint length) {
    (void) thiz;
    auto* decoder = fromHandle<echotide::PcmDecoderCore>(handle);
    if (decoder == nullptr) return echotide::kInvalidHandle;
    if (length <= 0) return decoder->clear();
    if (data == nullptr || env->GetArrayLength(data) < length) return echotide::kHeaderOutOfRange;
    if (decoder->isLinear()) {
        const int32_t usable = decoder->usableInputBytes(length);
        if (usable <= 0) return decoder->clear();
        uint8_t* input = decoder->writableInput(usable);
        if (input == nullptr) return echotide::kOutputTooSmall;
        env->GetByteArrayRegion(data, 0, usable, reinterpret_cast<jbyte*>(input));
        return decoder->decodeInput(usable);
    }
    const uint8_t* packed = CopyToScratch(env, data, 0, length);
    if (packed == nullptr) return echotide::kOutputTooSmall;
    return decoder->decodeCompressed(packed, length);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_writePcmCore(
        JNIEnv* env, jobject thiz, jlong handle, jobject out, jint encoding) {
    (void) thiz;
    auto* decoder = fromHandle<echotide::PcmDecoderCore>(handle);
    if (decoder == nullptr) return echotide::kInvalidHandle;
    const int32_t samples = decoder->sampleCount();
    if (samples <= 0) return 0;
    auto* destination = static_cast<uint8_t*>(env->GetDirectBufferAddress(out));
    if (destination == nullptr) return echotide::kOutputTooSmall;
    const auto pcmEncoding = static_cast<echotide::PcmEncoding>(encoding);
    const int32_t byteCount = echotide::PcmFrameByteCount(samples, decoder->channelCount(),
                                                          pcmEncoding);
    if (env->GetDirectBufferCapacity(out) < byteCount) return echotide::kOutputTooSmall;
    decoder->writePcm(pcmEncoding, destination);
    return byteCount;
}

extern "C" JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_destroyPcmCore(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    FreeDecoder(fromHandle<echotide::PcmDecoderCore>(handle));
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_yichao_evilgodxu_data_music_playback_resample_NativeResampler_create(
        JNIEnv* env, jobject thiz, jdoubleArray coefficients, jint phases, jint taps,
        jint sourceStep, jint channels) {
    (void) thiz;
    if (coefficients == nullptr || phases <= 0 || taps <= 0 || sourceStep <= 0 || channels <= 0) {
        return 0;
    }
    const jsize length = env->GetArrayLength(coefficients);
    if (length != phases * taps) return 0;
    auto* table = static_cast<double*>(std::malloc(sizeof(double) * static_cast<size_t>(length)));
    if (table == nullptr) return 0;
    env->GetDoubleArrayRegion(coefficients, 0, length, table);
    auto* core = AllocDecoder<echotide::ResamplerCore>(table, phases, taps, sourceStep, channels);
    std::free(table);
    return reinterpret_cast<jlong>(core);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_resample_NativeResampler_process(
        JNIEnv* env, jobject thiz, jlong handle, jobject input, jint inputOffset, jint frames,
        jint encoding, jobject output, jint maxFrames) {
    (void) thiz;
    auto* core = fromHandle<echotide::ResamplerCore>(handle);
    if (core == nullptr) return echotide::ResamplerCore::kStatusInvalidHandle;
    const auto* inputAddress = static_cast<const uint8_t*>(env->GetDirectBufferAddress(input));
    auto* outputAddress = static_cast<double*>(env->GetDirectBufferAddress(output));
    if (inputAddress == nullptr || outputAddress == nullptr) {
        return echotide::ResamplerCore::kStatusInvalidBuffer;
    }
    const jlong outputCapacity = env->GetDirectBufferCapacity(output);
    if (outputCapacity < static_cast<jlong>(maxFrames) * core->channelCount() * 8) {
        return echotide::ResamplerCore::kStatusInvalidBuffer;
    }
    return core->process(inputAddress, inputOffset, frames, encoding, outputAddress, maxFrames);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_resample_NativeResampler_drain(
        JNIEnv* env, jobject thiz, jlong handle, jobject output, jint maxFrames) {
    (void) thiz;
    auto* core = fromHandle<echotide::ResamplerCore>(handle);
    if (core == nullptr) return echotide::ResamplerCore::kStatusInvalidHandle;
    auto* outputAddress = static_cast<double*>(env->GetDirectBufferAddress(output));
    if (outputAddress == nullptr) return echotide::ResamplerCore::kStatusInvalidBuffer;
    const jlong outputCapacity = env->GetDirectBufferCapacity(output);
    if (outputCapacity < static_cast<jlong>(maxFrames) * core->channelCount() * 8) {
        return echotide::ResamplerCore::kStatusInvalidBuffer;
    }
    return core->drain(outputAddress, maxFrames);
}

extern "C" JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_data_music_playback_resample_NativeResampler_reset(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    auto* core = fromHandle<echotide::ResamplerCore>(handle);
    if (core != nullptr) core->reset();
}

extern "C" JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_data_music_playback_resample_NativeResampler_destroy(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    FreeDecoder(fromHandle<echotide::ResamplerCore>(handle));
}
