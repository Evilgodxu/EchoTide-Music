package com.yichao.evilgodxu.data.music.playback.pipeline

import com.yichao.evilgodxu.data.music.playback.pcm.PcmSampleEncoding
import com.yichao.evilgodxu.data.music.playback.pcm.PcmConversion
import com.yichao.evilgodxu.data.music.playback.pcm.packIntPcm
import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.codec.pcmEncoding
import com.yichao.evilgodxu.data.music.playback.container.PcmSampleFormat
import com.yichao.evilgodxu.data.music.playback.container.PcmStreamFormat
import java.nio.ByteBuffer

/**
 * 未压缩 PCM 的进程内直通解码器：容器按包交付原始字节，这里按整帧保留，
 * 需要写出时再转成目标编码（含 Unsigned8、Float64 这类 AudioTrack 不直接受理的源格式）。
 *
 * 包的字节数以解复用器交付为准，末尾不足一帧的零头直接丢弃；
 * 不跨包保存状态，跳转后重建即可。
 */
internal class PcmPacketDecoder(
    private val format: PcmStreamFormat,
) : InProcessDecoder {

    override val decoderName: String = "echotide.pcm.decoder"

    private val sourceEncoding = mediaEncodingOf(format.sampleFormat, format.bigEndian)
    private val frameSize = format.frameSize

    private var packetBytes = ByteArray(0)
    private var usableBytes = 0

    override val channelCount: Int = format.channelCount

    override val sampleRate: Int = format.sampleRate

    override var sampleCount: Int = 0
        private set

    override fun decode(data: ByteArray, length: Int) {
        val frames = if (frameSize > 0) length / frameSize else 0
        usableBytes = frames * frameSize
        sampleCount = frames
        if (usableBytes <= 0) return
        if (packetBytes.size < usableBytes) packetBytes = ByteArray(usableBytes)
        data.copyInto(packetBytes, 0, 0, usableBytes)
    }

    override fun frameByteCount(encoding: PcmEncoding): Int =
        sampleCount * channelCount * encoding.bytesPerSample

    override fun writePcm(out: ByteBuffer, encoding: PcmEncoding): Int {
        if (usableBytes <= 0) return 0
        val before = out.position()
        val source = ByteBuffer.wrap(packetBytes, 0, usableBytes)
        packIntPcm(source, out, sourceEncoding, encoding.pcmEncoding())
        return out.position() - before
    }

    private companion object {
        /** 源字节口径按容器给出的样本格式解释，与目标写出编码无关 */
        fun mediaEncodingOf(sampleFormat: PcmSampleFormat, bigEndian: Boolean): Int = when (sampleFormat) {
            PcmSampleFormat.Unsigned8 -> PcmSampleEncoding.PCM_8BIT
            PcmSampleFormat.Signed8 -> PcmSampleEncoding.PCM_8BIT_SIGNED
            PcmSampleFormat.Signed16 ->
                if (bigEndian) PcmSampleEncoding.PCM_16BIT_BIG_ENDIAN else PcmSampleEncoding.PCM_16BIT
            PcmSampleFormat.Signed24 ->
                if (bigEndian) PcmSampleEncoding.PCM_24BIT_BIG_ENDIAN else PcmSampleEncoding.PCM_24BIT
            PcmSampleFormat.Signed32 ->
                if (bigEndian) PcmSampleEncoding.PCM_32BIT_BIG_ENDIAN else PcmSampleEncoding.PCM_32BIT
            PcmSampleFormat.Float32 ->
                if (bigEndian) PcmSampleEncoding.PCM_FLOAT_BIG_ENDIAN else PcmSampleEncoding.PCM_FLOAT
            PcmSampleFormat.Float64 ->
                if (bigEndian) PcmSampleEncoding.PCM_DOUBLE_BIG_ENDIAN else PcmSampleEncoding.PCM_DOUBLE
        }
    }
}
