package com.yichao.evilgodxu.data.music.playback.container.ape

import com.yichao.evilgodxu.data.music.playback.container.ApeStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.AudioTime
import com.yichao.evilgodxu.data.music.playback.container.ContainerOpener
import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.SeekIndex
import com.yichao.evilgodxu.data.music.playback.container.SeekTarget
import com.yichao.evilgodxu.data.music.playback.container.readBytes
import com.yichao.evilgodxu.data.music.playback.container.readFully

// 文件头前的垃圾/ID3v2 最多允许 1 MiB；普通文件先读探测窗口
private const val SCAN_LIMIT_BYTES = 1024 * 1024
private const val PROBE_BYTES = 4 * 1024

// 描述符定长 52 字节：其后紧跟 24 字节 APE_HEADER
private const val DESCRIPTOR_BYTES = 52
private const val APE_HEADER_BYTES = 24

// 单帧字节上限：极端等级多声道也不应超过该值，超限视为损坏
private const val MAX_FRAME_BYTES = 64 * 1024 * 1024

// 寻址表项上限，防止损坏头触发超大分配
private const val MAX_FRAMES = 4_000_000

// 帧包末尾为解码器预读预留的零字节
private const val PACKET_TAIL_PADDING_BYTES = 4

/**
 * 原生 APE（Monkey's Audio 3.99+）容器探测与打开。
 *
 * 只支持现代 3.99+ 码流：描述符、APE 头、字节寻址表与帧数据。帧数据按 4 字节字连续排布，
 * 帧起点可能落在字内任意字节，交付包时把帧前对齐字节一并带上，由解码核按字读取。
 */
internal object ApeContainer : ContainerOpener {

    override fun open(source: RandomAccessSource): AudioDemuxer? {
        val probeLength = minOf(source.size, PROBE_BYTES.toLong()).toInt()
        if (probeLength < DESCRIPTOR_BYTES + APE_HEADER_BYTES) return null
        var window = source.readBytes(0, probeLength)
        var descriptorStart = findDescriptor(window)
        if (descriptorStart == null) {
            // 只有 ID3v2 顶头才值得放大窗口找描述符，普通容器不额外读 1MB
            if (window.size < 3 || String(window, 0, 3, Charsets.ISO_8859_1) != "ID3") return null
            val scanLength = minOf(source.size, (SCAN_LIMIT_BYTES + DESCRIPTOR_BYTES + APE_HEADER_BYTES).toLong()).toInt()
            if (scanLength <= probeLength) return null
            window = source.readBytes(0, scanLength)
            descriptorStart = findDescriptor(window) ?: return null
        }
        val base = descriptorStart
        val fileVersion = u16(window, base + 4)
        val programVersion = u16(window, base + 6)
        val descriptorBytes = u32(window, base + 8)
        val headerBytes = u32(window, base + 12)
        val seekTableBytes = u32(window, base + 16)
        val headerDataBytes = u32(window, base + 20)
        val frameDataBytes = u64(window, base + 24)
        if (descriptorBytes < DESCRIPTOR_BYTES || headerBytes < APE_HEADER_BYTES) {
            throw DemuxException.MalformedContainer("APE 头部长度非法")
        }
        val headerStart = base + DESCRIPTOR_BYTES
        if (headerStart + APE_HEADER_BYTES > window.size) {
            throw DemuxException.MalformedContainer("APE 头越过扫描窗口")
        }
        if (fileVersion < 3990) {
            throw DemuxException.UnsupportedContainer("仅支持 APE 3.99+（文件版本 $fileVersion）")
        }
        val compressionLevel = u16(window, headerStart)
        val formatFlags = u16(window, headerStart + 2)
        val blocksPerFrame = u32(window, headerStart + 4)
        val finalFrameBlocks = u32(window, headerStart + 8)
        val totalFrames = u32(window, headerStart + 12)
        val bitsPerSample = u16(window, headerStart + 16)
        val channelCount = u16(window, headerStart + 18)
        val sampleRate = u32(window, headerStart + 20)
        if ((formatFlags and FORMAT_FLAG_FLOATING_POINT) != 0) {
            throw DemuxException.UnsupportedContainer("不支持浮点 APE")
        }
        if (compressionLevel !in SUPPORTED_LEVELS) {
            throw DemuxException.UnsupportedContainer("不支持的 APE 压缩等级：$compressionLevel")
        }
        if (bitsPerSample !in SUPPORTED_BITS || channelCount !in 1..MAX_CHANNELS ||
            sampleRate <= 0 || sampleRate > MAX_SAMPLE_RATE
        ) {
            throw DemuxException.MalformedContainer(
                "APE 流规格非法：${sampleRate}Hz/${channelCount}ch/${bitsPerSample}bit",
            )
        }
        if (totalFrames <= 0 || totalFrames > MAX_FRAMES || blocksPerFrame <= 0 ||
            finalFrameBlocks <= 0 || finalFrameBlocks > blocksPerFrame
        ) {
            throw DemuxException.MalformedContainer("APE 帧参数非法")
        }
        val tableBytes = totalFrames * 4L
        if (tableBytes > seekTableBytes) {
            throw DemuxException.MalformedContainer("APE 寻址表长度不足")
        }
        val seekBase = base.toLong() + descriptorBytes + headerBytes
        val frameDataRelative = descriptorBytes + headerBytes + seekTableBytes + headerDataBytes
        val frameDataStart = base.toLong() + frameDataRelative
        val frameDataEnd = frameDataStart + frameDataBytes
        if (frameDataRelative < 0 || frameDataBytes < 0 || frameDataEnd < frameDataStart || frameDataEnd > source.size) {
            throw DemuxException.MalformedContainer("APE 帧数据越界：起点 $frameDataStart，终点 $frameDataEnd")
        }
        val table = source.readBytes(seekBase, tableBytes.toInt())
        val offsets = LongArray(totalFrames.toInt())
        var carry = 0L
        var previous = 0
        for (index in offsets.indices) {
            val current = u32(table, index * 4).toInt()
            if (current < previous) carry += 0x1_0000_0000L
            offsets[index] = carry + (current.toLong() and 0xFFFF_FFFFL) + base.toLong()
            if (index == 0 && offsets[0] < frameDataStart) {
                throw DemuxException.MalformedContainer("APE 首帧位于数据区之前")
            }
            if (offsets[index] < frameDataStart || offsets[index] >= frameDataEnd) {
                throw DemuxException.MalformedContainer("APE 帧偏移越界：帧 $index")
            }
            if (index > 0 && offsets[index] <= offsets[index - 1]) {
                throw DemuxException.MalformedContainer("APE 帧偏移未递增：帧 $index")
            }
            previous = current
        }
        var maxFrameBytes = 0
        for (index in offsets.indices) {
            val end = if (index + 1 < offsets.size) offsets[index + 1] else frameDataEnd
            val frameBytes = end - offsets[index]
            if (frameBytes <= 0L || frameBytes > MAX_FRAME_BYTES) {
                throw DemuxException.MalformedContainer("APE 帧长度非法：帧 $index，$frameBytes 字节")
            }
            if (frameBytes > maxFrameBytes) maxFrameBytes = frameBytes.toInt()
        }
        val totalSamples = (totalFrames - 1) * blocksPerFrame + finalFrameBlocks
        val format = ApeStreamFormat(
            sampleRate = sampleRate.toInt(),
            channelCount = channelCount,
            fileVersion = fileVersion,
            programVersion = programVersion,
            compressionLevel = compressionLevel,
            formatFlags = formatFlags,
            bitsPerSample = bitsPerSample,
            blocksPerFrame = blocksPerFrame.toInt(),
            finalFrameBlocks = finalFrameBlocks.toInt(),
            totalFrames = totalFrames.toInt(),
            totalSamples = totalSamples,
            maxFrameBytes = maxFrameBytes,
        )
        val info = AudioStreamInfo(
            format = format,
            dataStartOffset = offsets[0],
            dataLengthBytes = frameDataBytes,
            durationUs = format.durationUs,
        )
        val seekIndex = ApeSeekIndex(offsets, format)
        return ApeDemuxer(
            source = source,
            info = info,
            format = format,
            seekIndex = seekIndex,
            offsets = offsets,
            frameDataEnd = frameDataEnd,
        )
    }

    // 在扫描窗口里找到结构可信的描述符起点；跳过前缀里的偶然魔数
    private fun findDescriptor(window: ByteArray): Int? {
        val limit = minOf(window.size - DESCRIPTOR_BYTES - APE_HEADER_BYTES, SCAN_LIMIT_BYTES)
        var position = 0
        while (position <= limit) {
            val magic = when {
                matches(window, position, "MAC ") -> true
                matches(window, position, "MACF") -> true
                else -> false
            }
            if (!magic) {
                position++
                continue
            }
            val descriptorBytes = u32(window, position + 8)
            val headerBytes = u32(window, position + 12)
            val seekBytes = u32(window, position + 16)
            if (descriptorBytes in DESCRIPTOR_BYTES..4096 && headerBytes in APE_HEADER_BYTES..4096 &&
                seekBytes % 4L == 0L
            ) {
                return position
            }
            position++
        }
        return null
    }

    private fun matches(bytes: ByteArray, at: Int, text: String): Boolean {
        if (at + text.length > bytes.size) return false
        for (index in text.indices) {
            if (bytes[at + index] != text[index].code.toByte()) return false
        }
        return true
    }

    private fun u16(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF) or ((bytes[at + 1].toInt() and 0xFF) shl 8)

    private fun u32(bytes: ByteArray, at: Int): Long =
        (bytes[at].toLong() and 0xFF) or
            ((bytes[at + 1].toLong() and 0xFF) shl 8) or
            ((bytes[at + 2].toLong() and 0xFF) shl 16) or
            ((bytes[at + 3].toLong() and 0xFF) shl 24)

    private fun u64(bytes: ByteArray, at: Int): Long =
        u32(bytes, at) or (u32(bytes, at + 4) shl 32)

    private const val FORMAT_FLAG_FLOATING_POINT = 1 shl 12
    private const val MAX_CHANNELS = 32
    private const val MAX_SAMPLE_RATE = 768_000
    private val SUPPORTED_LEVELS = setOf(1000, 2000, 3000, 4000, 5000)
    private val SUPPORTED_BITS = setOf(8, 16, 24, 32)
}

/** APE 帧表定位：每个帧头都是可独立解码的落点 */
internal class ApeSeekIndex(
    private val offsets: LongArray,
    private val format: ApeStreamFormat,
) : SeekIndex {

    override val isSeekable: Boolean = offsets.isNotEmpty()

    override fun resolve(timeUs: Long): SeekTarget {
        val durationUs = format.durationUs
        val clampedUs = timeUs.coerceIn(0L, durationUs)
        val sample = (clampedUs * format.sampleRate) / 1_000_000L
            .coerceIn(0L, (format.totalSamples - 1L).coerceAtLeast(0L))
        val frame = (sample / format.blocksPerFrame.toLong())
            .coerceIn(0L, (format.totalFrames - 1).toLong())
            .toInt()
        val landedUs = AudioTime.samplesToDurationUs(frame.toLong() * format.blocksPerFrame, format.sampleRate)
        return SeekTarget(timeUs = landedUs, byteOffset = offsets[frame], exact = landedUs == clampedUs)
    }
}

/** APE 解复用：每帧一包，包内带上字对齐前缀与该帧样本数 */
internal class ApeDemuxer(
    private val source: RandomAccessSource,
    override val info: AudioStreamInfo,
    private val format: ApeStreamFormat,
    override val seekIndex: SeekIndex,
    private val offsets: LongArray,
    private val frameDataEnd: Long,
) : AudioDemuxer {

    private var frameIndex = 0
    private var finished = offsets.isEmpty()

    override fun seek(timeUs: Long): SeekTarget {
        val target = seekIndex.resolve(timeUs)
        val index = offsets.binarySearch(target.byteOffset)
        frameIndex = if (index >= 0) index else offsets.size
        finished = frameIndex >= offsets.size
        return target
    }

    override fun read(packet: PacketBuffer): DemuxRead {
        val payload = packet.payload
        if (finished) {
            payload.clear()
            payload.limit(0)
            return DemuxRead.EndOfStream
        }
        val index = frameIndex
        val start = offsets[index]
        val end = if (index + 1 < offsets.size) offsets[index + 1] else frameDataEnd
        val frameBytes = end - start
        val remainder = ((start - offsets[0]) % 4L).toInt()
        val alignedStart = start - remainder
        val alignedBytes = (frameBytes + remainder).toInt()
        val totalBytes = ApeNativeDecoderConstants.PACKET_HEADER_BYTES + alignedBytes + PACKET_TAIL_PADDING_BYTES
        if (totalBytes > Int.MAX_VALUE || frameBytes <= 0L) {
            throw DemuxException.MalformedContainer("APE 帧长度非法：$frameBytes")
        }
        require(payload.capacity() >= totalBytes) {
            "包缓冲容量 ${payload.capacity()} 不足容纳 APE 帧（$totalBytes 字节）"
        }
        val frameBlocks = if (index == offsets.lastIndex) format.finalFrameBlocks else format.blocksPerFrame
        payload.clear()
        payload.put(remainder.toByte())
        payload.put((frameBlocks and 0xFF).toByte())
        payload.put(((frameBlocks shr 8) and 0xFF).toByte())
        payload.put(((frameBlocks shr 16) and 0xFF).toByte())
        payload.put(((frameBlocks shr 24) and 0xFF).toByte())
        payload.limit(ApeNativeDecoderConstants.PACKET_HEADER_BYTES + alignedBytes)
        source.readFully(alignedStart, payload, alignedBytes)
        payload.limit(totalBytes)
        repeat(PACKET_TAIL_PADDING_BYTES) { payload.put(0) }
        payload.flip()

        val startSample = index.toLong() * format.blocksPerFrame
        val startUs = AudioTime.samplesToDurationUs(startSample, format.sampleRate)
        val endUs = AudioTime.samplesToDurationUs(startSample + frameBlocks.toLong(), format.sampleRate)
        packet.timeUs = startUs
        packet.durationUs = endUs - startUs
        packet.isKeyframe = true
        frameIndex++
        if (frameIndex >= offsets.size) finished = true
        return DemuxRead.Packet
    }

    override fun close() {
        source.close()
    }
}

/** 与 ApeNativeDecoder 的私有包头约定共用同一组偏移常量 */
internal object ApeNativeDecoderConstants {
    const val SKIP_BYTE_OFFSET = 0
    const val FRAME_BLOCKS_OFFSET = 1
    const val PACKET_HEADER_BYTES = 5
}