package com.yichao.evilgodxu.data.music.playback.core

import com.yichao.evilgodxu.data.music.playback.PcmTrimmer
import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.pipeline.OutputSinkRouter
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.DemuxException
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

    /** 曲末暂停：当前条目已播完但不推进，等待外部指令 */
    HELD_AT_ITEM_END,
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

/**
 * 可在播放中换路的输出端：独占开关或设备状态变化时由引擎线程调用 [refreshRoute]，
 * 用上次配置把输出换到当前应走的路，返回是否真的换了路。
 * 换路后新输出位置从零开始，是否重新定位由调用方决定。
 */
internal interface ReroutableOutputSink : PcmOutputSink {
    fun refreshRoute(): Boolean

    /**
     * 接管设备：在同一趟里先停住当前输出、执行 [claim] 取设备，再改走应走的路，返回是否真的换了路。
     * 当前输出须在取设备前停住：取设备会解绑内核驱动，仍在播的平台轨道会被系统改道到别的输出继续出声。
     * 默认实现只负责取设备与刷新路由，可换路的实现应覆写停住旧输出的部分。
     */
    fun takeover(claim: () -> Unit): Boolean {
        claim()
        return refreshRoute()
    }
}

/**
 * 一条已打开的条目：容器解复用器配好对应格式的解码器。
 * [decoderFactory] 供 seek 后重建解码器；未装配工厂的实现视为解码器无状态，直接沿用。
 */
internal class OpenedTrack(
    val demuxer: AudioDemuxer,
    decoder: InProcessDecoder,
    outputEncoding: PcmEncoding,
    val packetCapacity: Int,
    private val decoderFactory: (() -> DecoderAssembly?)? = null,
) : AutoCloseable {

    var decoder: InProcessDecoder = decoder
        private set

    var outputEncoding: PcmEncoding = outputEncoding
        private set

    /** 重建解码器以清空定位后的解码状态；新解码器装配失败抛容器不支持 */
    fun reopenDecoder() {
        val factory = decoderFactory ?: return
        val assembly = factory()
            ?: throw DemuxException.UnsupportedContainer("定位后无法重建解码器")
        val previous = decoder
        decoder = assembly.decoder
        outputEncoding = assembly.outputEncoding
        ignoreFailure { previous.close() }
    }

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

/** 当前打开条目的解码与流规格快照：位置映射、信息面板与界面时长都从此取数 */
internal data class OpenedTrackSnapshot(
    val entryKey: String,
    val info: AudioStreamInfo,
    val outputSampleRate: Int,
    val channelCount: Int,
    val outputEncoding: PcmEncoding,
    val decoderName: String,
) {
    val format: AudioStreamFormat get() = info.format
}

/**
 * 核心输出拉取循环（纯 Kotlin）：解复用器 → 解码器 → 裁首尾 → 带增益写出。
 *
 * 每次出块前都过 [PlaybackCore.outputGate]：闸门关闭时只等 [PlaybackCore.awaitOutput] 落定，
 * 绝不用上一项参数或满幅 1f 写块，因此自然接续的首个输出块就是新曲增益。
 * 条目播完（解复用器到流尾或到达片段终点，且尾裁滞留区已处理）时经 [PlaybackCore.advanceNaturally]
 * 推进并重开下一条目。[TimelineEntry.clipStartMs]/[TimelineEntry.clipEndMs] 限定播放窗口：
 * 起点非零时先定位并丢弃终点不晚于起点的包，终点由包起点判定。
 * 定位经 [seekTo]：冲刷写出端、定位解复用器、重建解码器并重置裁剪，落点前多余的包读后丢弃。
 * 一次 [pump] 至多写出一帧的 PCM 或其一部分；阻塞与等待都在挂起点上，由引擎调度。
 */
internal class PlaybackPump(
    private val core: PlaybackCore,
    private val opener: TrackOpener,
    private val sink: PcmOutputSink,
    private val scope: CoroutineScope,
    /** 写出增益的额外倍率（片段淡入淡出等），按块读取，与已提交参数相乘后交给写出端 */
    private val gainScale: () -> Float = { 1f },
    /** 条目打开/关闭时回报当前解码与流规格，关闭回报 null */
    private val onTrackOpened: (OpenedTrackSnapshot?) -> Unit = {},
) : AutoCloseable {

    private var opened: OpenedTrack? = null
    private var renderedEntryKey: String? = null
    private var packetBuffer: PacketBuffer? = null
    private var trimmer: PcmTrimmer? = null
    private var packetBytes = ByteArray(0)
    private var pcmScratch: ByteBuffer = ByteBuffer.allocateDirect(0)
    private var pendingPcm: ByteBuffer? = null
    /** 曲末暂停开关：打开时当前条目播完只关闭条目并返回 [PumpResult.HELD_AT_ITEM_END]，不推进时间线 */
    var holdAtItemEnd: Boolean = false

    /** 当前条目的播放窗口 */
    private var clip: PlayClip? = null

    /** 定位或片段起点后：结束时间不晚于它的包直接丢弃，首个跨越它的包解除 */
    private var skipUntilUs: Long? = null

    /** 写出端当前生效的解码输出规格，解码器重建后据此决定是否重配 */
    private var sinkSpec: SinkSpec? = null

    suspend fun pump(): PumpResult {
        while (true) {
            val entry = core.current ?: return PumpResult.ENDED
            val parameters = awaitParameters() ?: return PumpResult.ENDED
            if (renderedEntryKey != entry.entryKey) {
                finishTrack()
                (sink as? OutputSinkRouter)?.dropPendingOutput()
                openEntry(entry)
            }
            val track = opened!!
            val pending = pendingPcm
            if (pending != null && pending.hasRemaining()) {
                val gain = parameters.linearGain * gainScale().coerceIn(0f, 1f)
                val accepted = sink.write(pending, gain)
                if (accepted <= 0) return PumpResult.WOULD_BLOCK
                if (!pending.hasRemaining()) pendingPcm = null
                return PumpResult.PROGRESS
            }
            pendingPcm = null
            when (track.demuxer.read(packetBuffer!!)) {
                DemuxRead.EndOfStream -> {
                    finishEntry()?.let { return it }
                }

                DemuxRead.Packet -> {
                    val packet = packetBuffer!!
                    val window = clip ?: playClipOf(entry)
                    // 片段终点：起点已到窗口之外的包不再解码，按条目播完处理
                    if (window.endUs != null && packet.timeUs >= window.endUs) {
                        finishEntry()?.let { return it }
                        continue
                    }
                    val skipUntil = skipUntilUs
                    if (skipUntil != null) {
                        if (packet.timeUs + packet.durationUs <= skipUntil) continue
                        skipUntilUs = null
                    }
                    val decoded = decodePacket(track) ?: continue
                    val trimmed = trimmer?.trim(decoded) ?: decoded
                    if (!trimmed.hasRemaining()) continue
                    pendingPcm = trimmed
                }
            }
        }
    }

    /**
     * 定位到当前条目播放窗口内的 [positionUs]（相对片段起点，微秒），钳制在窗口范围内。
     * 冲刷写出端、解复用器定位、重建解码器并重置裁剪；落点前多余的包在后续拉取时丢弃。
     * 没有当前条目或参数无法落定时返回 false。
     */
    suspend fun seekTo(positionUs: Long): Boolean {
        val entry = core.current ?: return false
        awaitParameters() ?: return false
        if (renderedEntryKey != entry.entryKey) openEntry(entry)
        val track = opened ?: return false
        val window = clip ?: playClipOf(entry)
        val absolute = window.startUs + positionUs.coerceAtLeast(0L)
        val target = window.endUs?.let { minOf(absolute, it) } ?: absolute

        val router = sink as? OutputSinkRouter
        if (router != null) router.dropPendingOutput() else sink.flush()
        pendingPcm = null
        track.demuxer.seek(target)
        val before = sinkSpecOf(track)
        track.reopenDecoder()
        trimmer = trimmerFor(track)
        val after = sinkSpecOf(track)
        if (after != before) {
            sink.configure(after.sampleRate, after.channelCount, after.encoding)
        }
        router?.setTrackFade(gainScale().coerceIn(0f, 1f))
        sinkSpec = after
        skipUntilUs = target
        return true
    }

    /** 关闭当前条目并释放输出，不关闭写出端 */
    override fun close() {
        finishTrack()
    }

    /** 条目播完：交出裁剪滞留区，没有余量才关闭条目并推进时间线；返回 null 表示仍有内容可拉取 */
    private suspend fun finishEntry(): PumpResult? {
        val tail = trimmer?.onEndOfStream()
        if (tail != null && tail.hasRemaining()) {
            pendingPcm = tail
            return null
        }
        finishTrack()
        if (holdAtItemEnd) return PumpResult.HELD_AT_ITEM_END
        return if (core.advanceNaturally(scope) != null) null else PumpResult.ENDED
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
            val encoding = track.outputEncoding
            sink.configure(decoder.outputSampleRate, decoder.channelCount, encoding)
        (sink as? OutputSinkRouter)?.setTrackFade(gainScale().coerceIn(0f, 1f))
            sinkSpec = sinkSpecOf(track)
            trimmer = trimmerFor(track)
            packetBuffer = PacketBuffer(ByteBuffer.allocate(track.packetCapacity))
            opened = track
            renderedEntryKey = entry.entryKey
            onTrackOpened(
                OpenedTrackSnapshot(
                    entryKey = entry.entryKey,
                    info = track.demuxer.info,
                    outputSampleRate = decoder.outputSampleRate,
                    channelCount = decoder.channelCount,
                    outputEncoding = encoding,
                    decoderName = decoder.decoderName,
                )
            )
            val window = playClipOf(entry)
            clip = window
            if (window.startUs > 0L) {
                track.demuxer.seek(window.startUs)
                skipUntilUs = window.startUs
            }
        } catch (failure: Throwable) {
            ignoreFailure { track.close() }
            throw failure
        }
    }

    private fun finishTrack() {
        val hadTrack = renderedEntryKey != null
        opened?.let { track -> ignoreFailure { track.close() } }
        if (hadTrack) onTrackOpened(null)
        opened = null
        renderedEntryKey = null
        packetBuffer = null
        trimmer = null
        pendingPcm = null
        clip = null
        skipUntilUs = null
        sinkSpec = null
    }

    private fun trimmerFor(track: OpenedTrack): PcmTrimmer {
        val info = track.demuxer.info
        return PcmTrimmer(
            frameSize = track.outputEncoding.bytesPerSample * track.decoder.channelCount,
            encoderDelay = info.encoderDelaySamples,
            encoderPadding = info.encoderPaddingSamples,
        )
    }

    private fun sinkSpecOf(track: OpenedTrack): SinkSpec = SinkSpec(
        sampleRate = track.decoder.outputSampleRate,
        channelCount = track.decoder.channelCount,
        encoding = track.outputEncoding,
    )

    /** 解一包并把 PCM 写进复用缓冲；解码不出样本返回 null */
    private fun decodePacket(track: OpenedTrack): ByteBuffer? {
        val payload = checkNotNull(packetBuffer).payload
        val length = payload.remaining()
        if (length <= 0) return null
        if (packetBytes.size < length) packetBytes = ByteArray(length)
        payload.get(packetBytes, 0, length)
        val decoder = track.decoder
        val encoding = track.outputEncoding
        decoder.decode(packetBytes, length)
        val byteCount = decoder.frameByteCount(encoding)
        if (byteCount <= 0) return null
        val target = scratchFor(byteCount)
        val written = decoder.writePcm(target, encoding)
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

    private data class PlayClip(
        val startUs: Long,
        val endUs: Long?,
    )

    private data class SinkSpec(
        val sampleRate: Int,
        val channelCount: Int,
        val encoding: PcmEncoding,
    )

    private companion object {
        fun playClipOf(entry: TimelineEntry): PlayClip {
            val startUs = (entry.clipStartMs ?: 0L).coerceAtLeast(0L) * 1_000L
            val endUs = entry.clipEndMs?.let { maxOf(it * 1_000L, startUs) }
            return PlayClip(startUs, endUs)
        }
    }
}