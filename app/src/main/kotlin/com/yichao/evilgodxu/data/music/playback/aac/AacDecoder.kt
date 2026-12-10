package com.yichao.evilgodxu.data.music.playback.aac

import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import java.nio.ByteBuffer

/** media3 适配层：AAC-LC 帧解码 + PCM 写出。 */
@UnstableApi
internal class AacDecoder(
    val channelCount: Int,
    val sampleRate: Int,
    val outputEncoding: PcmEncoding,
    numInputBuffers: Int,
    numOutputBuffers: Int,
    maxInputBufferSize: Int,
) : SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, AacDecoderException>(
    arrayOfNulls(numInputBuffers),
    arrayOfNulls(numOutputBuffers),
) {

    private val frameDecoder = AacNativeDecoder(
        AacSpecificConfig(sampleRate = sampleRate, channelCount = channelCount),
    )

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

    override fun createUnexpectedDecodeException(error: Throwable): AacDecoderException =
        AacDecoderException("AAC 解码出现意外错误", error)

    override fun decode(
        inputBuffer: DecoderInputBuffer,
        outputBuffer: SimpleDecoderOutputBuffer,
        reset: Boolean,
    ): AacDecoderException? {
        val data = inputBuffer.data ?: return AacDecoderException("输入缓冲为空")
        val size = data.remaining()
        if (size <= 0) return AacDecoderException("输入缓冲为长度 0 的帧")

        val bytes = scratchFor(size)
        data.duplicate().get(bytes, 0, size)

        try {
            frameDecoder.decode(bytes, size)
        } catch (e: RuntimeException) {
            return AacDecoderException("AAC 帧解码失败", e)
        }

        val byteCount = frameDecoder.frameByteCount(outputEncoding)
        val target = outputBuffer.init(inputBuffer.timeUs, byteCount)
        val destination = if (target.isDirect) target else scratchForPcm(byteCount)
        try {
            frameDecoder.writePcm(destination, outputEncoding)
        } catch (e: RuntimeException) {
            return AacDecoderException("AAC 帧写 PCM 失败", e)
        }
        if (destination !== target) {
            destination.position(0)
            destination.limit(byteCount)
            target.put(destination)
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
        frameDecoder.close()
        super.release()
        inputScratch = ByteArray(0)
        pcmScratch = ByteBuffer.allocateDirect(0)
    }

    private companion object {
        const val NAME = "echotide.aac.decoder"
    }
}

@UnstableApi
internal class AacDecoderException(message: String, cause: Throwable? = null) :
    DecoderException(message, cause)
