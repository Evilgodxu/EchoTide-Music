package com.yichao.evilgodxu.data.music.playback.mp3

import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import java.nio.ByteBuffer

/**
 * media3 适配层：MP3 帧解码 + PCM 写出。
 *
 * 容器层（Mp3Extractor）每帧交一个输入缓冲，本层解出即写；帧间状态（位储池、重叠窗）
 * 留在解码核里，跨输入缓冲延续。
 */
@UnstableApi
internal class Mp3Decoder(
    val channelCount: Int,
    val sampleRate: Int,
    val outputEncoding: PcmEncoding,
    numInputBuffers: Int,
    numOutputBuffers: Int,
    maxInputBufferSize: Int,
) : SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, Mp3DecoderException>(
    arrayOfNulls(numInputBuffers),
    arrayOfNulls(numOutputBuffers),
) {

    private val frameDecoder = Mp3NativeDecoder(sampleRate, channelCount)

    /** 输入缓冲不保证可访问底层数组，先拷入复用缓冲 */
    private var inputScratch = ByteArray(0)

    /** 输出缓冲若是堆缓冲，先写这块再整体拷过去；native 只认直接地址 */
    private var pcmScratch: ByteBuffer = ByteBuffer.allocateDirect(0)

    init {
        setInitialInputBufferSize(maxInputBufferSize)
    }

    override fun getName(): String = NAME

    override fun createInputBuffer(): DecoderInputBuffer =
        DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)

    override fun createOutputBuffer(): SimpleDecoderOutputBuffer =
        SimpleDecoderOutputBuffer(this::releaseOutputBuffer)

    override fun createUnexpectedDecodeException(error: Throwable): Mp3DecoderException =
        Mp3DecoderException("MP3 解码出现意外错误", error)

    override fun decode(
        inputBuffer: DecoderInputBuffer,
        outputBuffer: SimpleDecoderOutputBuffer,
        reset: Boolean,
    ): Mp3DecoderException? {
        val data = inputBuffer.data ?: return Mp3DecoderException("输入缓冲为空")
        val size = data.remaining()
        if (size <= 0) return Mp3DecoderException("输入缓冲为长度 0 的帧")

        val bytes = scratchFor(size)
        data.duplicate().get(bytes, 0, size)

        try {
            frameDecoder.decode(bytes, size)
        } catch (e: RuntimeException) {
            return Mp3DecoderException("MP3 帧解码失败", e)
        }

        val byteCount = frameDecoder.frameByteCount(outputEncoding)
        val target = outputBuffer.init(inputBuffer.timeUs, byteCount)
        val destination = if (target.isDirect) target else scratchForPcm(byteCount)
        try {
            frameDecoder.writePcm(destination, outputEncoding)
        } catch (e: RuntimeException) {
            return Mp3DecoderException("MP3 帧写 PCM 失败", e)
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
        const val NAME = "echotide.mp3.decoder"
    }
}

/** MP3 解码失败：媒体3 会转成播放错误；此时由系统解码器兜底 */
@UnstableApi
internal class Mp3DecoderException(message: String, cause: Throwable? = null) :
    DecoderException(message, cause)
