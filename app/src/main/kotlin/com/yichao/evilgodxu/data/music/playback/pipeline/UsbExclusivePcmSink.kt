package com.yichao.evilgodxu.data.music.playback.pipeline

import com.yichao.evilgodxu.data.music.playback.pcm.PcmSampleEncoding
import com.yichao.evilgodxu.data.music.playback.audio.AudioStreamSpec
import com.yichao.evilgodxu.data.music.playback.audio.PCM_CODEC_NAME
import com.yichao.evilgodxu.data.music.playback.pcm.PcmConversion
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.core.PcmOutputSink
import com.yichao.evilgodxu.data.music.playback.resample.PcmResampler
import com.yichao.evilgodxu.data.music.playback.resample.PcmSampleResampler
import com.yichao.evilgodxu.data.music.playback.usb.BitPerfectStatus
import com.yichao.evilgodxu.data.music.playback.usb.ClockVerification
import com.yichao.evilgodxu.data.music.playback.usb.MAX_PCM_GAIN
import com.yichao.evilgodxu.data.music.playback.usb.PayloadAudit
import com.yichao.evilgodxu.data.music.playback.usb.TpdfDither
import com.yichao.evilgodxu.data.music.playback.usb.TransportLoss
import com.yichao.evilgodxu.data.music.playback.usb.UsbAudioOutputFormat
import com.yichao.evilgodxu.data.music.playback.usb.UsbExclusiveSession
import com.yichao.evilgodxu.data.music.playback.usb.UsbIsoOutput
import com.yichao.evilgodxu.data.music.playback.usb.UsbIsoStream
import com.yichao.evilgodxu.data.music.playback.usb.UsbOutputPlan
import com.yichao.evilgodxu.data.music.playback.usb.evaluateBitPerfect
import com.yichao.evilgodxu.data.music.playback.usb.packToSubslot
import com.yichao.evilgodxu.data.music.playback.usb.planUsbOutput
import java.nio.ByteBuffer
import java.nio.ByteOrder

// 停流淡出后，连续零电平在设备上保持的时长：覆盖在飞 URB、DAC 内部缓冲与切钟瞬态
private const val STOP_SILENCE_MS = 140

// 停流排空的上限；正常几十毫秒内完成，超时仅作设备失联兜底
private const val STOP_SETTLE_TIMEOUT_MS = 1500

// 对齐 Flick：alt 使能后先保持约 100ms 不提交等时 URB（对方等缓冲灌到 100ms 再提交），
// 让 DAC 在首次 USB 音频包到来前完成切档稳定，而不是立刻送零电平
private const val PRE_START_QUIET_MS = 100L

// 原生进度快照复用间隔，避免每轮渲染反复取 JNI 统计
private const val SNAPSHOT_INTERVAL_MS = 5L

/**
 * USB 独占输出的新管线写出端：解码 PCM 经线性增益整形后按设备子槽排布直送 usbfs 等时层。
 *
 * 与共享路径的 [AudioTrackPcmSink] 并列实现 [PcmOutputSink]，路由规则沿用 [planUsbOutput]：
 * - 增益由核心门控按块传入，在写出端经 [packToSubslot] 就地施加，块内从上一块末增益线性斜坡到本块目标；
 * - 设备接不下源采样率时用 [PcmResampler] 搬到设备声明的档位，再按双精度浮点源打包，链路仍是独占；
 * - 建流即送静音，首批真实数据到达前不露空档；首尾裁剪已由泵完成，本类不再持有裁剪器；
 * - 部分接纳时保留打包余量，下次先续写余量再推进调用方源缓冲；写不进返回 0。
 */
internal class UsbExclusivePcmSink(
    /** 独占会话，null 表示无可用设备 */
    private val session: () -> UsbExclusiveSession?,
    /** 应用自持线性音量 0..1；null 表示硬件已承担音量，软件不再乘 */
    private val appVolume: () -> Float? = { 1f },
    /** 当前是否由设备硬件音量承担输出；可控且无软件增益时原位深直出 */
    private val hardwareVolumeControlled: () -> Boolean = { false },
    /** 响度均衡等软件增益是否可能启用；启用时需要向上取一档位深给增益留量化余量 */
    private val softwareGainActive: () -> Boolean = { false },
    /** 按会话、设备档位与写出采样率建流；单测注入内存假流 */
    private val openStream: (UsbExclusiveSession, UsbAudioOutputFormat, Int) -> UsbIsoStream? =
        { active, format, rate -> UsbIsoOutput.create(active.fileDescriptor, format, rate) },
    /** 选出设备档位后回报实际写出规格，供信息面板展示 */
    private val onOutputStreamChanged: (AudioStreamSpec) -> Unit = {},
    /** 位完美核验结论变化时回调；只在结论或证据字段变化时发出 */
    private val onBitPerfectStatusChanged: (BitPerfectStatus) -> Unit = {},
    /** 重采样器构造入口，单测可替换为内存实现 */
    private val resamplerFactory: (Int, Int, Int, Int) -> PcmSampleResampler =
        { inputRate, outputRate, channels, encoding ->
            PcmResampler(inputRate, outputRate, channels, encoding)
        },
) : PcmOutputSink {

    /** 源 PCM 的 media 编码，供打包与重采样识别样本格式 */
    private var inputEncoding = 0
    private var channelCount = 0
    private var sourceFrameBytes = 0

    /** 选定的设备档位，null 表示尚未配置 */
    private var plan: UsbOutputPlan? = null
    private var dac: UsbExclusiveSession? = null

    /** 设备写出采样率，等时流、位置换算与打包都按它算 */
    private var outputSampleRate = 0
    private var outputFrameBytes = 0
    private var subslotBytes = 0

    /** 设备声明的有效位深，量化按它舍入 */
    private var outputBitDepth = 0

    /** 设备接不下源采样率时的搬移器；相同时为空，走整型直送 */
    private var resampler: PcmSampleResampler? = null
    private var resamplerKey: IntArray? = null

    /** 抖动状态随实例跨块延续，相邻块不会重复同一段噪声 */
    private val dither = TpdfDither()

    /**
     * 上一块末已施加的增益，块内斜坡的起点。
     * null 表示没有可衔接的块（新流、冲刷、跳转后），下一块直接从目标增益起步，不凭空渐入。
     */
    private var appliedGain: Float? = null

    private var paused = false

    /** 曲末排空后转静音填充；与暂停分开，合并会误判用户暂停 */
    private var silentHold = false

    private var handledEndOfStream = false
    private var tailBuilt = false
    private var drained = false

    /** 等时输出句柄，只在播放线程碰 */
    private var output: UsbIsoStream? = null

    /** 已交给等时输出的帧数，位置上限与待播判定以它为准 */
    private var writtenFrames = 0L

    private var snapshot: UsbIsoOutput.Stats? = null
    private var snapshotAtMs = 0L

    /** 未写完的设备排布余量：等时写入只接纳一部分时留到下次续写 */
    private var pendingOutput: ByteBuffer? = null

    /** [pendingOutput] 尚未折算进源缓冲 position 的源字节数 */
    private var pendingSourceBytes = 0

    /** 打包转换缓冲，按需增长复用，避免每次分配直接缓冲 */
    private var scratch: ByteBuffer? = null

    /** 重采样交出的双精度缓冲按它打包 */
    private val resampledEncoding: Int = PcmSampleEncoding.PCM_DOUBLE

    /** 最近一次配置并建起的输出规格，供信息面板读取 */
    var outputSpec: AudioStreamSpec? = null
        private set

    /** 当前流内是否写入过非满幅增益或增益斜坡：改写过样本，位完美不再成立 */
    private var gainApplied = false

    /** 当前流内是否由软件数字音量做过衰减或静音 */
    private var softwareVolumeApplied = false

    /** 最近一次发出的核验结论，相同则不重复回调 */
    private var lastBitPerfectStatus: BitPerfectStatus? = null

    override fun configure(sampleRate: Int, channelCount: Int, encoding: PcmEncoding) {
        val active = session()
            ?: throw IllegalStateException("独占会话不在（设备未接入或未授权）")
        val selected = planUsbOutput(
            sampleRate = sampleRate,
            channelCount = channelCount,
            sourceBitDepth = bitDepthOf(encoding),
            candidates = active.formats,
            declaredRates = active.declaredSampleRates(),
            hardwareVolumeControlled = hardwareVolumeControlled(),
            softwareGainActive = softwareGainActive(),
        ) ?: throw IllegalStateException("设备未声明匹配的播放格式")
        val oldPlan = plan
        val reuse = output != null && dac === active && oldPlan == selected

        inputEncoding = audioFormatEncoding(encoding)
        this.channelCount = channelCount
        sourceFrameBytes = encoding.bytesPerSample * channelCount
        outputSampleRate = selected.outputSampleRate
        subslotBytes = selected.format.subslotBytes
        outputBitDepth = selected.format.bitResolution
        outputFrameBytes = selected.format.frameBytes

        handledEndOfStream = false
        tailBuilt = false
        drained = false
        // 新数据即将写入，曲末静音到此为止
        silentHold = false
        pendingOutput = null
        pendingSourceBytes = 0
        // 新的一段流重新计数：此前的增益、软件音量与瞬时丢失不再影响本次核验
        gainApplied = false
        softwareVolumeApplied = false
        prepareResampler(selected, sampleRate, channelCount, inputEncoding)

        if (canReuseStream(active, selected)) {
            // 档位没变就沿用现有流，避免切歌顿挫；只更新记账。
            // 换曲必须丢弃上一曲未送出的环内余量并清零帧计数：原生送出帧数与 writtenFrames 同步归零，
            // 否则新曲进度会继承上一曲的累计值，一开播就超过自身时长、卡在曲末
            dac = active
            plan = selected
            output?.flushRing()
            writtenFrames = 0L
            snapshot = null
            appliedGain = null
            output?.setPaused(paused)
            publishOutputStreamSpec()
            refreshBitPerfectStatus()
            return
        }

        // 换档或首配：先在飞段送尽再停，端点才在零电平上关闭
        dropStream()
        writtenFrames = 0L
        snapshot = null
        if (!active.prepareStream(selected.format, selected.outputSampleRate)) {
            throw IllegalStateException("设备未接受该采样率：${selected.outputSampleRate}")
        }
        dac = active
        plan = selected
        // 先让设备在目标 alt 上静置，再建等时流提交 URB
        waitBeforeFirstStream()
        ensureOutput()
        publishOutputStreamSpec()
        refreshBitPerfectStatus()
    }

    /** 对齐 Flick 的首包前静置；不提交 URB 也算稳定窗口 */
    private fun waitBeforeFirstStream() {
        try {
            Thread.sleep(PRE_START_QUIET_MS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    /**
     * 需要重采样时备好搬移器，参数相同的曲目沿用同一实例。
     * 每个流都必须清空历史，否则上一曲的尾巴会被卷进来。
     */
    private fun prepareResampler(
        selected: UsbOutputPlan,
        sampleRate: Int,
        channelCount: Int,
        inputEncoding: Int,
    ) {
        if (sampleRate == selected.outputSampleRate) {
            resampler?.close()
            resampler = null
            resamplerKey = null
            return
        }
        val key = intArrayOf(sampleRate, selected.outputSampleRate, channelCount, inputEncoding)
        if (resampler == null || resamplerKey?.contentEquals(key) != true) {
            // 核在 native 持有内存，换参数时须显式释放
            resampler?.close()
            resampler = resamplerFactory(key[0], key[1], key[2], key[3])
            resamplerKey = key
        }
        resampler?.reset()
    }

    /** 写出侧按设备子槽的有效位深出样，位宽以设备声明为准 */
    private fun publishOutputStreamSpec() {
        val selected = plan ?: return
        val spec = AudioStreamSpec(
            codec = PCM_CODEC_NAME,
            sampleRate = outputSampleRate.takeIf { it > 0 },
            bitWidth = selected.format.bitResolution.takeIf { it > 0 },
            isFloat = false,
            channels = selected.format.channels.takeIf { it > 0 },
        )
        outputSpec = spec
        onOutputStreamChanged(spec)
    }

    /** 现有等时流能否直接承接本次配置：流在、同会话、输出档位不变；源采样率由重采样器单独处理 */
    private fun canReuseStream(
        active: UsbExclusiveSession,
        selected: UsbOutputPlan,
    ): Boolean =
        output != null &&
            dac === active &&
            plan == selected

    override fun write(pcm: ByteBuffer, gain: Float): Int {
        val stream = ensureOutput()
        val softwareVolume = appVolume()
        if (softwareVolume != null && softwareVolume != 1f) softwareVolumeApplied = true
        // 跳过的是应用音量这一项 ×1；曲目增益与淡入淡出仍在 gain 内，格式转换更不参与旁路。
        val target = (if (softwareVolume == null) gain else gain * softwareVolume).coerceIn(0f, MAX_PCM_GAIN)
        var acceptedSourceBytes = 0
        val pending = pendingOutput
        if (pending != null && pending.hasRemaining()) {
            val accepted = feedStream(stream, pending)
            if (accepted > 0) {
                writtenFrames += accepted
                val advanced = advanceSource(pcm, pending, accepted)
                acceptedSourceBytes += advanced
            }
            if (pending.hasRemaining()) {
                refreshBitPerfectStatus()
                return acceptedSourceBytes
            }
            pendingOutput = null
            if (!pcm.hasRemaining()) {
                refreshBitPerfectStatus()
                return acceptedSourceBytes
            }
        }
        val frames = pcm.remaining() / sourceFrameBytes
        if (frames <= 0) {
            // 不足一帧的零头丢弃
            pcm.position(pcm.limit())
            refreshBitPerfectStatus()
            return acceptedSourceBytes
        }
        val usableSourceBytes = frames * sourceFrameBytes
        val packed = convert(pcm, usableSourceBytes, target)
        val packedFrames = packed.remaining() / outputFrameBytes
        if (packedFrames <= 0) {
            pcm.position(pcm.position() + usableSourceBytes)
            refreshBitPerfectStatus()
            return acceptedSourceBytes
        }
        // 环按整帧接纳，末尾不足一帧的零头丢掉
        packed.limit(packed.position() + packedFrames * outputFrameBytes)
        pendingOutput = packed
        pendingSourceBytes = usableSourceBytes
        val accepted = feedStream(stream, packed)
        if (accepted > 0) {
            writtenFrames += accepted
            acceptedSourceBytes += advanceSource(pcm, packed, accepted)
        }
        if (!packed.hasRemaining()) pendingOutput = null
        refreshBitPerfectStatus()
        return acceptedSourceBytes
    }

    /** 写等时流，返回接纳帧数；流已终止时拆流并抛错 */
    private fun feedStream(stream: UsbIsoStream, buffer: ByteBuffer): Int {
        val frames = buffer.remaining() / outputFrameBytes
        if (frames <= 0) return 0
        val accepted = stream.write(buffer, frames, UsbIsoOutput.WRITE_BUDGET_MS)
        if (accepted < 0) {
            releaseOutput()
            throw IllegalStateException("USB 独占输出已终止")
        }
        return accepted
    }

    /**
     * 按已接纳帧数折算源缓冲前进量并推进 position，返回推进的源字节数。
     * 余量清空时一次结清剩余源字节，避免重采样比例造成零头滞留。
     */
    private fun advanceSource(pcm: ByteBuffer, pending: ByteBuffer, acceptedFrames: Int): Int {
        val remainingFrames = pending.remaining() / outputFrameBytes
        val advance = if (remainingFrames == 0) {
            pendingSourceBytes
        } else {
            (pendingSourceBytes.toLong() * acceptedFrames / (remainingFrames + acceptedFrames)).toInt()
        }
        pendingSourceBytes -= advance
        val position = minOf(pcm.limit(), pcm.position() + advance)
        val actual = position - pcm.position()
        pcm.position(position)
        return actual
    }

    /**
     * 按设备子槽打包整块：需要重采样时先搬到设备档位，再按双精度浮点源打包。
     * [source] 原样不动，由调用方按接纳量推进；返回缓冲 position=0、limit=包长。
     */
    private fun convert(source: ByteBuffer, usableBytes: Int, target: Float): ByteBuffer {
        val from = appliedGain ?: target
        appliedGain = target
        if (from != 1f || target != 1f) gainApplied = true
        val view = source.duplicate()
        view.position(source.position())
        view.limit(source.position() + usableBytes)
        val resampler = resampler
        val toPack: ByteBuffer
        val packEncoding: Int
        if (resampler == null) {
            toPack = view
            packEncoding = inputEncoding
        } else {
            val resampled = resampler.process(view)
            if (!resampled.hasRemaining()) return EMPTY
            toPack = resampled
            packEncoding = resampledEncoding
        }
        val bytesPerSample = PcmConversion.byteDepth(packEncoding)
        val frameBytes = bytesPerSample * channelCount
        val frames = toPack.remaining() / frameBytes
        if (frames <= 0) return EMPTY
        val totalSamples = toPack.remaining() / bytesPerSample
        val output = scratchBuffer(totalSamples * subslotBytes)
        packToSubslot(
            source = toPack,
            output = output,
            pcmEncoding = packEncoding,
            subslotBytes = subslotBytes,
            frameBytes = frameBytes,
            gainFrom = from,
            gainTo = target,
            bitResolution = outputBitDepth,
            dither = dither,
            // 重采样后的信号没有原始量化台阶，落到设备位深时始终需要抖动
            alwaysDither = resampler != null,
        )
        output.flip()
        return output
    }

    override fun play() {
        paused = false
        silentHold = false
        output?.setPaused(false)
    }

    override fun pause() {
        if (paused) return
        paused = true
        output?.setPaused(true)
    }

    /**
     * 丢弃尚未送出的数据，不拆流。
     * 在飞 URB 撤不回，记账须同时清零；重采样与增益状态也是断点，一并重置。
     */
    override fun flush() {
        val stream = output
        if (stream != null && !paused && !silentHold) {
            // 先压出淡出尾巴再清环；fadeBuffer 不随环作废，恢复后先播完尾巴再接新数据
            stream.setPaused(true)
        }
        stream?.flushRing()
        silentHold = false
        stream?.setPaused(paused)
        pendingOutput = null
        pendingSourceBytes = 0
        writtenFrames = 0L
        snapshot = null
        handledEndOfStream = false
        drained = false
        tailBuilt = false
        resampler?.reset()
        appliedGain = null
        gainApplied = false
        softwareVolumeApplied = false
        refreshBitPerfectStatus()
    }

    override fun positionUs(): Long {
        val stream = output ?: return 0L
        if (outputSampleRate <= 0) return 0L
        val played = minOf(progressFrames(stream), writtenFrames).coerceAtLeast(0L)
        return PcmConversion.sampleCountToDurationUs(played, outputSampleRate)
    }

    override fun markEndOfStream() {
        if (handledEndOfStream) return
        val stream = output ?: run {
            handledEndOfStream = true
            drained = true
            refreshBitPerfectStatus()
            return
        }
        val remaining = pendingOutput?.takeIf { it.hasRemaining() } ?: buildEndOfStreamTail()
        if (remaining != null && remaining.hasRemaining()) {
            val accepted = feedStream(stream, remaining)
            if (accepted > 0) writtenFrames += accepted
            if (remaining.hasRemaining()) {
                pendingOutput = remaining
                return
            }
            pendingOutput = null
        }
        // 排空必需，不等送完会吃掉尾巴；暂停期间环只进不出，排空前先恢复送流
        stream.setPaused(false)
        stream.drain()
        // 排空后停送不关流，免得切歌顿挫；此后不再有真实音频
        silentHold = true
        stream.setPaused(true)
        handledEndOfStream = true
        drained = true
        refreshBitPerfectStatus()
    }

    /** 曲末重采样器还压着滤波器尾部，补零吐尽后转成设备排布 */
    private fun buildEndOfStreamTail(): ByteBuffer? {
        if (tailBuilt) return null
        tailBuilt = true
        val resampler = resampler ?: return null
        val drained = resampler.drain()
        if (!drained.hasRemaining()) return null
        val bytesPerSample = PcmConversion.byteDepth(resampledEncoding)
        val frameBytes = bytesPerSample * channelCount
        val frames = drained.remaining() / frameBytes
        if (frames <= 0) return null
        val totalSamples = drained.remaining() / bytesPerSample
        val output = scratchBuffer(totalSamples * subslotBytes)
        packToSubslot(
            source = drained,
            output = output,
            pcmEncoding = resampledEncoding,
            subslotBytes = subslotBytes,
            frameBytes = frameBytes,
            gainFrom = appliedGain ?: 1f,
            gainTo = appliedGain ?: 1f,
            bitResolution = outputBitDepth,
            dither = dither,
            alwaysDither = true,
        )
        output.flip()
        output.limit(output.position() + output.remaining() / outputFrameBytes * outputFrameBytes)
        return output
    }

    override fun hasPendingData(): Boolean {
        val stream = output ?: return false
        if (pendingOutput?.hasRemaining() == true) return true
        if (drained) return false
        val played = progressFrames(stream)
        return paused || writtenFrames > played
    }

    override fun close() {
        dropStream()
        dac?.idle()
        dac = null
        plan = null
        resampler?.close()
        resampler = null
        resamplerKey = null
        pendingOutput = null
        pendingSourceBytes = 0
        appliedGain = null
        gainApplied = false
        softwareVolumeApplied = false
        refreshBitPerfectStatus()
    }

    /** 读一次原生进度，留下快照供 5ms 内复用 */
    private fun progressFrames(stream: UsbIsoStream): Long = statsOf(stream).framesPlayed

    private fun statsOf(stream: UsbIsoStream): UsbIsoOutput.Stats {
        val nowMs = System.nanoTime() / 1_000_000L
        val cached = snapshot
        if (cached != null && nowMs - snapshotAtMs < SNAPSHOT_INTERVAL_MS) return cached
        val fresh = stream.stats()
        snapshot = fresh
        snapshotAtMs = nowMs
        return fresh
    }

    /** 建起等时输出，失败先重设备用设置再建一次 */
    private fun ensureOutput(): UsbIsoStream {
        output?.let { return it }
        val active = checkNotNull(dac) { "建输出前必须先 configure" }
        val selected = checkNotNull(plan) { "建输出前必须先 configure" }
        val created = openStream(active, selected.format, outputSampleRate)
            ?: rebuildOutput(active, selected.format)
            ?: throw IllegalStateException("等时输出建立失败")
        output = created
        snapshot = null
        // 新流的第一个块直接从目标增益起步，不从旧流的值爬过来
        appliedGain = null
        // 首次写入可能早于播放请求，故同步启停
        created.setPaused(paused || silentHold)
        return created
    }

    /** 重设备用设置再建一次；就绪都做不成就不再建 */
    private fun rebuildOutput(active: UsbExclusiveSession, format: UsbAudioOutputFormat): UsbIsoStream? =
        if (active.prepareStream(format, outputSampleRate)) {
            openStream(active, format, outputSampleRate)
        } else {
            null
        }

    /**
     * 拆掉当前等时流。
     * 先把环内未送出的数据作废，再停流：在飞段由内核按服务间隔送完，端点不会在数据半途被掐断。
     */
    private fun dropStream() {
        val current = output ?: return
        // 先淡出并把连续零电平送到设备稳定，再停流；只把淡出装进 URB 就停机时，在飞段仍会
        // 以非零 PCM 撞上备用设置切换
        current.fadeOutAndSettle(STOP_SILENCE_MS, STOP_SETTLE_TIMEOUT_MS)
        current.stop()
        current.close()
        output = null
        snapshot = null
    }

    /** 拆流并交还零带宽 */
    private fun releaseOutput() {
        dropStream()
        refreshBitPerfectStatus()
    }

    /**
     * 汇总当前链路证据并对外发布位完美核验结论。
     * 只在结论或证据变化时回调，不按渲染节奏重复通知界面。
     */
    private fun refreshBitPerfectStatus() {
        val stream = output
        // 直接取原生快照，不碰给播放位置用的 5ms 缓存
        val stats = stream?.stats()
        val status = evaluateBitPerfect(
            streamActive = stream != null,
            clock = dac?.clockVerification ?: ClockVerification.NONE,
            resampled = resampler != null,
            softwareVolumeApplied = softwareVolumeApplied,
            gainApplied = gainApplied,
            transportUnverified = stats?.transportUnverified == true,
            transportLoss = TransportLoss(
                lostFrames = stats?.lostFrames ?: 0L,
                shortPackets = stats?.shortPackets ?: 0L,
                zeroPackets = stats?.zeroPackets ?: 0L,
                failedUrbs = stats?.failedUrbs ?: 0L,
            ),
            payloadAudit = PayloadAudit(
                verified = stats?.payloadVerified == true,
                constantSeconds = (stats?.payloadConstantMs ?: 0L) / 1000L,
            ),
        )
        if (status != lastBitPerfectStatus) {
            lastBitPerfectStatus = status
            onBitPerfectStatusChanged(status)
        }
    }

    private fun scratchBuffer(size: Int): ByteBuffer {
        val current = scratch
        if (current != null && current.capacity() >= size) {
            current.clear()
            return current
        }
        return ByteBuffer.allocateDirect(size)
            .order(ByteOrder.nativeOrder())
            .also { scratch = it }
    }

    private companion object {
        val EMPTY: ByteBuffer = ByteBuffer.allocateDirect(0)

        /** 解码输出编码对应的名义位深；浮点按 24 位计，取 32 会挡掉大量 24 位解码器 */
        fun bitDepthOf(encoding: PcmEncoding): Int = when (encoding) {
            PcmEncoding.INT16 -> 16
            PcmEncoding.INT24 -> 24
            PcmEncoding.INT32 -> 32
            PcmEncoding.FLOAT -> 24
        }
    }
}
