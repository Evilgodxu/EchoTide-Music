package com.yichao.evilgodxu.data.music.playback.ape

import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.codec.NativeCodec
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.container.ApeStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.ape.ApeNativeDecoderConstants
import java.nio.ByteBuffer

/**
 * APE 帧解码，解算在 native。
 *
 * 包数据由 ApeDemuxer 交付：首字节为帧起点在 4 字节字内的对齐偏移，
 * 随后 4 字节小端为本帧样本数，其余为按字对齐的帧字节（含末尾预读余量）。
 * 实例由单个解码线程独占。
 */
internal class ApeNativeDecoder(private val format: ApeStreamFormat) : InProcessDecoder {

    override val decoderName: String = "echotide.ape.decoder"

    private val handle: Long = NativeCodec.createApe(
        fileVersion = format.fileVersion,
        programVersion = format.programVersion,
        compressionLevel = format.compressionLevel,
        formatFlags = format.formatFlags,
        sampleRate = format.sampleRate,
        channelCount = format.channelCount,
        bitsPerSample = format.bitsPerSample,
        maxBlockSize = format.blocksPerFrame,
    ).also {
        require(it != 0L) { "APE 解码核配置不受支持" }
    }

    override val channelCount: Int = format.channelCount

    override val sampleRate: Int = format.sampleRate

    override var sampleCount: Int = 0
        private set

    override fun decode(data: ByteArray, length: Int) {
        require(length >= ApeNativeDecoderConstants.PACKET_HEADER_BYTES) { "APE 包长度不足：$length" }
        val skipBytes = data[ApeNativeDecoderConstants.SKIP_BYTE_OFFSET].toInt() and 0xFF
        val frameBlocks = (data[ApeNativeDecoderConstants.FRAME_BLOCKS_OFFSET].toInt() and 0xFF) or
            ((data[ApeNativeDecoderConstants.FRAME_BLOCKS_OFFSET + 1].toInt() and 0xFF) shl 8) or
            ((data[ApeNativeDecoderConstants.FRAME_BLOCKS_OFFSET + 2].toInt() and 0xFF) shl 16) or
            ((data[ApeNativeDecoderConstants.FRAME_BLOCKS_OFFSET + 3].toInt() and 0xFF) shl 24)
        val decoded = NativeCodec.decodeApe(
            handle = handle,
            data = data,
            offset = ApeNativeDecoderConstants.PACKET_HEADER_BYTES,
            length = length - ApeNativeDecoderConstants.PACKET_HEADER_BYTES,
            skipBytes = skipBytes,
            frameBlocks = frameBlocks,
        )
        if (decoded < 0) throw IllegalArgumentException(NativeCodec.describe(decoded))
        sampleCount = decoded
    }

    override fun frameByteCount(encoding: PcmEncoding): Int =
        sampleCount * channelCount * encoding.bytesPerSample

    override fun writePcm(out: ByteBuffer, encoding: PcmEncoding): Int {
        val written = NativeCodec.writePcmApe(handle, out, encoding.ordinal)
        if (written < 0) throw IllegalArgumentException(NativeCodec.describe(written))
        return written
    }

    override fun close() {
        NativeCodec.destroyApe(handle)
    }

}