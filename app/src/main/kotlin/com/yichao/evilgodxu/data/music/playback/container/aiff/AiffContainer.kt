package com.yichao.evilgodxu.data.music.playback.container.aiff

import com.yichao.evilgodxu.data.music.playback.container.AiffCompression
import com.yichao.evilgodxu.data.music.playback.container.AiffCompressedStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.AudioTime
import com.yichao.evilgodxu.data.music.playback.container.ContainerBytes
import com.yichao.evilgodxu.data.music.playback.container.ContainerOpener
import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.FrameLinearSeekIndex
import com.yichao.evilgodxu.data.music.playback.container.PcmSampleFormat
import com.yichao.evilgodxu.data.music.playback.container.PcmStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.pcm.PcmDemuxer
import com.yichao.evilgodxu.data.music.playback.container.readBytes

/**
 * AIFF / AIFF-C 容器探测与打开。
 *
 * 接管未压缩 PCM 与 IEEE 浮点：AIFF 与 AIFF-C 的 NONE/twos 为大端有符号 PCM，
 * sowt 为小端有符号 PCM，fl32/fl64 为大端浮点；AIFF-C 的 ulaw/alaw/ima4
 * 以压缩码流规格交给进程内解码器。其余压缩变体返回 null 交给后续实现。
 * 已确认 FORM/AIFF 身份后的结构损坏直接报错。
 */
internal object AiffContainer : ContainerOpener {

    override fun open(source: RandomAccessSource): AudioDemuxer? {
        if (source.size < AIFF_HEADER_BYTES) return null
        val header = source.readBytes(0, AIFF_HEADER_BYTES)
        if (!matchesHeader(header)) return null
        val isAifc = ContainerBytes.matches(header, 8, AIFC_TAG)
        var comm: CommInfo? = null
        var position = AIFF_HEADER_BYTES.toLong()
        while (position < source.size) {
            if (source.size - position < CHUNK_HEADER_BYTES) {
                throw DemuxException.MalformedContainer("块头越过容器末尾：偏移 $position")
            }
            val chunkHeader = source.readBytes(position, CHUNK_HEADER_BYTES)
            val id = ContainerBytes.ascii(chunkHeader, 0, CHUNK_ID_BYTES)
            val size = ContainerBytes.u32be(chunkHeader, CHUNK_SIZE_OFFSET)
            val bodyStart = position + CHUNK_HEADER_BYTES
            when (id) {
                COMM_ID -> {
                    val minBytes = if (isAifc) MIN_AIFC_COMM_BYTES else MIN_COMM_BYTES
                    if (size < minBytes) {
                        throw DemuxException.MalformedContainer("COMM 块长度不足：$size")
                    }
                    val paddedSize = size + (size and 1L)
                    if (paddedSize > source.size - bodyStart) {
                        throw DemuxException.MalformedContainer("COMM 块越过容器末尾")
                    }
                    val length = minOf(size, MAX_COMM_BYTES).toInt()
                    val fields = source.readBytes(bodyStart, length)
                    comm = parseComm(fields, isAifc) ?: return null
                    position = bodyStart + paddedSize
                }

                SSND_ID -> {
                    val info = comm
                        ?: throw DemuxException.MalformedContainer("SSND 块出现在 COMM 之前")
                    val available = source.size - bodyStart
                    if (available < MIN_SSND_HEADER_BYTES) {
                        throw DemuxException.MalformedContainer("SSND 块长度不足：$available")
                    }
                    val rawChunkBytes = if (size in 1 until available) size else available
                    val ssndHeader = source.readBytes(bodyStart, MIN_SSND_HEADER_BYTES.toInt())
                    val offset = ContainerBytes.u32be(ssndHeader, 0)
                    if (offset > rawChunkBytes - MIN_SSND_HEADER_BYTES) {
                        throw DemuxException.MalformedContainer("SSND 偏移越过块末尾：$offset")
                    }
                    val soundStart = bodyStart + MIN_SSND_HEADER_BYTES + offset
                    val soundBytes = rawChunkBytes - MIN_SSND_HEADER_BYTES - offset
                    return when (val streamFormat = info.format) {
                        is PcmStreamFormat -> openPcm(source, streamFormat, soundStart, soundBytes, info.numSampleFrames)
                        is AiffCompressedStreamFormat -> openCompressed(
                            source,
                            streamFormat,
                            soundStart,
                            soundBytes,
                            info.numSampleFrames,
                        )
                        else -> return null
                    }
                }

                else -> {
                    val paddedSize = size + (size and 1L)
                    if (paddedSize > source.size - bodyStart) {
                        throw DemuxException.MalformedContainer("块 $id 越过容器末尾")
                    }
                    position = bodyStart + paddedSize
                }
            }
        }
        throw DemuxException.MalformedContainer("未找到 SSND 块")
    }

    private fun parseComm(fields: ByteArray, isAifc: Boolean): CommInfo? {
        val channelCount = ContainerBytes.u16be(fields, CHANNEL_COUNT_OFFSET)
        val numSampleFrames = ContainerBytes.u32be(fields, SAMPLE_FRAMES_OFFSET)
        val sampleSize = ContainerBytes.u16be(fields, SAMPLE_SIZE_OFFSET)
        val sampleRate = extended80ToInt(fields, SAMPLE_RATE_OFFSET)
        if (channelCount !in 1..MAX_CHANNELS) {
            throw DemuxException.MalformedContainer("声道数非法：$channelCount")
        }
        if (sampleRate !in 1..MAX_SAMPLE_RATE) {
            throw DemuxException.MalformedContainer("采样率非法：$sampleRate")
        }
        val compression = if (isAifc) ContainerBytes.ascii(fields, COMPRESSION_TYPE_OFFSET, 4) else null
        val compressionKey = compression?.uppercase()
        val format: AudioStreamFormat = when (compressionKey) {
            COMPRESSION_ULAW -> AiffCompressedStreamFormat(AiffCompression.Ulaw, sampleRate.toInt(), channelCount)
            COMPRESSION_ALAW -> AiffCompressedStreamFormat(AiffCompression.Alaw, sampleRate.toInt(), channelCount)
            COMPRESSION_IMA4 -> AiffCompressedStreamFormat(AiffCompression.Ima4, sampleRate.toInt(), channelCount)
            else -> {
                val sampleFormat = pcmSampleFormatOf(sampleSize, compressionKey) ?: return null
                val bigEndian = compressionKey != COMPRESSION_SOWT
                PcmStreamFormat(
                    sampleFormat = sampleFormat,
                    sampleRate = sampleRate.toInt(),
                    channelCount = channelCount,
                    bigEndian = bigEndian,
                )
            }
        }
        return CommInfo(format = format, numSampleFrames = numSampleFrames)
    }

    private fun openPcm(
        source: RandomAccessSource,
        format: PcmStreamFormat,
        soundStart: Long,
        soundBytes: Long,
        declaredFrames: Long,
    ): AudioDemuxer {
        val frameSize = format.frameSize
        val availableFrames = soundBytes / frameSize
        // 声明帧数大于实际时按实际截断，为 0 或缺失时按实际长度
        val frameCount = clampFrameCount(declaredFrames, availableFrames)
        val dataBytes = frameCount * frameSize
        val streamInfo = AudioStreamInfo(
            format = format,
            dataStartOffset = soundStart,
            dataLengthBytes = dataBytes,
            durationUs = AudioTime.samplesToDurationUs(frameCount, format.sampleRate),
        )
        val seekIndex = FrameLinearSeekIndex(
            dataStartOffset = soundStart,
            frameSize = frameSize,
            sampleRate = format.sampleRate,
            frameCount = frameCount,
        )
        return PcmDemuxer(source, streamInfo, format, seekIndex)
    }

    private fun openCompressed(
        source: RandomAccessSource,
        format: AiffCompressedStreamFormat,
        soundStart: Long,
        soundBytes: Long,
        declaredFrames: Long,
    ): AudioDemuxer {
        val compression = format.compression
        if (compression == AiffCompression.Ima4) {
            val channels = format.channelCount
            val unitBytes = compression.encodedBytesPerUnit(channels)
            val availablePackets = soundBytes / unitBytes
            // ffmpeg / Apple 编码器在 IMA4 的 COMM 里记的是 64 帧包数；
            // 也有工具按解码后帧数写，落在包数范围内时按包数解释，否则按帧数截断
            val packets: Long
            val frameCount: Long
            if (declaredFrames in 1..availablePackets) {
                packets = declaredFrames
                frameCount = packets * compression.framesPerUnit
            } else {
                val availableFrames = availablePackets * compression.framesPerUnit
                frameCount = clampFrameCount(declaredFrames, availableFrames)
                packets = (frameCount + compression.framesPerUnit - 1) / compression.framesPerUnit
            }
            val decodedFrames = packets * compression.framesPerUnit
            val streamInfo = AudioStreamInfo(
                format = format,
                dataStartOffset = soundStart,
                dataLengthBytes = packets * unitBytes,
                durationUs = AudioTime.samplesToDurationUs(frameCount, format.sampleRate),
                encoderPaddingSamples = (decodedFrames - frameCount).toInt(),
            )
            val seekIndex = AiffCompressedSeekIndex(
                dataStartOffset = soundStart,
                unitBytes = unitBytes,
                unitFrames = compression.framesPerUnit,
                sampleRate = format.sampleRate,
                frameCount = frameCount,
            )
            return AiffCompressedDemuxer(source, streamInfo, format, seekIndex, frameCount)
        }
        val availableFrames = compression.availableFrames(soundBytes, format.channelCount)
        val frameCount = clampFrameCount(declaredFrames, availableFrames)
        val dataBytes = compression.encodedBytesForFrames(frameCount, format.channelCount)
        val decodedFrames = if (compression.fixedPacket) {
            ((frameCount + compression.framesPerUnit - 1) / compression.framesPerUnit) * compression.framesPerUnit
        } else {
            frameCount
        }
        val streamInfo = AudioStreamInfo(
            format = format,
            dataStartOffset = soundStart,
            dataLengthBytes = dataBytes,
            durationUs = AudioTime.samplesToDurationUs(frameCount, format.sampleRate),
            encoderPaddingSamples = (decodedFrames - frameCount).toInt(),
        )
        val seekIndex = AiffCompressedSeekIndex(
            dataStartOffset = soundStart,
            unitBytes = compression.encodedBytesPerUnit(format.channelCount),
            unitFrames = compression.framesPerUnit,
            sampleRate = format.sampleRate,
            frameCount = frameCount,
        )
        return AiffCompressedDemuxer(source, streamInfo, format, seekIndex, frameCount)
    }

    private fun clampFrameCount(declaredFrames: Long, availableFrames: Long): Long =
        if (declaredFrames in 1 until availableFrames) declaredFrames else availableFrames

    private fun pcmSampleFormatOf(sampleSize: Int, compressionKey: String?): PcmSampleFormat? {
        if (compressionKey == null) return signedPcmFormatOf(sampleSize)
        return when (compressionKey) {
            COMPRESSION_NONE, COMPRESSION_TWOS, COMPRESSION_SOWT -> signedPcmFormatOf(sampleSize)
            COMPRESSION_IN24 -> if (sampleSize == 24) PcmSampleFormat.Signed24 else null
            COMPRESSION_IN32 -> if (sampleSize == 32) PcmSampleFormat.Signed32 else null
            COMPRESSION_FL32 -> if (sampleSize == 32) PcmSampleFormat.Float32 else null
            COMPRESSION_FL64 -> if (sampleSize == 64) PcmSampleFormat.Float64 else null
            else -> null
        }
    }

    private fun signedPcmFormatOf(bitsPerSample: Int): PcmSampleFormat? = when (bitsPerSample) {
        8 -> PcmSampleFormat.Signed8
        16 -> PcmSampleFormat.Signed16
        24 -> PcmSampleFormat.Signed24
        32 -> PcmSampleFormat.Signed32
        else -> null
    }

    // IEEE 754 80 位扩展精度（大端）：1 位符号 + 15 位指数 + 64 位尾数（含显式整数位）
    private fun extended80ToInt(fields: ByteArray, at: Int): Long {
        val first = fields[at].toInt() and 0xFF
        val negative = first and 0x80 != 0
        val exponent = ((first and 0x7F) shl 8) or (fields[at + 1].toInt() and 0xFF)
        if (negative || exponent == 0 || exponent == EXTENDED_EXPONENT_MAX) return 0L
        val hi = ContainerBytes.u32be(fields, at + 2)
        val lo = ContainerBytes.u32be(fields, at + 6)
        val mantissa = hi * 4294967296.0 + lo
        if (mantissa == 0.0) return 0L
        val value = Math.scalb(mantissa, exponent - EXTENDED_EXPONENT_BIAS - 63)
        if (!value.isFinite() || value <= 0.0) return 0L
        val rounded = Math.round(value)
        return if (kotlin.math.abs(value - rounded) > 1e-6) 0L else rounded
    }

    private class CommInfo(val format: AudioStreamFormat, val numSampleFrames: Long)

    /** 按头 12 字节判定是否为 FORM/AIFF 或 FORM/AIFC */
    fun matchesHeader(header: ByteArray): Boolean =
        header.size >= AIFF_HEADER_BYTES &&
            ContainerBytes.matches(header, 0, FORM_TAG) &&
            (ContainerBytes.matches(header, 8, AIFF_TAG) || ContainerBytes.matches(header, 8, AIFC_TAG))

    private const val AIFF_HEADER_BYTES = 12
    private const val CHUNK_HEADER_BYTES = 8
    private const val CHUNK_ID_BYTES = 4
    private const val CHUNK_SIZE_OFFSET = 4
    private const val FORM_TAG = "FORM"
    private const val AIFF_TAG = "AIFF"
    private const val AIFC_TAG = "AIFC"
    private const val COMM_ID = "COMM"
    private const val SSND_ID = "SSND"

    // COMM：声道 2 + 帧数 4 + 位深 2 + 采样率 10
    private const val MIN_COMM_BYTES = 18L
    // AIFF-C 在 COMM 末尾多 4 字节压缩类型
    private const val MIN_AIFC_COMM_BYTES = 22L
    private const val MAX_COMM_BYTES = 22L
    // SSND：偏移 4 + 块大小 4
    private const val MIN_SSND_HEADER_BYTES = 8L
    private const val CHANNEL_COUNT_OFFSET = 0
    private const val SAMPLE_FRAMES_OFFSET = 2
    private const val SAMPLE_SIZE_OFFSET = 6
    private const val SAMPLE_RATE_OFFSET = 8
    private const val COMPRESSION_TYPE_OFFSET = 18
    private const val COMPRESSION_NONE = "NONE"
    private const val COMPRESSION_TWOS = "TWOS"
    private const val COMPRESSION_SOWT = "SOWT"
    private const val COMPRESSION_IN24 = "IN24"
    private const val COMPRESSION_IN32 = "IN32"
    private const val COMPRESSION_FL32 = "FL32"
    private const val COMPRESSION_FL64 = "FL64"
    private const val COMPRESSION_ULAW = "ULAW"
    private const val COMPRESSION_ALAW = "ALAW"
    private const val COMPRESSION_IMA4 = "IMA4"
    private const val MAX_CHANNELS = 64
    private const val MAX_SAMPLE_RATE = 768_000L
    private const val EXTENDED_EXPONENT_BIAS = 16383
    private const val EXTENDED_EXPONENT_MAX = 0x7FFF
}