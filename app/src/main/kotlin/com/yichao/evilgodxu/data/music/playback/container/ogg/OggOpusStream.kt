package com.yichao.evilgodxu.data.music.playback.container.ogg

import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.AudioTime
import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.OpusStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.SeekTarget

/** Ogg Opus 流打开：解析 OpusHead 并跳过 OpusTags/重复头包，直到首个音频包 */
internal object OggOpusStream {

    fun open(
        source: RandomAccessSource,
        reader: OggPacketReader,
        serialNumber: Long,
    ): AudioDemuxer {
        val format = OggOpus.parseHead(reader.bytes, reader.length)
        var hasAudio = false
        while (reader.next()) {
            if (OggOpus.isHeaderPacket(reader.bytes, reader.length)) continue
            hasAudio = true
            break
        }
        if (!hasAudio) {
            throw DemuxException.MalformedContainer("Ogg Opus 缺少音频包")
        }
        val dataStartOffset = reader.packetStartOffset
        val firstAudioPageOffset = reader.packetStartPageOffset
        val totalGranules = findLastOggGranule(source, serialNumber, firstAudioPageOffset)
            ?: throw DemuxException.MalformedContainer("Ogg Opus 缺少有效的末页 granule")
        val seekIndex = OggSeekIndex(
            source = source,
            serialNumber = serialNumber,
            firstAudioPageOffset = firstAudioPageOffset,
            sampleRate = OggOpus.SAMPLE_RATE,
            durationGranules = totalGranules,
        )
        val info = AudioStreamInfo(
            format = format,
            dataStartOffset = dataStartOffset,
            dataLengthBytes = source.size - dataStartOffset,
            durationUs = seekIndex.durationUs,
            encoderDelaySamples = format.preSkipSamples,
        )
        return OggOpusDemuxer(
            source = source,
            info = info,
            format = format,
            seekIndex = seekIndex,
            reader = reader,
            dataStartOffset = dataStartOffset,
            firstAudioPageOffset = firstAudioPageOffset,
        )
    }
}

/**
 * Ogg Opus 解复用：逐包交付原始 Opus 包，时间按 TOC 帧时长累计的 48 kHz 样本数换算。
 *
 * 重复出现的 OpusHead/OpusTags 包跳过且不推进时间线；定位落到页边界后跳过目标前的包，
 * 首包由打开阶段保留，避免重复读取。
 */
internal class OggOpusDemuxer(
    private val source: RandomAccessSource,
    override val info: AudioStreamInfo,
    private val format: OpusStreamFormat,
    override val seekIndex: OggSeekIndex,
    private val reader: OggPacketReader,
    private val dataStartOffset: Long,
    private val firstAudioPageOffset: Long,
) : AudioDemuxer {

    private var pendingPacket: Boolean = true
    private var currentGranule: Long = 0L
    private var skipTargetGranule: Long = -1L
    private var finished: Boolean = false

    override fun seek(timeUs: Long): SeekTarget {
        val resolution = seekIndex.resolveDetail(timeUs)
        val target = resolution.target
        pendingPacket = false
        finished = false
        if (!seekIndex.isSeekable) {
            reader.startAt(firstAudioPageOffset)
            currentGranule = 0L
            skipTargetGranule = -1L
            return target
        }
        if (target.byteOffset >= source.size) {
            finished = true
            currentGranule = resolution.startGranule
            skipTargetGranule = -1L
            return target
        }
        reader.startAt(target.byteOffset)
        currentGranule = resolution.startGranule
        val clampedUs = timeUs.coerceIn(0L, seekIndex.durationUs)
        skipTargetGranule = if (clampedUs <= 0L) -1L else granuleAtTime(clampedUs)
        return target
    }

    override fun read(packet: PacketBuffer): DemuxRead {
        val payload = packet.payload
        if (finished) return finish(payload)
        while (true) {
            val available = if (pendingPacket) {
                pendingPacket = false
                true
            } else {
                reader.next()
            }
            if (!available) return finish(payload)
            if (reader.packetStartOffset < dataStartOffset) continue
            if (OggOpus.isHeaderPacket(reader.bytes, reader.length)) continue

            val packetBytes = reader.length
            val samples = OggOpus.packetSamples(reader.bytes, packetBytes)
            val startGranule = currentGranule
            val endGranule = startGranule + samples
            currentGranule = endGranule
            if (skipTargetGranule >= 0L) {
                if (endGranule < skipTargetGranule) continue
                skipTargetGranule = -1L
            }
            require(payload.capacity() >= packetBytes) {
                "包缓冲容量 ${payload.capacity()} 不足容纳 Opus 包（$packetBytes 字节）"
            }
            payload.clear()
            payload.limit(packetBytes)
            payload.put(reader.bytes, 0, packetBytes)
            payload.flip()
            packet.timeUs = AudioTime.samplesToDurationUs(startGranule, format.sampleRate)
            packet.durationUs = AudioTime.samplesToDurationUs(endGranule, format.sampleRate) -
                packet.timeUs
            packet.isKeyframe = true
            return DemuxRead.Packet
        }
    }

    private fun granuleAtTime(timeUs: Long): Long {
        val maxScaledTimeUs = Long.MAX_VALUE / format.sampleRate
        return (timeUs.coerceAtMost(maxScaledTimeUs) * format.sampleRate) /
            AudioTime.MICROS_PER_SECOND
    }

    private fun finish(payload: java.nio.ByteBuffer): DemuxRead {
        finished = true
        payload.clear()
        payload.limit(0)
        return DemuxRead.EndOfStream
    }

    override fun close() {
        source.close()
    }
}
