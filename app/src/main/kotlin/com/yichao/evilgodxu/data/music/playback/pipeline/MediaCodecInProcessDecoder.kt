package com.yichao.evilgodxu.data.music.playback.pipeline

import com.yichao.evilgodxu.data.music.playback.pcm.PcmConversion
import com.yichao.evilgodxu.data.music.playback.pcm.PcmSampleEncoding
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaFormat
import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.codec.pcmEncoding
import com.yichao.evilgodxu.data.music.playback.pcm.packIntPcm
import com.yichao.evilgodxu.utils.ignoreFailure
import java.nio.ByteBuffer

/**
 * 系统解码器回退：把 MediaCodec 同步模式包装成 [InProcessDecoder]。
 *
 * 仅在格式没有自研解码核时使用（Vorbis、AMR、MPEG Layer I/II，以及未编入有损核时的 MP3/AAC/Opus）。
 * 输入给一整帧、输出向解码器要浮点 PCM：解出来的样本按解码器实际回报的编码收进内部缓冲，
 * 一次 [decode] 尽量把当前可取的输出全部收进，再按调用方请求的编码原样交出或经 [packIntPcm] 转码。
 * 解码器不支持该 MIME 或配置失败时构造失败，由工厂返回 null。
 *
 * 单线程调用；[close] 之后不可再用。
 */
internal class MediaCodecInProcessDecoder(
    spec: SystemDecoderSpec,
) : InProcessDecoder {

    private val codec: MediaCodec = openCodec(spec)
    override val decoderName: String = runCatching { codec.name }.getOrNull() ?: spec.mime
    private val bufferInfo = MediaCodec.BufferInfo()
    private val outputBytes = GrowableBytes()

    /** 解码器实际交出的样本编码：请求浮点不等于一定拿到，以输出格式回报的为准 */
    private var sourceEncoding: Int = PcmSampleEncoding.PCM_16BIT

    override var channelCount: Int = spec.channelCount
        private set

    override var sampleRate: Int = spec.sampleRate
        private set

    private var decodedSampleRate: Int = spec.sampleRate
    override val outputSampleRate: Int get() = decodedSampleRate

    override val sampleCount: Int
        get() = if (channelCount > 0) {
            outputBytes.size / PcmConversion.frameSize(sourceEncoding, channelCount)
        } else {
            0
        }

    private var presentationTimeUs = 0L
    private var closed = false

    override fun decode(data: ByteArray, length: Int) {
        check(!closed) { "系统解码器已关闭" }
        outputBytes.clear()
        if (length <= 0) return
        try {
            val inputIndex = dequeueInput()
            val input = codec.getInputBuffer(inputIndex)
                ?: throw IllegalArgumentException("系统解码器没有输入缓冲")
            input.clear()
            if (input.remaining() < length) {
                throw IllegalArgumentException("音频帧超过系统解码器输入缓冲：$length")
            }
            input.put(data, 0, length)
            codec.queueInputBuffer(inputIndex, 0, length, presentationTimeUs, 0)
            presentationTimeUs += FRAME_PRESENTATION_TIME_US
            drainOutput()
        } catch (failure: MediaCodec.CodecException) {
            throw IllegalArgumentException("系统解码失败", failure)
        } catch (failure: IllegalStateException) {
            throw IllegalArgumentException("系统解码状态异常", failure)
        }
    }

    private fun dequeueInput(): Int {
        repeat(INPUT_POLL_ATTEMPTS) {
            val index = codec.dequeueInputBuffer(INPUT_POLL_TIMEOUT_US)
            if (index >= 0) return index
        }
        throw IllegalArgumentException("系统解码器输入缓冲耗尽")
    }

    private fun drainOutput() {
        var produced = false
        var emptyPolls = 0
        while (true) {
            val index = codec.dequeueOutputBuffer(bufferInfo, OUTPUT_POLL_TIMEOUT_US)
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> applyOutputFormat()

                // 旧版输出缓冲切换通知已弃用，API 21+ 的 getOutputBuffer 随时可用
                index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (produced) break
                    emptyPolls++
                    if (emptyPolls >= EMPTY_POLL_LIMIT) break
                }

                index >= 0 -> {
                    val size = bufferInfo.size
                    if (size > 0) {
                        val out = codec.getOutputBuffer(index)
                        if (out != null) {
                            val slice = out.duplicate()
                            slice.position(bufferInfo.offset)
                            slice.limit(bufferInfo.offset + size)
                            outputBytes.append(slice, size)
                            produced = true
                        }
                    }
                    val endOfStream = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                    codec.releaseOutputBuffer(index, false)
                    if (endOfStream) break
                }

                else -> {
                    if (produced) break
                    emptyPolls++
                    if (emptyPolls >= EMPTY_POLL_LIMIT) break
                }
            }
        }
    }

    private fun applyOutputFormat() {
        val format = codec.outputFormat
        if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
            val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            if (channels > 0) channelCount = channels
        }
        if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
            val rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            if (rate > 0) {
                decodedSampleRate = rate
                sampleRate = rate
            }
        }
        // 请求的浮点未必被采纳：回报缺席时按 16 位算，回报了认不出的编码也退回 16 位
        if (format.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            val reported = format.getInteger(MediaFormat.KEY_PCM_ENCODING)
            sourceEncoding = if (runCatching { PcmConversion.byteDepth(reported) }.isSuccess) {
                reported
            } else {
                PcmSampleEncoding.PCM_16BIT
            }
        }
    }

    override fun frameByteCount(encoding: PcmEncoding): Int =
        sampleCount * channelCount * encoding.bytesPerSample

    override fun writePcm(out: ByteBuffer, encoding: PcmEncoding): Int {
        if (outputBytes.size <= 0) return 0
        val target = encoding.pcmEncoding()
        if (target == sourceEncoding) {
            out.put(outputBytes.array, 0, outputBytes.size)
            return outputBytes.size
        }
        val before = out.position()
        packIntPcm(
            ByteBuffer.wrap(outputBytes.array, 0, outputBytes.size),
            out,
            sourceEncoding,
            target,
        )
        return out.position() - before
    }

    override fun close() {
        if (closed) return
        closed = true
        ignoreFailure { codec.stop() }
        ignoreFailure { codec.release() }
    }

    /** 可增长字节缓冲：跨次解码复用，避免每帧分配 */
    private class GrowableBytes {
        var array = ByteArray(INITIAL_CAPACITY)
            private set
        var size = 0
            private set

        fun clear() {
            size = 0
        }

        fun append(source: ByteBuffer, length: Int) {
            ensureCapacity(size + length)
            source.get(array, size, length)
            size += length
        }

        private fun ensureCapacity(required: Int) {
            if (required <= array.size) return
            var capacity = array.size
            while (capacity < required) capacity = capacity shl 1
            array = array.copyOf(capacity)
        }

        private companion object {
            const val INITIAL_CAPACITY = 8 * 1024
        }
    }

    private companion object {
        const val INPUT_POLL_TIMEOUT_US = 5_000L
        const val INPUT_POLL_ATTEMPTS = 4
        const val OUTPUT_POLL_TIMEOUT_US = 10_000L
        const val EMPTY_POLL_LIMIT = 2

        /** 系统解码器同步模式下不使用时间戳做定位，只保持单调递增 */
        const val FRAME_PRESENTATION_TIME_US = 20_000L

        /**
         * 建解码器并要浮点输出：有损核内部就是浮点，拿到 float 就少一次 16 位量化。
         * 这个键只是请求，个别核不认会直接 configure 失败，那就换一个新的实例退回 16 位再配一次。
         */
        fun openCodec(spec: SystemDecoderSpec): MediaCodec {
            var lastFailure: Throwable? = null
            for (pcmEncoding in intArrayOf(AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_16BIT)) {
                val codec = MediaCodec.createDecoderByType(spec.mime)
                try {
                    val format = MediaFormat.createAudioFormat(spec.mime, spec.sampleRate, spec.channelCount)
                    spec.codecSpecificData.forEachIndexed { index, data ->
                        format.setByteBuffer("csd-$index", ByteBuffer.wrap(data))
                    }
                    format.setInteger(MediaFormat.KEY_PCM_ENCODING, pcmEncoding)
                    codec.configure(format, null, null, 0)
                    codec.start()
                    return codec
                } catch (failure: Throwable) {
                    lastFailure = failure
                    ignoreFailure { codec.release() }
                }
            }
            throw lastFailure ?: IllegalStateException("系统解码器建立失败：${spec.mime}")
        }
    }
}
