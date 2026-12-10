package com.yichao.evilgodxu.data.music.playback.opus

import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import java.nio.ByteBuffer

/**
 * media3 适配层：一个 Opus 包解一次，包内多帧由解码核自己拆。
 *
 * 预跳过可能让首包少出甚至不出样本；不出样本时仍交一个空输出缓冲，时间戳照旧。
 */
@UnstableApi
internal class OpusDecoder(
    val channelCount: Int,
    val outputEncoding: PcmEncoding,
    numInputBuffers: Int,
    numOutputBuffers: Int,
    maxInputBufferSize: Int,
    csd: ByteArray,
) : SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, OpusDecoderException>(
    arrayOfNulls(numInputBuffers),
    arrayOfNulls(numOutputBuffers),
) {

    private val packetDecoder = OpusNativeDecoder(channelCount, csd = csd)

    private var inputScratch = ByteArray(0)
    private var pcmScratch: ByteBuffer = ByteBuffer.allocateDirect(0)

    init {
        setInitialInputBufferSize(maxInputBufferSize)
    }

    override fun getName(): String = NAME

    override fun createInputBuffer(): DecoderInputBuffer =
        DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)

    override fun createOutputBuffer(): SimpleDecoderOutputBuffer =
        SimpleDecoderOutputBuffer(this::releaseOutputBuffer)

    override fun createUnexpectedDecodeException(error: Throwable): OpusDecoderException =
        OpusDecoderException("Opus 解码出现意外错误", error)

    override fun decode(
        inputBuffer: DecoderInputBuffer,
        outputBuffer: SimpleDecoderOutputBuffer,
        reset: Boolean,
    ): OpusDecoderException? {
        val data = inputBuffer.data ?: return OpusDecoderException("输入缓冲为空")
        val size = data.remaining()
        if (size <= 0) return OpusDecoderException("输入缓冲为长度 0 的包")

        val bytes = scratchFor(size)
        data.duplicate().get(bytes, 0, size)

        try {
            packetDecoder.decode(bytes, size)
        } catch (e: RuntimeException) {
            return OpusDecoderException("Opus 包解码失败", e)
        }

        val byteCount = packetDecoder.frameByteCount(outputEncoding)
        val target = outputBuffer.init(inputBuffer.timeUs, byteCount)
        if (byteCount > 0) {
            val destination = if (target.isDirect) target else scratchForPcm(byteCount)
            try {
                packetDecoder.writePcm(destination, outputEncoding)
            } catch (e: RuntimeException) {
                return OpusDecoderException("Opus 包写 PCM 失败", e)
            }
            if (destination !== target) {
                destination.position(0)
                destination.limit(byteCount)
                target.put(destination)
            }
        }
        target.position(0)
        target.limit(byteCount)
        return null
    }

    private fun scratchFor(size: Int): ByteArray {
        if (inputScratch.size < size) inputScratch = ByteArray(size)
        return inputScratch
    }

    private fun scratchForPcm(byteCount: Int): ByteBuffer {
        if (pcmScratch.capacity() < byteCount) pcmScratch = ByteBuffer.allocateDirect(byteCount)
        pcmScratch.clear()
        return pcmScratch
    }

    override fun release() {
        packetDecoder.close()
        super.release()
        inputScratch = ByteArray(0)
        pcmScratch = ByteBuffer.allocateDirect(0)
    }

    private companion object {
        const val NAME = "echotide.opus.decoder"
    }
}

/** Opus 解码失败：media3 会转成播放错误；此时由系统解码器兜底 */
@UnstableApi
internal class OpusDecoderException(message: String, cause: Throwable? = null) :
    DecoderException(message, cause)
