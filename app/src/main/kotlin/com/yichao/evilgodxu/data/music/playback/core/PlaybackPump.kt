package com.yichao.evilgodxu.data.music.playback.core

import com.yichao.evilgodxu.data.music.playback.pcm.PcmTrimmer
import com.yichao.evilgodxu.data.music.playback.automix.AutoMixPairAnalysis
import com.yichao.evilgodxu.data.music.playback.automix.AutoMixPlan
import com.yichao.evilgodxu.data.music.playback.automix.AutoMixPlanner
import com.yichao.evilgodxu.data.music.playback.automix.AutoMixRenderSession
import com.yichao.evilgodxu.data.music.playback.automix.AutoMixMode
import com.yichao.evilgodxu.data.music.playback.automix.AutoMixSupport
import com.yichao.evilgodxu.data.music.playback.automix.FloatFrameSource
import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamInfo
import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.pipeline.OutputSinkRouter
import com.yichao.evilgodxu.data.music.playback.pipeline.PcmGainPacker
import com.yichao.evilgodxu.log.CrashLogManager
import com.yichao.evilgodxu.utils.ignoreFailure
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope

/** 一次拉取的进展 */
internal enum class PumpResult {
    /** 写出了一块或部分 PCM，可继续拉取 */
    PROGRESS,

    /** 输出端此刻写不进，保留余量待重试 */
    WOULD_BLOCK,

    /** 队列已播完，没有下一项 */
    ENDED,

    /** 曲末暂停：当前条目播完但不推进，等待外部指令 */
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

    /**
     * 在正在出声的缓冲上启动淡出，返回需要等待的毫秒数；0 表示当前不能渐变（独占或尚未出声）。
     * 调用后输出继续出声，等待斜坡走完再由调用方停轨或冲刷。
     */
    fun beginFadeOut(durationMs: Int): Int = 0

    /** 在尚未出声的输出上武装一次淡入；正在出声时不打断，无输出时留给建轨后的下一次武装 */
    fun armFadeIn(durationMs: Int) = Unit

    /** 清掉残余渐变并立即恢复常音量 */
    fun clearFade() = Unit

    /** 已播放到的设备侧位置（微秒） */
    fun positionUs(): Long = 0L

    /** 已交给 sink 但尚未被 AudioTrack 消费完的帧数；默认 0 供简单实现与测试使用 */
    fun bufferedFrames(): Long = 0L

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
 * 条目播完（解复用器到流尾，且尾裁滞留区已处理）时经 [PlaybackCore.advanceNaturally]
 * 推进并重开下一条目。
 * 定位经 [seekTo]：冲刷写出端、定位解复用器、重建解码器并重置裁剪，落点前多余的包读后丢弃。
 * 一次 [pump] 至多写出一帧的 PCM 或其一部分；阻塞与等待都在挂起点上，由引擎调度。
 *
 * 自动过渡开启且条件满足时，在 A 尾段与 B 头段之间开一条不触碰写出端配置的临时 B lane 做双路重叠混音；
 * 重叠完成交接时 B lane 直接接管主 lane，不重配也不冲刷写出端，保持音频时钟与缓冲连续。
 */
internal class PlaybackPump(
    private val core: PlaybackCore,
    private val opener: TrackOpener,
    private val sink: PcmOutputSink,
    private val scope: CoroutineScope,
    /** 条目打开/关闭时回报当前解码与流规格，关闭回报 null */
    private val onTrackOpened: (OpenedTrackSnapshot?) -> Unit = {},
    /** 新曲起播前的淡入时长（毫秒），0 表示关闭 */
    private val fadeInDurationMs: () -> Int = { 0 },
    /** 自动过渡能力包；为 null 时泵保持原有单轨自然接续行为 */
    private val autoMixSupport: AutoMixSupport? = null,
    /** 引擎当前位置基准（微秒），用于估算 A 已播位置决定何时进入重叠 */
    private val positionBaseUsProvider: () -> Long = { 0L },
    /** 双路重叠开始或结束时通知（含交接完成、中止、异常与停止），供音频信息条切换混音态 */
    private val onAutoMixActiveChanged: (Boolean) -> Unit = {},
    /** 仅供界面预览的 incoming 条目：不改变时间线与音频路径，交接后由正式 NATURAL 事件接管 */
    private val onAutoMixPreviewChanged: (TimelineEntry?) -> Unit = {},
    /** 播放头接近混音切点前的提前提示开关（早于重叠实际建立约 1-2s），不改变重叠起止回调 */
    private val onAutoMixHintChanged: (Boolean) -> Unit = {},
) : AutoCloseable {

    private var mainLane: Lane? = null
    private var renderedEntryKey: String? = null

    /** 写出端当前生效的解码输出规格，解码器重建后据此决定是否重配 */
    private var sinkSpec: SinkSpec? = null

    @Volatile
    private var overlap: OverlapState? = null
    private var pendingPositionBaseUs: Long? = null
    private var plannedPairKey: String? = null
    private var cachedPlan: AutoMixPlan? = null
    private var rejectedPairKey: String? = null
    // 无可重叠过渡的对子：记下当前对与是否已为其启动尾部淡出
    private var rejectedFadePairKey: String? = null
    private var rejectedFadeApplied = false
    private val pcmToFloatPacker = PcmGainPacker()

    /** 曲末暂停开关：打开时当前条目播完只关闭条目并返回 [PumpResult.HELD_AT_ITEM_END]，不推进时间线 */
    var holdAtItemEnd: Boolean = false

    suspend fun pump(): PumpResult {
        while (true) {
            val entry = core.current ?: return PumpResult.ENDED
            val parameters = awaitParameters() ?: return PumpResult.ENDED

            val active = overlap
            if (active != null) {
                if (entry.entryKey != active.aEntry.entryKey) {
                    // 重叠期间用户手动切到了别的条目：放弃过渡，交回常规换曲路径
                    abortOverlap()
                    continue
                }
                return stepOverlap(active)
            }

            if (renderedEntryKey != entry.entryKey) {
                finishTrack()
                (sink as? OutputSinkRouter)?.dropPendingOutput()
                openEntry(entry)
            }
            val lane = mainLane ?: return PumpResult.ENDED
            val pending = lane.pendingPcm
            if (pending != null && pending.hasRemaining()) {
                val accepted = sink.write(pending, parameters.linearGain)
                if (accepted <= 0) return PumpResult.WOULD_BLOCK
                if (!pending.hasRemaining()) lane.pendingPcm = null
                return PumpResult.PROGRESS
            }
            lane.pendingPcm = null

            if (tryAutoMix(entry, lane, parameters.linearGain)) continue

            when (fillLaneOnce(lane)) {
                LaneStep.DATA, LaneStep.SKIP -> Unit
                LaneStep.EOF -> {
                    finishTrack()
                    if (holdAtItemEnd) return PumpResult.HELD_AT_ITEM_END
                    if (core.advanceNaturally(scope) != null) continue
                    return PumpResult.ENDED
                }
            }
        }
    }

    /**
     * 定位到 [positionUs]（微秒）。冲刷写出端、解复用器定位、重建解码器并重置裁剪；
     * 落点前多余的包在后续拉取时丢弃。
     * 没有当前条目或参数无法落定时返回 false。
     */
    suspend fun seekTo(positionUs: Long): Boolean {
        abortOverlap()
        val entry = core.current ?: return false
        awaitParameters() ?: return false
        if (renderedEntryKey != entry.entryKey) openEntry(entry)
        val lane = mainLane ?: return false
        val target = positionUs.coerceAtLeast(0L)

        val router = sink as? OutputSinkRouter
        if (router != null) router.dropPendingOutput() else sink.flush()
        seekLane(lane, target)
        val after = sinkSpecOf(lane)
        if (after != sinkSpec) {
            sink.configure(after.sampleRate, after.channelCount, after.encoding)
        }
        sinkSpec = after
        return true
    }

    /** 换路或外部接管前中止未完成的重叠；关闭临时 B 路，A 主路保持不动由后续换路流程冲刷 */
    fun abortOverlap() {
        updateAutoMixHint(false)
        val active = overlap ?: return
        setOverlapState(null)
        onAutoMixPreviewChanged(null)
        ignoreFailure { active.laneB.track.close() }
    }

    private var autoMixHintActive = false

    private fun updateAutoMixHint(active: Boolean) {
        if (autoMixHintActive == active) return
        autoMixHintActive = active
        onAutoMixHintChanged(active)
    }

    private fun setOverlapState(state: OverlapState?) {
        val wasActive = overlap != null
        overlap = state
        val isActive = state != null
        if (!isActive) updateAutoMixHint(false)
        if (wasActive != isActive) onAutoMixActiveChanged(isActive)
    }

    /**
     * 混音期间 B 在当前播放头处的源位置（毫秒），只读供歌词预览同步；
     * 接缝前 B 尚未被听到时停在 incoming 起点，不触碰引擎当前项与位置基准。
     */
    fun overlapPreviewPositionMs(): Long? {
        val active = overlap ?: return null
        val heardAUs = positionBaseUsProvider() + sink.positionUs()
        val elapsedUs = heardAUs - active.plan.outgoingStartUs
        val outputFrames = (elapsedUs * active.sampleRate / 1_000_000L).coerceAtLeast(0L)
        val bPositionUs = active.plan.incomingStartUs + active.plan.bSourceAdvanceUsAt(
            outputFrames,
            active.sampleRate,
            active.plan.overlapDurationUs,
        )
        return (bPositionUs.coerceAtLeast(0L)) / 1_000L
    }

    /** 引擎在每次 pump 返回后取走交接/回退产生的位置基准修正量 */
    fun consumePositionBaseOverrideUs(): Long? {
        val value = pendingPositionBaseUs
        pendingPositionBaseUs = null
        return value
    }

    /** 关闭当前条目并释放输出，不关闭写出端 */
    override fun close() {
        abortOverlap()
        finishTrack()
    }

    private fun finishTrack() {
        val hadTrack = renderedEntryKey != null
        mainLane?.let { lane -> ignoreFailure { lane.track.close() } }
        if (hadTrack) onTrackOpened(null)
        mainLane = null
        renderedEntryKey = null
        sinkSpec = null
    }

    private suspend fun awaitParameters(): OutputParameters? = when (val gate = core.outputGate()) {
        is OutputGate.Ready -> gate.parameters
        OutputGate.NotPrepared -> core.awaitOutput(scope)
    }

    private suspend fun openEntry(entry: TimelineEntry) {
        updateAutoMixHint(false)
        finishTrack()
        finishTrack()
        val track = opener.open(entry)
        try {
            val decoder = track.decoder
            val encoding = track.outputEncoding
            sink.configure(decoder.outputSampleRate, decoder.channelCount, encoding)
            val fadeMs = fadeInDurationMs()
            if (fadeMs > 0) sink.armFadeIn(fadeMs)
            val lane = newLane(track, entry.entryKey, encoding)
            sinkSpec = sinkSpecOf(lane)
            mainLane = lane
            renderedEntryKey = entry.entryKey
            onTrackOpened(snapshotOf(lane))
        } catch (failure: Throwable) {
            ignoreFailure { track.close() }
            throw failure
        }
    }

    private fun newLane(track: OpenedTrack, entryKey: String, pcmEncoding: PcmEncoding): Lane = Lane(
        track = track,
        entryKey = entryKey,
        pcmEncoding = pcmEncoding,
        packetBuffer = PacketBuffer(ByteBuffer.allocate(track.packetCapacity)),
        trimmer = trimmerFor(track, pcmEncoding),
    )

    private fun seekLane(lane: Lane, targetUs: Long) {
        val target = targetUs.coerceAtLeast(0L)
        lane.track.demuxer.seek(target)
        lane.track.reopenDecoder()
        lane.trimmer = trimmerFor(lane.track, lane.pcmEncoding)
        lane.pendingPcm = null
        lane.skipUntilUs = target
    }

    private fun trimmerFor(track: OpenedTrack, pcmEncoding: PcmEncoding): PcmTrimmer {
        val info = track.demuxer.info
        return PcmTrimmer(
            pcmEncoding.bytesPerSample * track.decoder.channelCount,
            info.encoderDelaySamples,
            info.encoderPaddingSamples,
        )
    }

    private fun sinkSpecOf(lane: Lane): SinkSpec = SinkSpec(
        sampleRate = lane.track.decoder.outputSampleRate,
        channelCount = lane.track.decoder.channelCount,
        encoding = lane.pcmEncoding,
    )

    private fun snapshotOf(lane: Lane): OpenedTrackSnapshot = OpenedTrackSnapshot(
        entryKey = lane.entryKey,
        info = lane.track.demuxer.info,
        outputSampleRate = lane.track.decoder.outputSampleRate,
        channelCount = lane.track.decoder.channelCount,
        outputEncoding = lane.pcmEncoding,
        decoderName = lane.track.decoder.decoderName,
    )

    /** 从解复用器读一包并填进 [lane] 的待写 PCM；[LaneStep.SKIP] 表示该包丢弃或未产出可写样本 */
    private fun fillLaneOnce(lane: Lane): LaneStep {
        return when (lane.track.demuxer.read(lane.packetBuffer)) {
            DemuxRead.EndOfStream -> {
                val tail = lane.trimmer.onEndOfStream()
                if (tail != null && tail.hasRemaining()) {
                    lane.pendingPcm = tail
                    LaneStep.DATA
                } else {
                    LaneStep.EOF
                }
            }

            DemuxRead.Packet -> {
                val packet = lane.packetBuffer
                val packetTimeUs = packet.timeUs
                val skipUntil = lane.skipUntilUs
                if (skipUntil != null) {
                    if (packetTimeUs + packet.durationUs <= skipUntil) return LaneStep.SKIP
                    lane.skipUntilUs = null
                }
                val track = lane.track
                val encoding = lane.pcmEncoding
                val payload = packet.payload
                val length = payload.remaining()
                if (length <= 0) return LaneStep.SKIP
                if (lane.packetBytes.size < length) lane.packetBytes = ByteArray(length)
                payload.get(lane.packetBytes, 0, length)
                val decoder = track.decoder
                decoder.decode(lane.packetBytes, length)
                val byteCount = decoder.frameByteCount(encoding)
                if (byteCount <= 0) return LaneStep.SKIP
                val target = lane.pcmScratch.let { current ->
                    if (current.capacity() >= byteCount) {
                        current.clear()
                        current
                    } else {
                        ByteBuffer.allocateDirect(byteCount).also { lane.pcmScratch = it }
                    }
                }
                val written = decoder.writePcm(target, encoding)
                if (written <= 0) return LaneStep.SKIP
                target.position(0)
                target.limit(written)
                val trimmed = lane.trimmer.trim(target)
                if (!trimmed.hasRemaining()) return LaneStep.SKIP

                lane.pendingPcm = trimmed
                LaneStep.DATA
            }
        }
    }

    /** 把 lane 解码流适配成混音器的 Float 帧源：内部循环拼满或到 EOF，绝不把单包小块误判成 EOF */
    private fun laneSource(lane: Lane): FloatFrameSource = FloatFrameSource { out, maxFrames ->
        var written = 0
        val channels = lane.track.decoder.channelCount
        val frameBytes = lane.pcmEncoding.bytesPerSample * channels
        while (written < maxFrames) {
            val pending = lane.pendingPcm
            if (pending != null && pending.hasRemaining()) {
                val take = min(pending.remaining() / frameBytes, maxFrames - written)
                val bytes = take * frameBytes
                val slice = pending.duplicate()
                slice.limit(slice.position() + bytes)
                val packed = pcmToFloatPacker.pack(slice, lane.pcmEncoding, PcmEncoding.FLOAT, channels, 1f)
                    .order(ByteOrder.LITTLE_ENDIAN)
                for (i in 0 until take * channels) {
                    out[written * channels + i] = packed.getFloat(i * 4)
                }
                pending.position(pending.position() + bytes)
                if (!pending.hasRemaining()) lane.pendingPcm = null
                written += take
            } else {
                lane.pendingPcm = null
                when (fillLaneOnce(lane)) {
                    LaneStep.DATA, LaneStep.SKIP -> Unit
                    LaneStep.EOF -> break
                }
            }
        }
        written
    }

    // ---- 自动过渡 ----

    private fun autoMixAllowed(support: AutoMixSupport): Boolean =
        support.enabled() &&
            support.contextAllowed() &&
            support.routeAllowed() &&
            !holdAtItemEnd &&
            core.repeatMode != TimelineRepeatMode.ONE

    /**
     * 在 A 尾段临近时请求预分析、一次性生成并缓存过渡方案，并在进入切点时开启重叠。
     * 返回非 null 表示已开启重叠且已产出一轮泵动作。
     */
    private suspend fun tryAutoMix(
        entry: TimelineEntry,
        laneA: Lane,
        aGain: Float,
    ): Boolean {
        val support = autoMixSupport ?: return false
        if (!autoMixAllowed(support)) return false
        val advance = core.timeline.naturalAdvance() as? NaturalAdvance.To ?: return false
        val bEntry = core.timeline.entries.getOrNull(advance.index) ?: return false
        if (bEntry.entryKey == entry.entryKey || !support.pairAllowed(entry, bEntry)) return false
        val pairKey = "${entry.entryKey}>${bEntry.entryKey}"
        if (rejectedPairKey == pairKey) {
            // 该对无法重叠：临近曲末时让 A 尾部淡出，避免直接硬切
            fadeRejectedTail(laneA, pairKey)
            return false
        }

        val durationAUs = laneA.track.demuxer.info.durationUs ?: return false
        val sampleRate = laneA.track.decoder.outputSampleRate
        if (sampleRate <= 0) return false
        val sinkEndAUs = positionBaseUsProvider() + sink.positionUs() +
            sink.bufferedFrames() * 1_000_000L / sampleRate
        if (durationAUs - sinkEndAUs > PREANALYZE_LEAD_US) return false

        support.analyzer.request(entry, bEntry, durationAUs, true)
        val analysis = support.analyzer.peek(entry, bEntry) ?: return false
        // 输出规格不一致的对子无法共用输出流重叠：提前拒绝，不点亮混音提示，改走尾部淡出
        if (!analysis.overlapSupported) {
            rejectedPairKey = pairKey
            updateAutoMixHint(false)
            CrashLogManager.logException("AutoMix", "跳过 $pairKey：${analysis.overlapUnsupportedReason}")
            fadeRejectedTail(laneA, pairKey)
            return false
        }
        if (plannedPairKey != pairKey ||
            sinkEndAUs > (cachedPlan?.outgoingStartUs ?: 0L) + MISSED_START_TOLERANCE_US
        ) {
            val computed = try {
                AutoMixPlanner.plan(
                    outgoing = analysis.outgoingTail,
                    incoming = analysis.incomingHead,
                    outgoingDurationUs = durationAUs,
                    incomingDurationUs = analysis.incomingDurationUs,
                    // 用提前窗口基准而不是随缓冲抖动的当前点，保证同一对曲目的切点与重叠长度计算一次即稳定
                    currentPositionUs = minOf(
                        positionBaseUsProvider() + sink.positionUs(),
                        durationAUs - PLAN_ANCHOR_MARGIN_US,
                    ),
                )
            } catch (_: Throwable) {
                null
            }
            plannedPairKey = pairKey
            cachedPlan = computed
            if (computed == null) {
                rejectedPairKey = pairKey
                return false
            }
        }
        val plan = cachedPlan ?: run {
            updateAutoMixHint(false)
            return false
        }
        // 提示按设备播放头到切点的距离提前点亮，而非等 PCM 排入缓冲才提示
        val heardDistanceUs = plan.outgoingStartUs - (positionBaseUsProvider() + sink.positionUs())
        updateAutoMixHint(
            heardDistanceUs <= AUTO_MIX_HINT_LEAD_US &&
                heardDistanceUs > -MISSED_START_TOLERANCE_US,
        )
        val distanceUs = plan.outgoingStartUs - sinkEndAUs
        if (distanceUs > START_TOLERANCE_US || distanceUs < -MISSED_START_TOLERANCE_US) return false

        // 接缝必须落在 sink 未播缓冲末尾：既不与已入队音频重叠，也不留空档；偏差过大说明缓冲异常，直接放弃本对过渡
        val seamAUs = sinkEndAUs
        if (kotlin.math.abs(plan.outgoingStartUs - seamAUs) > MAX_SEAM_DRIFT_US) {
            rejectPair(pairKey, "接缝偏差过大（${(plan.outgoingStartUs - seamAUs) / 1_000}ms）")
            return false
        }
        // 写出端按包推进，接缝常与规划起点差几十毫秒；不能把 A 起点硬改成接缝了事，
        // 而是把计划重定位到接缝并同步平移 B 起点，让两曲的音乐锚点在输出时间轴上仍然重合
        val seamPlan = plan.realignedToSeam(seamAUs)
        if (seamPlan.incomingStartUs + seamPlan.overlapDurationUs > analysis.incomingDurationUs - 100_000L) {
            rejectPair(pairKey, "重叠越出下一曲时长")
            return false
        }
        val aTailContentEndUs = durationAUs - analysis.outgoingTail.trailingSilenceUs.coerceAtLeast(0L)
        // CROSSFADE / EQ_CROSSFADE 由渲染器在 A 播到 EOF 后补零直至会话结束，长度固定且由规划器限定；
        // 只有 BEAT_MATCH 依赖 A 的节拍网格延续，需要按 A 尾段实际内容截断
        val effectiveOverlapUs = if (seamPlan.mode == AutoMixMode.BEAT_MATCH) {
            minOf(seamPlan.overlapDurationUs, aTailContentEndUs - seamAUs)
        } else {
            seamPlan.overlapDurationUs
        }
        val minOverlapUs = if (seamPlan.mode == AutoMixMode.BEAT_MATCH) {
            AutoMixPlanner.MIN_FADE_DURATION_US
        } else {
            AutoMixPlanner.FALLBACK_MIN_OVERLAP_US
        }
        if (effectiveOverlapUs < minOverlapUs) {
            rejectPair(pairKey, "可用重叠不足（${effectiveOverlapUs / 1_000}ms < ${minOverlapUs / 1_000}ms）")
            return false
        }
        val adjustedPlan = seamPlan.copy(
            overlapDurationUs = effectiveOverlapUs,
        )
        return startOverlap(entry, laneA, bEntry, adjustedPlan, analysis, aGain, seamAUs, durationAUs)
    }

    /** 记录并拒绝当前对子，供诊断定位无法衔接的原因 */
    private fun rejectPair(pairKey: String, reason: String) {
        rejectedPairKey = pairKey
        updateAutoMixHint(false)
        CrashLogManager.logException("AutoMix", "跳过 $pairKey：$reason")
    }

    /**
     * 无可重叠过渡的对子在曲末补一段淡出：临近文件末尾按剩余时长启动线性淡出，
     * 下一曲仍按常规开轨淡入，避免尾末直接硬切或长时间没有衔接。
     */
    private fun fadeRejectedTail(lane: Lane, pairKey: String) {
        val sampleRate = lane.track.decoder.outputSampleRate
        val durationUs = lane.track.demuxer.info.durationUs ?: return
        if (sampleRate <= 0 || durationUs <= 0L) return
        val sinkEndUs = positionBaseUsProvider() + sink.positionUs() +
            sink.bufferedFrames() * 1_000_000L / sampleRate
        val remainingUs = durationUs - sinkEndUs
        if (rejectedFadePairKey != pairKey) {
            rejectedFadePairKey = pairKey
            rejectedFadeApplied = false
        }
        if (remainingUs > REJECTED_FADE_TRIGGER_US) {
            rejectedFadeApplied = false
            return
        }
        if (remainingUs <= 0L || rejectedFadeApplied) return
        rejectedFadeApplied = true
        val fadeMs = (remainingUs / 1_000L).coerceIn(REJECTED_FADE_MIN_MS.toLong(), REJECTED_FADE_MAX_MS.toLong()).toInt()
        sink.beginFadeOut(fadeMs)
    }

    private suspend fun startOverlap(
        aEntry: TimelineEntry,
        laneA: Lane,
        bEntry: TimelineEntry,
        plan: AutoMixPlan,
        analysis: AutoMixPairAnalysis,
        aGain: Float,
        seamAUs: Long,
        aDurationUs: Long,
    ): Boolean {
        val spec = sinkSpec ?: return false
        val pairKey = "${aEntry.entryKey}>${bEntry.entryKey}"
        val bTrack = try {
            opener.open(bEntry)
        } catch (_: Throwable) {
            rejectPair(pairKey, "打开下一曲失败")
            return false
        }
        try {
            val sr = laneA.track.decoder.outputSampleRate
            val channels = laneA.track.decoder.channelCount
            if (bTrack.decoder.outputSampleRate != sr ||
                bTrack.decoder.channelCount != channels ||
                channels !in 1..2 ||
                spec.encoding != laneA.pcmEncoding ||
                plan.overlapDurationUs <= 0L
            ) {
                rejectPair(
                    pairKey,
                    "输出规格不一致（A ${sr}Hz/${channels}ch，B ${bTrack.decoder.outputSampleRate}Hz/${bTrack.decoder.channelCount}ch）",
                )
                ignoreFailure { bTrack.close() }
                return false
            }
            val laneB = newLane(bTrack, bEntry.entryKey, laneA.pcmEncoding)
            seekLane(laneB, plan.incomingStartUs)
            // 先确认 B 头在目标位置确有可解码内容，避免叠加到一段静音或损坏流上
            var probed = false
            for (i in 0 until PROBE_MAX_PACKETS) {
                when (fillLaneOnce(laneB)) {
                    LaneStep.DATA -> {
                        probed = true
                        break
                    }

                    LaneStep.SKIP -> Unit
                    LaneStep.EOF -> break
                }
            }
            if (!probed) {
                rejectPair(pairKey, "下一曲目标位置无可解码内容")
                ignoreFailure { bTrack.close() }
                return false
            }

            seekLane(laneA, seamAUs)
            val session = AutoMixRenderSession(
                plan = plan,
                sampleRate = sr,
                channels = channels,
                outgoingGain = aGain,
                incomingGain = analysis.incomingGain,
                outgoingSource = laneSource(laneA),
                incomingSource = laneSource(laneB),
            )
            val state = OverlapState(
                aEntry = aEntry,
                bEntry = bEntry,
                laneB = laneB,
                plan = plan,
                session = session,
                sampleRate = sr,
                channels = channels,
                encoding = laneA.pcmEncoding,
                aAnchorPositionUs = seamAUs,
                aDurationUs = aDurationUs,
                renderOut = FloatArray(session.chunkFrames * channels),
                floatBuffer = ByteBuffer.allocateDirect(session.chunkFrames * channels * 4)
                    .order(ByteOrder.LITTLE_ENDIAN),
                packer = PcmGainPacker(),
            )
            setOverlapState(state)
            onAutoMixPreviewChanged(bEntry)
            return true
        } catch (failure: Throwable) {
            if (overlap == null) ignoreFailure { bTrack.close() }
            throw failure
        }
    }

    /** 推进一步重叠：重叠写出中、待续写或交接完成都以相应泵结果交回引擎循环 */
    private suspend fun stepOverlap(state: OverlapState): PumpResult {
        val pending = state.pendingPacked
        if (pending != null && pending.hasRemaining()) {
            val accepted = sink.write(pending, 1f)
            if (accepted <= 0) return PumpResult.WOULD_BLOCK
            if (pending.hasRemaining()) return PumpResult.PROGRESS
            state.pendingPacked = null
        }

        while (!state.session.finished) {
            val frames = state.session.renderNext(state.renderOut)
            if (frames <= 0) break
            state.floatBuffer.clear()
            val sampleCount = frames * state.channels
            for (i in 0 until sampleCount) {
                state.floatBuffer.putFloat(i * 4, state.renderOut[i])
            }
            state.floatBuffer.limit(sampleCount * 4)
            val packed = state.packer.pack(
                state.floatBuffer,
                PcmEncoding.FLOAT,
                state.encoding,
                state.channels,
                1f,
            )
            state.pendingPacked = packed
            val accepted = sink.write(packed, 1f)
            if (accepted <= 0) return PumpResult.WOULD_BLOCK
            if (packed.hasRemaining()) return PumpResult.PROGRESS
            state.pendingPacked = null
            return PumpResult.PROGRESS
        }

        if (!state.session.finished) {
            // B 流异常提前耗尽导致会话卡住时保守回退到 A 当前位置自然播放
            abortOverlapAndResumeA(state)
            return PumpResult.PROGRESS
        }
        return completeOverlapHandoff(state)
    }

    /**
     * 重叠末块已全部交给写出端：B 路重对齐到最后一个混音样本对应的源位置，主 lane 原地换成 B，
     * 不 flush 不重配写出端；位置基准修正量交给引擎与 NATURAL 条目切换一起应用。
     */
    private suspend fun completeOverlapHandoff(state: OverlapState): PumpResult {
        val advance = core.timeline.naturalAdvance() as? NaturalAdvance.To
        val targetEntry = advance?.let { core.timeline.entries.getOrNull(it.index) }
        if (core.current?.entryKey != state.aEntry.entryKey ||
            targetEntry?.entryKey != state.bEntry.entryKey
        ) {
            abortOverlapAndResumeA(state)
            return PumpResult.PROGRESS
        }

        val bEndSourceUs = state.plan.incomingStartUs + state.plan.bSourceAdvanceUsAt(
            state.session.renderedFrames,
            state.sampleRate,
            state.plan.overlapDurationUs,
        )
        seekLane(state.laneB, bEndSourceUs)
        val committed = core.advanceNaturally(scope)
        if (committed == null) {
            abortOverlapAndResumeA(state)
            return PumpResult.PROGRESS
        }

        val oldA = mainLane
        val laneB = state.laneB
        mainLane = laneB
        renderedEntryKey = laneB.entryKey
        setOverlapState(null)
        oldA?.let { ignoreFailure { it.track.close() } }

        val bufferedUs = sink.bufferedFrames() * 1_000_000L / state.sampleRate
        pendingPositionBaseUs = bEndSourceUs - (sink.positionUs() + bufferedUs)
        onTrackOpened(snapshotOf(laneB))
        return PumpResult.PROGRESS
    }

    private fun abortOverlapAndResumeA(state: OverlapState) {
        val aPositionUs = minOf(
            state.aAnchorPositionUs +
                (state.session.renderedFrames * 1_000_000L / state.sampleRate),
            state.aDurationUs,
        )
        abortOverlap()
        val laneA = mainLane ?: return
        ignoreFailure {
            seekLane(laneA, aPositionUs)
            sink.flush()
            pendingPositionBaseUs = aPositionUs
        }
    }

    private class Lane(
        val track: OpenedTrack,
        val entryKey: String,
        val pcmEncoding: PcmEncoding,
        val packetBuffer: PacketBuffer,
        var trimmer: PcmTrimmer,
        var packetBytes: ByteArray = ByteArray(0),
        var pcmScratch: ByteBuffer = ByteBuffer.allocateDirect(0),
        var pendingPcm: ByteBuffer? = null,
        var skipUntilUs: Long? = null,
    )

    private enum class LaneStep { DATA, SKIP, EOF }

    private class OverlapState(
        val aEntry: TimelineEntry,
        val bEntry: TimelineEntry,
        val laneB: Lane,
        val plan: AutoMixPlan,
        val session: AutoMixRenderSession,
        val sampleRate: Int,
        val channels: Int,
        val encoding: PcmEncoding,
        val aAnchorPositionUs: Long,
        /** A 曲目总时长上限：中止重叠恢复 A 时位置不得越过它 */
        val aDurationUs: Long,
        val renderOut: FloatArray,
        val floatBuffer: ByteBuffer,
        val packer: PcmGainPacker,
        var pendingPacked: ByteBuffer? = null,
    )

    private data class SinkSpec(
        val sampleRate: Int,
        val channelCount: Int,
        val encoding: PcmEncoding,
    )

    private companion object {
        const val PREANALYZE_LEAD_US = 22_000_000L
        const val START_TOLERANCE_US = 80_000L
        const val AUTO_MIX_HINT_LEAD_US = 2_000_000L
        const val MISSED_START_TOLERANCE_US = 350_000L
        const val MAX_SEAM_DRIFT_US = 1_000_000L
        const val PLAN_ANCHOR_MARGIN_US = 6_000_000L
        const val PROBE_MAX_PACKETS = 64
        // 不可重叠对子的尾部淡出：剩余不足该值时启动，长度贴合剩余时长
        const val REJECTED_FADE_TRIGGER_US = 1_600_000L
        const val REJECTED_FADE_MAX_MS = 1_500
        const val REJECTED_FADE_MIN_MS = 400
    }
}
