package com.yichao.evilgodxu.data.music.playback.core

import com.yichao.evilgodxu.data.music.playback.PcmTrimmer
import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.utils.ignoreFailure
import kotlinx.coroutines.CoroutineScope
import java.nio.ByteBuffer

/** 一次拉取的进展 */
internal enum class PumpResult {
    /** 写出了一块或部分 PCM，可继续拉取 */
    PROGRESS,

    /** 输出端此刻写不进，保留余量待重试 */
    WOULD_BLOCK,

    /** 队列已播完，没有下一项 */
    ENDED,
}

/**
 * 核心输出端：AudioTrack 或独占输出由适配层实现。
 * [write] 非阻塞，按 [pcm] 当前 position 起写入并推进 position，返回接受的字节数（0 表示暂不可写）。
 * [gain] 为本块要施加的线性增益，由门控从已提交参数取来。
 */
internal interface PcmOutputSink {
    fun configure(sampleRate: Int, channelCount: Int, encoding: PcmEncoding)

    fun write(pcm: ByteBuffer, gain: Float): Int

    fun play()

    fun pause()

    fun flush()

    /** 已播放到的设备侧位置（微秒） */
    fun positionUs(): Long = 0L

    /** 本条数据已全部写入，输出端排空剩余缓冲后停轨 */
    fun markEndOfStream() = Unit

    /** 是否仍有已写出而未播出的数据 */
    fun hasPendingData(): Boolean = false

    fun close()
}

/** 一条已打开的条目：容器解复用器配好对应格式的解码器 */
internal class OpenedTrack(
    val demuxer: AudioDemuxer,
    val decoder: InProcessDecoder,
    val outputEncoding: PcmEncoding,
    val packetCapacity: Int,
) : AutoCloseable {
    override fun close() {
        try {
            decoder.close()
        } finally {
            demuxer.close()
        }
    }
}

/** 适配层按条目打开容器与解码器；打不开或结构损坏直接抛异常 */
internal fun interface TrackOpener {
    suspend fun open(entry: TimelineEntry): OpenedTrack
}

/**
 * 核心输出拉取循环（纯 Kotlin）：解复用器 → 解码器 → 裁首尾 → 带增益写出。
 *
 * 每次出块前都过 [PlaybackCore.outputGate]：闸门关闭时只等 [PlaybackCore.awaitOutput] 落定，
 * 绝不用上一项参数或满幅 1f 写块，因此自然接续的首个输出块就是新曲增益。
 * 条目播完（解复用器到流尾且尾裁滞留区已处理）时经 [PlaybackCore.advanceNaturally] 推进并重开下一条目。
 * 一次 [pump] 至多写出一帧的 PCM 或其一部分；阻塞与等待都在挂起点上，由引擎调度。
 */
internal class PlaybackPump(
    private val core: PlaybackCore,
    private val opener: TrackOpener,
    private val sink: PcmOutputSink,
    private val scope: CoroutineScope,
) : AutoCloseable {

    private var opened: OpenedTrack? = null
    private var renderedEntryKey: String? = null
    private var packetBuffer: PacketBuffer? = null
    private var trimmer: PcmTrimmer? = null
    private var packetBytes = ByteArray(0)
    private var pcmScratch: ByteBuffer = ByteBuffer.allocateDirect(0)
    private var pendingPcm: ByteBuffer? = null

    suspend fun pump(): PumpResult {
        while (true) {
            val entry = core.current ?: return PumpResult.ENDED
            val parameters = awaitParameters() ?: return PumpResult.ENDED
            if (renderedEntryKey != entry.entryKey) openEntry(entry)
            val track = opened!!
            val pending = pendingPcm
            if (pending != null && pending.hasRemaining()) {
                val accepted = sink.write(pending, parameters.linearGain)
                if (accepted <= 0) return PumpResult.WOULD_BLOCK
                if (!pending.hasRemaining()) pendingPcm = null
                return PumpResult.PROGRESS
            }
            pendingPcm = null
            when (track.demuxer.read(packetBuffer!!)) {
                DemuxRead.EndOfStream -> {
                    val tail = trimmer?.onEndOfStream()
                    if (tail != null && tail.hasRemaining()) {
                        pendingPcm = tail
                        continue
                    }
                    finishTrack()
                    if (core.advanceNaturally(scope) == null) return PumpResult.ENDED
                }

                DemuxRead.Packet -> {
                    val decoded = decodePacket(track) ?: continue
                    val trimmed = trimmer?.trim(decoded) ?: decoded
                    if (!trimmed.hasRemaining()) continue
                    pendingPcm = trimmed
                }
            }
        }
    }

    /** 关闭当前条目并释放输出，不关闭写出端 */
    override fun close() {
        finishTrack()
    }

    private suspend fun awaitParameters(): OutputParameters? = when (val gate = core.outputGate()) {
        is OutputGate.Ready -> gate.parameters
        OutputGate.NotPrepared -> core.awaitOutput(scope)
    }

    private suspend fun openEntry(entry: TimelineEntry) {
        finishTrack()
        val track = opener.open(entry)
        try {
            val decoder = track.decoder
            val channels = decoder.channelCount
            val encoding = track.outputEncoding
            sink.configure(decoder.outputSampleRate, channels, encoding)
            val info = track.demuxer.info
            trimmer = PcmTrimmer(
                frameSize = encoding.bytesPerSample * channels,
                encoderDelay = info.encoderDelaySamples,
                encoderPadding = info.encoderPaddingSamples,
            )
            packetBuffer = PacketBuffer(ByteBuffer.allocate(track.packetCapacity))
            opened = track
            renderedEntryKey = entry.entryKey
        } catch (failure: Throwable) {
            ignoreFailure { track.close() }
            throw failure
        }
    }

    private fun finishTrack() {
        opened?.let { track -> ignoreFailure { track.close() } }
        opened = null
        renderedEntryKey = null
        packetBuffer = null
        trimmer = null
        pendingPcm = null
    }

    /** 解一包并把 PCM 写进复用缓冲；解码不出样本返回 null */
    private fun decodePacket(track: OpenedTrack): ByteBuffer? {
        val payload = checkNotNull(packetBuffer).payload
        val length = payload.remaining()
        if (length <= 0) return null
        if (packetBytes.size < length) packetBytes = ByteArray(length)
        payload.get(packetBytes, 0, length)
        val decoder = track.decoder
        decoder.decode(packetBytes, length)
        val byteCount = decoder.frameByteCount(track.outputEncoding)
        if (byteCount <= 0) return null
        val target = scratchFor(byteCount)
        val written = decoder.writePcm(target, track.outputEncoding)
        if (written <= 0) return null
        target.position(0)
        target.limit(written)
        return target
    }

    private fun scratchFor(size: Int): ByteBuffer {
        val current = pcmScratch
        if (current.capacity() >= size) {
            current.clear()
            return current
        }
        return ByteBuffer.allocateDirect(size).also { pcmScratch = it }
    }
}