package com.yichao.evilgodxu.data.music.playback.aac

import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import java.nio.ByteBuffer

/**
 * media3 适配层：AAC 访问单元解码 + PCM 写出。
 *
 * 输入缓冲的时间戳逐帧透传；reset 时清核内状态（跳转、换轨都会走到）。
 * 首帧解出后若实际采样率与容器声明不符，把容器值纠正过来，避免整轨都被拉伸或压缩。
 *
 * 编码器的前导延迟（mp4 的 edit list 给出，单位是输出采样率的样本数）在这里丢掉：
 * 那一段是编码器与解码器滤波器组的启动样本，放出来就是开头的极短静音。末端的补零
 * 样本容器一般不标，不做处理——它落在最后一帧尾部，切歌瞬间听不出来。
 */
@UnstableApi
internal class AacDecoder(
    val channelCount: Int,
    val sampleRate: Int,
    val outputEncoding: PcmEncoding,
    csd: ByteArray,
    encoderDelaySamples: Int,
    numInputBuffers: Int,
    numOutputBuffers: Int,
    maxInputBufferSize: Int,
) : SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, AacDecoderException>(
    arrayOfNulls(numInputBuffers),
    arrayOfNulls(numOutputBuffers),
) {

    private val frameDecoder = AacNativeDecoder(csd, sampleRate, channelCount)

    /** 首帧之后以核内报告的参数为准 */
    var actualSampleRate: Int = sampleRate
        private set

    var actualChannelCount: Int = channelCount
        private set

    /** 还没丢掉的前导样本数，跨帧累计；跳转不重置，同一轨只丢一次 */
    private var skipRemaining: Int = encoderDelaySamples.coerceAtLeast(0)

    /** 输入缓冲不保证可访问底层数组，先拷入复用缓冲 */
    private var inputScratch = ByteArray(0)

    /** native 只认直接地址；输出缓冲是堆缓冲时先写这里再整体拷过去 */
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
        if (reset) frameDecoder.reset()

        val data = inputBuffer.data ?: return AacDecoderException("输入缓冲为空")
        val size = data.remaining()
        if (size <= 0) return AacDecoderException("输入缓冲为长度 0 的访问单元")

        val bytes = scratchFor(size)
        data.duplicate().get(bytes, 0, size)

        try {
            frameDecoder.decode(bytes, size)
        } catch (e: RuntimeException) {
            return AacDecoderException("AAC 访问单元解码失败", e)
        }

        val decodedChannels = frameDecoder.actualChannelCount().takeIf { it > 0 } ?: channelCount
        val decodedRate = frameDecoder.actualSampleRate().takeIf { it > 0 } ?: sampleRate
        if (decodedChannels != actualChannelCount || decodedRate != actualSampleRate) {
            actualChannelCount = decodedChannels
            actualSampleRate = decodedRate
        }

        val frameSamples = frameDecoder.sampleCount

        // ADTS 流在帧头同步完成前可能没有输出：交一个空缓冲，继续下一帧
        if (frameSamples <= 0) {
            val empty = outputBuffer.init(inputBuffer.timeUs, 0)
            empty.position(0)
            empty.limit(0)
            return null
        }

        val stride = decodedChannels * outputEncoding.bytesPerSample
        val byteCount = frameSamples * stride
        val scratch = scratchForPcm(byteCount)
        scratch.clear()
        try {
            frameDecoder.writePcm(scratch, outputEncoding)
        } catch (e: RuntimeException) {
            return AacDecoderException("AAC 帧写 PCM 失败", e)
        }

        val dropSamples = skipRemaining.coerceAtMost(frameSamples)
        skipRemaining -= dropSamples
        val produced = byteCount - dropSamples * stride
        val timeUs = inputBuffer.timeUs + dropSamples * 1_000_000L / decodedRate

        val target = outputBuffer.init(timeUs, produced)
        scratch.position(dropSamples * stride)
        scratch.limit(byteCount)
        target.put(scratch)
        target.position(0)
        target.limit(produced)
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

/** AAC 解码失败：媒体3 会转成播放错误 */
@UnstableApi
internal class AacDecoderException(message: String, cause: Throwable? = null) :
    DecoderException(message, cause)