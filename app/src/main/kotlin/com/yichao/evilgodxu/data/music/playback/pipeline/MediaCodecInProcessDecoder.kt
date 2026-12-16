package com.yichao.evilgodxu.data.music.playback.pipeline

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaFormat
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.codec.pcmEncoding
import com.yichao.evilgodxu.data.music.playback.packIntPcm
import com.yichao.evilgodxu.utils.ignoreFailure
import java.nio.ByteBuffer

/**
 * 系统解码器回退：把 MediaCodec 同步模式包装成 [InProcessDecoder]。
 *
 * 仅在格式没有自研解码核时使用（Vorbis、AMR、MPEG Layer I/II）。
 * 输入给一整帧、输出请求 16 位整型 PCM；一次 [decode] 尽量把当前可取的输出全部收进内部缓冲，
 * 按请求的写出编码原样交出或经 [packIntPcm] 转码。解码器不支持该 MIME 时构造失败，由工厂返回 null。
 *
 * 单线程调用；[close] 之后不可再用。
 */
@OptIn(UnstableApi::class)
internal class MediaCodecInProcessDecoder(
    spec: SystemDecoderSpec,
) : InProcessDecoder {

    private val codec: MediaCodec = MediaCodec.createDecoderByType(spec.mime)
    override val decoderName: String = runCatching { codec.name }.getOrNull() ?: spec.mime
    private val bufferInfo = MediaCodec.BufferInfo()
    private val outputBytes = GrowableBytes()

    override var channelCount: Int = spec.channelCount
        private set

    override var sampleRate: Int = spec.sampleRate
        private set

    private var decodedSampleRate: Int = spec.sampleRate
    override val outputSampleRate: Int get() = decodedSampleRate

    override val sampleCount: Int
        get() = if (channelCount > 0) outputBytes.size / (channelCount * PCM16_BYTES_PER_SAMPLE) else 0

    private var presentationTimeUs = 0L
    private var closed = false

    init {
        try {
            val format = MediaFormat.createAudioFormat(spec.mime, spec.sampleRate, spec.channelCount)
            spec.codecSpecificData.forEachIndexed { index, data ->
                format.setByteBuffer("csd-$index", ByteBuffer.wrap(data))
            }
            format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            codec.configure(format, null, null, 0)
            codec.start()
        } catch (failure: Throwable) {
            ignoreFailure { codec.release() }
            throw failure
        }
    }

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
    }

    override fun frameByteCount(encoding: PcmEncoding): Int =
        sampleCount * channelCount * encoding.bytesPerSample

    override fun writePcm(out: ByteBuffer, encoding: PcmEncoding): Int {
        if (outputBytes.size <= 0) return 0
        if (encoding == PcmEncoding.INT16) {
            out.put(outputBytes.array, 0, outputBytes.size)
            return outputBytes.size
        }
        val before = out.position()
        packIntPcm(
            ByteBuffer.wrap(outputBytes.array, 0, outputBytes.size),
            out,
            C.ENCODING_PCM_16BIT,
            encoding.pcmEncoding(),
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
        const val PCM16_BYTES_PER_SAMPLE = 2
        const val INPUT_POLL_TIMEOUT_US = 5_000L
        const val INPUT_POLL_ATTEMPTS = 4
        const val OUTPUT_POLL_TIMEOUT_US = 10_000L
        const val EMPTY_POLL_LIMIT = 2

        /** 系统解码器同步模式下不使用时间戳做定位，只保持单调递增 */
        const val FRAME_PRESENTATION_TIME_US = 20_000L
    }
}