// 解码库的 JNI 桥：只做参数搬运与句柄转换，解码与 PCM 写出都在 native。
//
// 句柄即解码器对象的指针，由 Kotlin 侧持有；destroy 之后句柄立即失效，
// 调用方必须在同一处保证不会再使用它。
// 多格式扩展方式：新增一个解码器类，加一组入口或按格式分派，Kotlin 侧共用同一份状态码表。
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
#include "flac/FlacDecoderCore.h"
#include "mp3/Mp3DecoderCore.h"
#include "aac/AacDecoderCore.h"
#include "opus/OpusDecoderCore.h"
#include "opus/OpusPacket.h"

namespace {

template <typename T>
T* fromHandle(jlong handle) {
    return reinterpret_cast<T*>(handle);
}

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

extern "C" JNIEXPORT jlong JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_createAac(
        JNIEnv* env, jobject thiz, jint sampleRate, jint channelCount) {
    (void) env;
    (void) thiz;
    echotide::AacConfig config;
    config.sampleRate = sampleRate;
    config.channelCount = channelCount;
    return reinterpret_cast<jlong>(AllocDecoder<echotide::AacDecoderCore>(config));
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_decodeAac(
        JNIEnv* env, jobject thiz, jlong handle, jbyteArray data, jint offset, jint length) {
    (void) thiz;
    auto* decoder = fromHandle<echotide::AacDecoderCore>(handle);
    if (decoder == nullptr) return echotide::kInvalidHandle;
    if (length <= 0 || offset < 0) return echotide::kEmptyFrame;
    const uint8_t* frame = CopyToScratch(env, data, offset, length);
    if (frame == nullptr) return echotide::kOutputTooSmall;
    return decoder->decode(frame, length);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_writePcmAac(
        JNIEnv* env, jobject thiz, jlong handle, jobject out, jint encoding) {
    (void) thiz;
    auto* decoder = fromHandle<echotide::AacDecoderCore>(handle);
    if (decoder == nullptr) return echotide::kInvalidHandle;
    const int32_t samples = decoder->sampleCount();
    if (samples <= 0) return echotide::kStateMismatch;
    auto* destination = static_cast<uint8_t*>(env->GetDirectBufferAddress(out));
    if (destination == nullptr) return echotide::kOutputTooSmall;
    const auto pcmEncoding = static_cast<echotide::PcmEncoding>(encoding);
    const int32_t channelCount = decoder->channelCount();
    const int32_t byteCount =
            echotide::PcmFrameByteCount(samples, channelCount, pcmEncoding);
    if (env->GetDirectBufferCapacity(out) < byteCount) return echotide::kOutputTooSmall;
    echotide::WritePcmFloat(decoder->channels(), samples, channelCount, pcmEncoding, destination);
    return byteCount;
}

extern "C" JNIEXPORT void JNICALL
Java_com_yichao_evilgodxu_data_music_playback_codec_NativeCodec_destroyAac(
        JNIEnv* env, jobject thiz, jlong handle) {
    (void) env;
    (void) thiz;
    FreeDecoder(fromHandle<echotide::AacDecoderCore>(handle));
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
        JNIEnv* env, jobject thiz, jbyteArray csd, jint fallbackChannels) {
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
