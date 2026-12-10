package com.yichao.evilgodxu.data.music.playback.flac

import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.log.CrashLogManager
import java.nio.ByteBuffer

/**
 * media3 适配层：FLAC 帧解码 + PCM 写出。
 * 平台解码器要跨进程，这里走进程内；输出编码定妥后不改。
 */
@UnstableApi
internal class FlacDecoder(
    config: FlacSpecificConfig,
    val outputEncoding: PcmEncoding,
    numInputBuffers: Int,
    numOutputBuffers: Int,
    maxInputBufferSize: Int,
) : SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, FlacDecoderException>(
    arrayOfNulls(numInputBuffers),
    arrayOfNulls(numOutputBuffers),
) {

    val channelCount: Int = config.channelCount

    val sampleRate: Int = config.sampleRate

    private val frameDecoder = FlacNativeDecoder(config)

    /** 输入缓冲不保证可访问底层数组，先拷入复用缓冲 */
    private var inputScratch = ByteArray(0)

    /** 输出缓冲若是堆缓冲，先写这块再整体拷过去；native 只认直接地址 */
    private var pcmScratch: ByteBuffer = ByteBuffer.allocateDirect(0)

    /** 跳过坏帧只报一次，损坏区间往往连着一片 */
    private var skipReported = false

    init {
        setInitialInputBufferSize(maxInputBufferSize)
    }

    override fun getName(): String = NAME

    override fun createInputBuffer(): DecoderInputBuffer =
        DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)

    override fun createOutputBuffer(): SimpleDecoderOutputBuffer =
        SimpleDecoderOutputBuffer(this::releaseOutputBuffer)

    override fun createUnexpectedDecodeException(error: Throwable): FlacDecoderException =
        FlacDecoderException("FLAC 解码出现意外错误", error)

    override fun decode(
        inputBuffer: DecoderInputBuffer,
        outputBuffer: SimpleDecoderOutputBuffer,
        reset: Boolean,
    ): FlacDecoderException? {
        val data = inputBuffer.data ?: return FlacDecoderException("输入缓冲为空")
        val size = data.remaining()
        if (size <= 0) return FlacDecoderException("输入缓冲为长度 0 的帧")

        val bytes = scratchFor(size)
        data.duplicate().get(bytes, 0, size)

        try {
            frameDecoder.decodeSkippingCorrupt(bytes, size)
        } catch (e: RuntimeException) {
            return FlacDecoderException("FLAC 帧解码失败", e)
        }
        if (!skipReported && frameDecoder.skippedBytes > 0) {
            skipReported = true
            CrashLogManager.logException(
                TAG,
                "FLAC 坏帧已跳过：${frameDecoder.skippedBytes} 字节，" +
                    (frameDecoder.lastFailure ?: "已对齐到下一个帧头"),
            )
        }

        val byteCount = frameDecoder.frameByteCount(outputEncoding)
        val target = outputBuffer.init(inputBuffer.timeUs, byteCount)
        val destination = if (target.isDirect) target else scratchForPcm(byteCount)
        try {
            frameDecoder.writePcm(destination, outputEncoding)
        } catch (e: RuntimeException) {
            return FlacDecoderException("FLAC 帧写 PCM 失败", e)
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
        const val NAME = "echotide.flac.decoder"

        /** 日志标签，与渲染器同名便于定位 */
        const val TAG = "FlacDecoder"
    }
}

/** FLAC 解码失败：媒体3 会转成播放错误；此时由系统解码器兜底 */
@UnstableApi
internal class FlacDecoderException(message: String, cause: Throwable? = null) :
    DecoderException(message, cause)
