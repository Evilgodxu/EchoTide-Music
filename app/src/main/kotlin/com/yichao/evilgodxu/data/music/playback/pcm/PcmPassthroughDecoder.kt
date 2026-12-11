package com.yichao.evilgodxu.data.music.playback.pcm

import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import java.nio.ByteBuffer

/**
 * media3 适配层：线性 PCM 直通。
 *
 * 未压缩音源不需要解码，只把样本原样交给接收器。
 */
@UnstableApi
internal class PcmPassthroughDecoder(
    val pcmEncoding: Int,
    val channelCount: Int,
    val sampleRate: Int,
    numInputBuffers: Int,
    numOutputBuffers: Int,
    maxInputBufferSize: Int,
) : SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, PcmPassthroughDecoderException>(
    arrayOfNulls(numInputBuffers),
    arrayOfNulls(numOutputBuffers),
) {

    init {
        setInitialInputBufferSize(maxInputBufferSize)
    }

    override fun getName(): String = NAME

    override fun createInputBuffer(): DecoderInputBuffer =
        DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)

    override fun createOutputBuffer(): SimpleDecoderOutputBuffer =
        SimpleDecoderOutputBuffer(this::releaseOutputBuffer)

    override fun createUnexpectedDecodeException(error: Throwable): PcmPassthroughDecoderException =
        PcmPassthroughDecoderException("线性 PCM 直通出现意外错误", error)

    override fun decode(
        inputBuffer: DecoderInputBuffer,
        outputBuffer: SimpleDecoderOutputBuffer,
        reset: Boolean,
    ): PcmPassthroughDecoderException? {
        val source = inputBuffer.data ?: return PcmPassthroughDecoderException("输入缓冲为空")
        val size = source.remaining()
        if (size <= 0) {
            // 空样本不该让整曲失败：交出一块空输出即可
            outputBuffer.init(inputBuffer.timeUs, 0)
            return null
        }

        val target: ByteBuffer = outputBuffer.init(inputBuffer.timeUs, size)
        target.put(source.duplicate())
        target.position(0)
        return null
    }

    private companion object {
        const val NAME = "echotide.pcm.decoder"
    }
}

/** 直通失败：media3 会转成播放错误 */
@UnstableApi
internal class PcmPassthroughDecoderException(message: String, cause: Throwable? = null) :
    DecoderException(message, cause)
