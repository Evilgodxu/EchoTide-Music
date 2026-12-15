package com.yichao.evilgodxu.data.music.playback.usb

import android.media.AudioFormat
import android.media.AudioTrack as PlatformAudioTrack
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import com.yichao.evilgodxu.data.music.playback.AudioStreamSpec
import com.yichao.evilgodxu.data.music.playback.PCM_CODEC_NAME
import com.yichao.evilgodxu.data.music.playback.PcmConversion
import com.yichao.evilgodxu.data.music.playback.PcmTrimmer
import com.yichao.evilgodxu.data.music.playback.resample.PcmResampler
import java.nio.ByteBuffer
import java.nio.ByteOrder

// 欠载计数按此节拍轮询，避免每次写入都取一遍原生统计
private const val STATS_INTERVAL_MS = 250L

/** 进度快照的复用间隔：比渲染侧的 10ms 唤醒更短，界面上看不到滞后 */
private const val SNAPSHOT_INTERVAL_MS = 5L

/** 停机前等淡出尾巴取进 URB 的上限；到点就按原路收尾 */
private const val FADE_SUBMIT_TIMEOUT_MS = 100

/**
 * USB 独占输出：经自写 usbfs 等时层直送。
 *
 * 与 PcmAudioSink 并列，只区别在最后一公里。
 * claimInterface 收归接口后内核驱动被解绑。
 * 设备接不下源采样率时由本层重采样到设备声明的档位，链路仍是独占，不退回共享混音。
 */
@OptIn(UnstableApi::class)
internal class UsbExclusiveAudioSink(
    /**
     * 独占会话，null 表示无可用设备。
     */
    private val session: () -> UsbExclusiveDac?,
    /**
     * 应用自持线性音量 0..1。
     * 绕开混音器后须自己施加。
     */
    private val appVolume: () -> Float = { 1f },
    /**
     * 曲目增益（音量增益），关闭或无标签时为 1。
     * 可大于 1：安静曲目要抬上来，播放器音量那条 0..1 的路走不了。
     */
    private val trackGain: () -> Float = { 1f },
    /** 当前曲目源位深，未知时退回解码输出位深 */
    private val sourceBitDepth: () -> Int? = { null },
    /**
     * 按曲目 id 取源位深。
     * 界面侧当前曲目会滞后，须按配置的 trackId 取。
     */
    private val trackBitDepth: (Long?) -> Int? = { null },
    /** 选出设备档位后回报实际写出规格，供音频信息面板展示 */
    private val onOutputStreamChanged: (AudioStreamSpec) -> Unit = {},
) : AudioSink {

    private var listener: AudioSink.Listener = SILENT_LISTENER
    private var clock: Clock = Clock.DEFAULT
    private var audioAttributes = AudioAttributes.DEFAULT
    /** 播放器音量，平时恒为 1 */
    private var volume = 1f

    /**
     * 上一块末已施加的增益，块内插值的起点。
     *
     * 初值取满幅：还没有可衔接的块时不该凭空渐入。新流建起来时要重新硬起到当前目标，
     * 否则会把上一条流的旧增益爬过来，等于给曲首加了一段淡入。
     */
    private var appliedGain = 1f

    /** 是否暂停，暂停期间待播量必须保留 */
    private var paused = false

    /**
     * 曲末排空后是否转静音填充。
     * 与暂停分开，合并会误判用户暂停。
     */
    private var silentHold = false

    private var skipSilenceEnabled = false

    /** 解码输出格式，写出统一为设备子槽排布 */
    private var inputFormat: Format? = null

    /** 选定的设备档位，null 表示尚未选定 */
    private var plan: UsbOutputPlan? = null

    /** 本次会话，由上层持有并归还，本类不关 */
    private var dac: UsbExclusiveDac? = null

    /** 源采样率，与 [sampleRate] 不同即由 [resampler] 搬过去 */
    private var sourceRate = 0

    /** 设备写出采样率，等时流、位置换算与打包都按它算 */
    private var sampleRate = 0
    private var outputFrameBytes = 0
    private var subslotBytes = 0

    /** 设备接不下源采样率时的搬移器；相同时为空，走整型直送 */
    private var resampler: PcmResampler? = null
    private var resamplerRates: IntArray? = null

    /** 重采样交出的浮点源按它打包 */
    private var resampledFormat: Format? = null

    /** 设备声明的有效位深，量化按它舍入，可与子槽位宽不等 */
    private var outputBitDepth = 0
    private var outputChannelMask = AudioFormat.CHANNEL_INVALID

    /** 抖动状态随实例跨块延续，避免相邻块重复同一段噪声 */
    private val dither = TpdfDither()

    /**
     * 等时输出句柄，按易变发布。
     * 只由播放线程碰，释放后再进即 use-after-free。
     */
    @Volatile
    private var output: UsbIsoOutput? = null

    /** 已交给等时输出的帧数，位置上限与待播判定以它为准 */
    @Volatile
    private var writtenFrames = 0L

    /** 进度快照与其取回时刻，[statsOf] 按 5ms 复用 */
    private var snapshot: UsbIsoOutput.Stats? = null
    private var snapshotAtMs = 0L

    /** 未写完的整型余量：等时写入只接纳一部分时留到下一块续写 */
    private var pendingOutput: ByteBuffer? = null

    /** 转换缓冲，按需增长复用，避免每次分配直接缓冲 */
    private var scratch: ByteBuffer? = null

    /** 首尾裁剪，随解码格式重建；无延迟与填充时不做搬运 */
    private var trimmer: PcmTrimmer? = null

    private var handledEndOfStream = false

    /** 曲末最后一段是否已生成：裁剪滞留与重采样尾部只算一次 */
    private var tailBuilt = false

    /** 曲末已排空，待播判定转为无 */
    private var drained = false

    // 欠载按秒收敛上报，避免把回调刷成流水账
    private var lastStatsMs = 0L
    private var lastReportedUnderruns = 0L

    /** 上次接纳写入时刻，欠载回调需给出间隔 */
    private var lastFedMs = 0L

    /** 位置是否已开始推进并报过，每段流只报一次 */
    private var positionAdvancingReported = false

    /** 媒体时间锚点，查询时按速率外推 */
    private val checkpoints = ArrayDeque<PositionCheckpoint>()

    private var checkpointPending = true

    override fun setListener(listener: AudioSink.Listener) {
        this.listener = listener
    }

    // 只接线性 PCM，压缩与直通不经此处
    override fun supportsFormat(format: Format): Boolean =
        MimeTypes.AUDIO_RAW == format.sampleMimeType && isDeliverableEncoding(format.pcmEncoding)

    /**
     * 能力申报与 supportsFormat 同判据。
     * 报直连会跳过转码，须与实际建流一致。
     */
    override fun getFormatSupport(format: Format): Int =
        if (isDeliverableEncoding(format.pcmEncoding)) {
            AudioSink.SINK_FORMAT_SUPPORTED_DIRECTLY
        } else {
            AudioSink.SINK_FORMAT_UNSUPPORTED
        }

    /** 线性 PCM 且位深可判定，缺一挑不出子槽 */
    private fun isDeliverableEncoding(pcmEncoding: Int): Boolean =
        PcmConversion.isLinearPcm(pcmEncoding) && sourceBitDepthOf(pcmEncoding) != 0

    override fun setClock(clock: Clock) {
        this.clock = clock
    }

    /**
     * 本次格式能否由独占承接，只判定不产生副作用。
     * 采样率接不下不算挡路：写出侧会重采样到设备声明的档位。
     */
    fun canHandle(format: Format, trackId: Long?): Boolean {
        val active = session() ?: return false
        return selectPlan(active, format, trackId) != null
    }

    /**
     * 选定设备档位并让设备就绪。
     * 失败抛 ConfigurationException
     * 档位没变就沿用现有流，避免切歌顿挫。
     * 接口入口不知曲目，位深退回当前曲目。
     */
    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) = configure(audioSinkConfig, null)

    fun configure(audioSinkConfig: AudioSink.AudioSinkConfig, trackId: Long?) {
        val format = audioSinkConfig.format
        val active = session()
            ?: throw AudioSink.ConfigurationException("独占会话不在（设备未接入或未授权）", format)
        val selected = selectPlan(active, format, trackId)
            ?: throw AudioSink.ConfigurationException("设备未声明匹配的播放格式", format)
        val channelMask = channelMaskOf(format)

        inputFormat = format
        val inputFrameSize = PcmConversion.frameSize(format.pcmEncoding, format.channelCount)
        trimmer = if (inputFrameSize > 0) {
            PcmTrimmer(inputFrameSize, format.encoderDelay, format.encoderPadding)
        } else {
            null
        }
        handledEndOfStream = false
        drained = false
        positionAdvancingReported = false
        tailBuilt = false
        // 新数据即将写入，曲末静音到此为止，环回到正常取数
        silentHold = false
        checkpointPending = true
        // 新曲重新起算，旧锚点会推偏
        checkpoints.clear()
        pendingOutput = null
        prepareResampler(selected, format)

        if (canReuseStream(active, selected, format, channelMask)) {
            // 流与端点保留，只更新记账
            dac = active
            plan = selected
            sourceRate = format.sampleRate
            sampleRate = selected.outputSampleRate
            subslotBytes = selected.format.subslotBytes
            outputBitDepth = selected.format.bitResolution
            outputFrameBytes = selected.format.frameBytes
            outputChannelMask = channelMask
            // 复用不重建，原生暂停态须在此显式落一次：曲末静音留下的暂停没有别的出口会清掉
            output?.setPaused(paused)
            publishOutputStreamSpec()
            return
        }

        // 换档或首配：先在飞段送尽再停，端点才在零电平上关闭
        dropStream()
        writtenFrames = 0
        lastStatsMs = 0
        lastFedMs = 0
        lastReportedUnderruns = 0

        if (!active.prepareStream(selected.format, selected.outputSampleRate)) {
            throw AudioSink.ConfigurationException("设备未接受该采样率", format)
        }
        dac = active
        plan = selected
        sourceRate = format.sampleRate
        sampleRate = selected.outputSampleRate
        subslotBytes = selected.format.subslotBytes
        outputBitDepth = selected.format.bitResolution
        outputFrameBytes = selected.format.frameBytes
        outputChannelMask = channelMask
        // 端点一使能就得有人喂：等第一批真实数据到了再建流，中间的这段空档设备按欠载处理，
        // 输出的是一段无从预期的电平——听感就是起播或换档时那一声"啪"。建流即送静音，空档因此不存在
        ensureOutput()
        publishOutputStreamSpec()
    }

    /**
     * 需要重采样时备好搬移器，采样率与源编码相同的曲目沿用同一实例。
     * 每个流都必须清空历史，否则上一曲的尾巴会被卷进来。
     */
    private fun prepareResampler(selected: UsbOutputPlan, format: Format) {
        val rates = intArrayOf(
            format.sampleRate,
            selected.outputSampleRate,
            format.channelCount,
            format.pcmEncoding,
        )
        if (rates[0] == rates[1]) {
            resampler?.close()
            resampler = null
            resamplerRates = null
            resampledFormat = null
            return
        }
        if (resampler == null || resamplerRates?.contentEquals(rates) != true) {
            // 核在 native 持有内存，换参数时须显式释放
            resampler?.close()
            resampler = PcmResampler(rates[0], rates[1], rates[2], rates[3])
            resamplerRates = rates
        }
        resampler?.reset()
        // 重采样交出双精度，量化与增益留给打包处统一施加
        resampledFormat = format.buildUpon().setPcmEncoding(C.ENCODING_PCM_DOUBLE).build()
    }

    /** 写出侧按设备子槽的有效位深出样，位宽以设备声明为准 */
    private fun publishOutputStreamSpec() {
        val selected = plan ?: return
        onOutputStreamChanged(
            AudioStreamSpec(
                codec = PCM_CODEC_NAME,
                sampleRate = sampleRate.takeIf { it > 0 },
                bitWidth = selected.format.bitResolution.takeIf { it > 0 },
                isFloat = false,
                channels = selected.format.channels.takeIf { it > 0 },
            )
        )
    }

    /**
     * 现有等时流能否直接承接本次配置。
     * 流在、同设备、档位不变、源与写出采样率都不变。
     */
    private fun canReuseStream(
        active: UsbExclusiveDac,
        selected: UsbOutputPlan,
        format: Format,
        channelMask: Int,
    ): Boolean =
        output != null &&
            dac === active &&
            plan == selected &&
            sourceRate == format.sampleRate &&
            outputChannelMask == channelMask

    /**
     * 声道布局一律按声道数折算，不取源格式的掩码。
     *
     * 源掩码可能来自 `KEY_CHANNEL_MASK`，那是位置位口径（立体声 0x3），与本层上报的
     * `CHANNEL_OUT_*`（立体声 0xC）不是一套编码，且有没有取决于解码器报不报这个键。
     * 拿它进复用判据，同一对曲目会假失败、多拆一次流；本层打包按声道顺序逐样本走，
     * 掩码只在面板展示。
     */
    private fun channelMaskOf(format: Format): Int =
        PcmConversion.audioTrackChannelConfig(format.channelCount)

    /**
     * 按源位深挑设备档位，挑不出即不成立。
     * 位深优先按 trackId 取，避开界面滞后；采样率接不下时档位会带上重采样的目标速率。
     */
    private fun selectPlan(
        active: UsbExclusiveDac,
        format: Format,
        trackId: Long?,
    ): UsbOutputPlan? =
        planUsbOutput(
            sampleRate = format.sampleRate,
            channelCount = format.channelCount,
            sourceBitDepth = trackBitDepth(trackId)
                ?: sourceBitDepth()
                ?: sourceBitDepthOf(format.pcmEncoding),
            candidates = active.formats,
            declaredRates = active.declaredSampleRates(),
        )

    /**
     * 档位是否与本次曲目的源位深不符。
     * 正常不该为真，由 syncRouting 补一次重建。
     */
    fun planDiffers(format: Format, trackId: Long?): Boolean {
        val selected = plan ?: return false
        val active = session() ?: return false
        val next = selectPlan(active, format, trackId) ?: return false
        return next != selected
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean {
        val format = checkNotNull(inputFormat) { "handleBuffer 前必须先 configure" }
        if (checkpoints.isEmpty() || checkpointPending) {
            checkpointPending = false
            checkpoints.addLast(
                PositionCheckpoint(
                    mediaTimeUs = presentationTimeUs.coerceAtLeast(0),
                    outputPositionUs = framesToDurationUs(writtenFrames, sampleRate),
                    speed = PlaybackParameters.DEFAULT.speed,
                )
            )
        }
        val output = ensureOutput()
        // 余量优先：上一块没送进去的那一段先送完，再换算新数据
        val converted = pendingOutput ?: convertTrimmed(buffer, format)
        // 整块被首尾裁剪吃光：没有要送的数据，视为已接纳
        if (converted.remaining() == 0) {
            pendingOutput = null
            return true
        }
        // 环按帧接纳：不足一帧的尾巴写不进去，留下会让余量永远清不掉（0 帧即原地返回），直接丢掉
        val frames = converted.remaining() / outputFrameBytes
        if (frames * outputFrameBytes != converted.remaining()) {
            converted.position(converted.position() + frames * outputFrameBytes)
        }
        val accepted = output.write(converted, frames)
        if (accepted < 0) {
            // 流已终止，交可恢复错误退回平台
            releaseOutput()
            throw AudioSink.WriteException(
                PlatformAudioTrack.ERROR_DEAD_OBJECT,
                format,
                /* isRecoverable= */ true,
            )
        }
        writtenFrames += accepted
        if (accepted > 0) lastFedMs = clock.elapsedRealtime()
        pendingOutput = converted.takeIf { it.hasRemaining() }
        reportUnderruns(output)
        // 余量未清空即 false，让媒体3 带余量再来
        return pendingOutput == null
    }

    /**
     * 播放与暂停。
     * 暂停要让本层停止把环数据交给设备。
     * 否则环被投空，媒体3 卡在缓冲中。
     */
    override fun play() {
        paused = false
        silentHold = false
        output?.setPaused(false)
    }

    /**
     * 暂停：让送流停下，环里的待播量原样保留。
     *
     * 恢复时从暂停点接着送，不重排、不重构，也不做任何过渡。
     */
    override fun pause() {
        if (paused) return
        paused = true
        output?.setPaused(true)
    }

    // 跳转后时间不连续，须重新落锚点
    override fun handleDiscontinuity() {
        checkpointPending = true
    }

    /**
     * 丢弃尚未送出的数据。
     * 换曲与跳转都走这里，但不拆流。
     * 在飞 URB 撤不回，记账须同时清零。
     */
    override fun flush() {
        output?.flushRing()
        // 冲刷后环为空，须退回取环状态
        silentHold = false
        output?.setPaused(paused)
        pendingOutput = null
        writtenFrames = 0
        snapshot = null
        handledEndOfStream = false
        drained = false
        positionAdvancingReported = false
        tailBuilt = false
        checkpointPending = true
        checkpoints.clear()
        // 跳转后末段不再是文件尾，放弃尾裁照常播出
        trimmer?.flush()
        // 跳转点两侧信号不连续，重采样器保留的历史会把旧段卷进来，须一并清掉
        resampler?.reset()
        // 同理，上一段流的增益也不该跨过来：跳转与换曲本就是断点，直接对齐到当前目标，
        // 否则新曲第一块会整块从旧增益爬到新增益，曲首那一下仍然偏响
        appliedGain = targetGain()
    }

    /**
     * 资源作废。
     *
     * 只丢数据、不拆流：切歌时媒体3 会先 flush 再 reset，若这里顺手把流拆了，
     * 下一次 configure 就得关一次端点、重写一次时钟——设备当场响一声。
     * 真正的拆除交给 release：失焦让出、独占开关、链路失效与播放器释放都会走它。
     */
    override fun reset() {
        flush()
    }

    override fun release() {
        closeStream()
        dac = null
        plan = null
        inputFormat = null
        resampler?.close()
        resampler = null
        resamplerRates = null
        resampledFormat = null
    }

    /** 拆流并交还零带宽，接管由上层持有，此处不碰 */
    private fun closeStream() {
        releaseOutput()
        dac?.idle()
    }

    override fun playToEndOfStream() {
        if (handledEndOfStream) return
        val output = output ?: run {
            handledEndOfStream = true
            drained = true
            return
        }
        val remaining = pendingOutput ?: buildEndOfStreamTail()
        if (remaining != null) {
            val accepted = output.write(remaining, remaining.remaining() / outputFrameBytes)
            if (accepted < 0) {
                releaseOutput()
                handledEndOfStream = true
                drained = true
                return
            }
            writtenFrames += accepted
            if (remaining.hasRemaining()) {
                pendingOutput = remaining
                return
            }
            pendingOutput = null
        }
        // 排空必需，不等送完切歌会吃掉尾巴
        // 排空前先恢复送流——暂停期间环只进不出
        output.setPaused(false)
        output.drain()
        // 排空后停送，不关流，免得切歌顿挫；此后不再有真实音频，也就没有可闻内容
        silentHold = true
        output.setPaused(true)
        handledEndOfStream = true
        drained = true
    }

    /**
     * 曲末最后一段 PCM，设备子槽口径。
     * 裁剪滞留要照常放出；重采样器还压着滤波器尾部，一并补零吐尽。
     */
    private fun buildEndOfStreamTail(): ByteBuffer? {
        if (tailBuilt) return null
        tailBuilt = true
        val format = checkNotNull(inputFormat)
        val released = trimmer?.onEndOfStream()
        val resampler = resampler
        if (resampler == null) {
            return released?.takeIf { it.hasRemaining() }?.let { convert(it, format) }
        }
        val resampled = resampledFormat ?: return null
        // convert 复用同一块转换缓冲，两段须当次拷走
        val pieces = ArrayList<ByteArray>(2)
        fun attach(chunk: ByteBuffer) {
            if (!chunk.hasRemaining()) return
            val copy = ByteArray(chunk.remaining())
            chunk.get(copy)
            pieces += copy
        }
        if (released != null && released.hasRemaining()) {
            attach(convert(resampler.process(released), resampled))
        }
        attach(convert(resampler.drain(), resampled))
        val total = pieces.sumOf { it.size }
        if (total == 0) return null
        val merged = ByteBuffer.allocateDirect(total).order(ByteOrder.nativeOrder())
        pieces.forEach { merged.put(it) }
        merged.flip()
        return merged
    }

    override fun isEnded(): Boolean = output == null || (handledEndOfStream && !hasPendingData())

    /**
     * 是否仍有已写出而未送出的数据。
     * 取原生层真实帧数，不取提交量；手里握着的余量也算待播。
     */
    override fun hasPendingData(): Boolean {
        val output = output ?: return false
        if (pendingOutput != null) return true
        if (drained) return false
        // 先刷进度再判暂停，读真实存量
        val played = progressFrames(output)
        return paused || writtenFrames > played
    }

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long {
        val output = output ?: return AudioSink.CURRENT_POSITION_NOT_SET
        if (checkpoints.isEmpty()) return AudioSink.CURRENT_POSITION_NOT_SET
        // 上限只钳输出位置，媒体时间含渲染器偏移；位置按写出采样率换算，重采样不改变时长
        val outputPositionUs = minOf(
            framesToDurationUs(progressFrames(output), sampleRate),
            framesToDurationUs(writtenFrames, sampleRate),
        )
        var checkpoint = checkpoints.first()
        while (checkpoints.size > 1 && outputPositionUs >= checkpoints[1].outputPositionUs) {
            checkpoints.removeFirst()
            checkpoint = checkpoints.first()
        }
        val playoutDeltaUs = outputPositionUs - checkpoint.outputPositionUs
        return checkpoint.mediaTimeUs +
            PcmConversion.mediaDurationForPlayoutDuration(playoutDeltaUs, checkpoint.speed)
    }

    // 休眠上界取设备侧可积压的总时长（环 + 在飞段），与平台路径同口径
    override fun getAudioTrackBufferSizeUs(): Long {
        val output = output ?: return C.TIME_UNSET
        if (output.sampleRate <= 0) return C.TIME_UNSET
        return PcmConversion.sampleCountToDurationUs(output.capacityFrames.toLong(), output.sampleRate)
    }

    /**
     * 音量在本层打包处施加。
     * 绕开混音器后软件音量是唯一手段。
     */
    override fun setVolume(volume: Float) {
        this.volume = volume
    }

    // 不支持静音跳过，仅记录开关
    override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) {
        this.skipSilenceEnabled = skipSilenceEnabled
    }

    override fun getSkipSilenceEnabled(): Boolean = skipSilenceEnabled

    // 变速已移除，保持默认参数，不接受外部调速
    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) = Unit

    override fun getPlaybackParameters(): PlaybackParameters = PlaybackParameters.DEFAULT

    override fun setAudioAttributes(audioAttributes: AudioAttributes) {
        this.audioAttributes = audioAttributes
    }

    override fun getAudioAttributes(): AudioAttributes = audioAttributes

    // 本流不经平台音频会话，会话号无处可用，只记名接收
    override fun setAudioSessionId(audioSessionId: Int) = Unit

    // 音效挂平台音频会话，本流不经过，只记名不施加
    override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) = Unit

    // 隧道本路径不支持，启用即拒绝；关闭按空操作
    override fun enableTunnelingV21() = throw UnsupportedOperationException("USB 独占输出不支持隧道")

    override fun disableTunneling() = Unit

    // 本类自带输出实现，不经媒体3 输出提供者，空操作
    override fun setAudioOutputProvider(audioProvider: androidx.media3.exoplayer.audio.AudioOutputProvider) = Unit

    /**
     * 读一次原生进度，留下计数供播放侧取用。
     * 须在播放线程调用，句柄也在该线程释放。
     */
    private fun progressFrames(output: UsbIsoOutput): Long = statsOf(output).framesPlayed

    /**
     * 原生进度快照。
     *
     * media3 每轮渲染都会问 hasPendingData、getCurrentPositionUs、isEnded 各一次（间隔下限 10ms），
     * 而三者的答案在几毫秒内不会变。故按 [SNAPSHOT_INTERVAL_MS] 取一次共用，省掉反复过 JNI。
     */
    private fun statsOf(output: UsbIsoOutput): UsbIsoOutput.Stats {
        val nowMs = clock.elapsedRealtime()
        val cached = snapshot
        if (cached != null && nowMs - snapshotAtMs < SNAPSHOT_INTERVAL_MS) return cached
        val fresh = output.stats()
        snapshot = fresh
        snapshotAtMs = nowMs
        return fresh
    }

    /**
     * 建起等时输出，失败抛可恢复异常。
     * 一次失败就重设备用设置再建一次。
     */
    private fun ensureOutput(): UsbIsoOutput {
        output?.let { return it }
        val active = checkNotNull(dac) { "建输出前必须先 configure" }
        val selected = checkNotNull(plan) { "建输出前必须先 configure" }
        val created = openOutput(active, selected.format)
            ?: rebuildOutput(active, selected.format)
            ?: throw AudioSink.InitializationException(
                "等时输出建立失败",
                PlatformAudioTrack.STATE_UNINITIALIZED,
                checkNotNull(inputFormat),
                /* isRecoverable= */ true,
                /* cause= */ null,
            )
        output = created
        snapshot = null
        // 新流的第一个块直接从当前目标增益起步，不从旧流的值爬过来
        appliedGain = targetGain()
        // 首次写入可能早于渲染器下发 play，故同步启停
        created.setPaused(paused || silentHold)
        listener.onAudioTrackInitialized(trackConfigOf(created))
        return created
    }

    private fun openOutput(active: UsbExclusiveDac, selected: UsbAudioOutputFormat): UsbIsoOutput? =
        UsbIsoOutput.create(active.fileDescriptor, selected, sampleRate)

    /** 重设备用设置再建一次；就绪都做不成就不再建 */
    private fun rebuildOutput(active: UsbExclusiveDac, selected: UsbAudioOutputFormat): UsbIsoOutput? =
        if (active.prepareStream(selected, sampleRate)) openOutput(active, selected) else null

    /**
     * 上报音频轨配置，面板与延迟采集靠它。
     */
    private fun trackConfigOf(output: UsbIsoOutput): AudioSink.AudioTrackConfig =
        AudioSink.AudioTrackConfig(
            encodingForSubslot(output.subslotBytes),
            output.sampleRate,
            outputChannelMask,
            /* tunneling= */ false,
            /* offload= */ false,
            output.bufferFrames * outputFrameBytes,
        )

    private fun releaseOutput() = dropStream()

    /**
     * 拆掉当前等时流。
     *
     * 先把环内未送出的数据作废，再停流：在飞那一段（一个 64ms 的在飞段）由内核按服务间隔送完，
     * 端点因此不会在数据半途被掐断；环里那几百毫秒本来就没人听了，等它排空纯属白等。
     */
    private fun dropStream() {
        val current = output ?: return
        // 换档前先把淡出尾巴送进 URB：直接停机就把它连根丢掉，阶跃照旧。
        // 已暂停时暂停那一刻已触发起坡，不必再触发
        if (!paused) current.setPaused(true)
        current.waitFadeSubmitted(FADE_SUBMIT_TIMEOUT_MS)
        current.flushRing()
        current.stop()
        current.close()
        output = null
        listener.onAudioTrackReleased(trackConfigOf(current))
    }

    /**
     * 裁剪后再按设备子槽打包。
     * 无编码器延迟与填充时裁剪原样返回入参，整型零拷贝直送不受影响。
     */
    private fun convertTrimmed(source: ByteBuffer, format: Format): ByteBuffer {
        val trimmed = trimmer?.trim(source) ?: source
        if (!trimmed.hasRemaining()) return trimmed
        val resampler = resampler
        val resampled = resampledFormat
        if (resampler == null || resampled == null) return convert(trimmed, format)
        // 设备接不下源采样率：先搬到它的档位，再按浮点源打包
        return convert(resampler.process(trimmed), resampled)
    }

    /**
     * 按设备子槽打包整块，末尾余字节跳过。
     *
     * 音量在这里以浮点施加，块内从 [appliedGain] 线性走到本块目标：块边界的增益跳变是 zipper 的直接成因，
     * 摊到块内只留下斜率变化。目标按块重读，故播放器音量与应用档位的变化都会在下一块内走完。
     */
    private fun convert(source: ByteBuffer, format: Format): ByteBuffer {
        val bytesPerSample = PcmConversion.frameSize(format.pcmEncoding, 1)
        val target = targetGain()
        val from = appliedGain
        appliedGain = target
        // 源排布已是设备排布（整型同宽）且全程恰好满幅：原样直送，既不做归一化往返，也不占转换缓冲。
        // 这一条让整型同宽时逐位无损，而不只是走一遍浮点再回来。
        // 判据必须是等于 1 而非不小于：曲目增益可能大于 1，那种情况必须走缩放。
        // 直送要求直接缓冲（原生侧按地址取数），堆缓冲仍走转换
        if (from == 1f && target == 1f && subslotBytes == bytesPerSample && source.isDirect &&
            isDeviceOrderedInteger(format.pcmEncoding)
        ) {
            return source
        }
        val output = scratchBuffer(source.remaining() / bytesPerSample * subslotBytes)
        packToSubslot(
            source = source,
            output = output,
            pcmEncoding = format.pcmEncoding,
            subslotBytes = subslotBytes,
            frameBytes = PcmConversion.frameSize(format.pcmEncoding, format.channelCount),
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

    /**
     * 线性增益 = 播放器音量 × 应用音量 × 曲目增益。
     * 满幅时打包器不缩放；曲目增益可越过 1，上限由峰值与 [MAX_PCM_GAIN] 兜住。
     */
    private fun targetGain(): Float =
        (volume * appVolume() * trackGain()).coerceIn(0f, MAX_PCM_GAIN)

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

    private fun framesToDurationUs(frames: Long, sampleRate: Int): Long {
        if (sampleRate <= 0) return 0
        return PcmConversion.sampleCountToDurationUs(frames, sampleRate)
    }

    /** 可积压的总时长：存量与容量按同一口径统计，满灌时两者相等 */
    private fun capacityMillis(output: UsbIsoOutput): Long =
        PcmConversion.sampleCountToDurationUs(output.capacityFrames.toLong(), output.sampleRate) / 1000

    /** 按秒读欠载计数并上报，与平台路径走同一个 onUnderrun */
    private fun reportUnderruns(output: UsbIsoOutput) {
        val nowMs = clock.elapsedRealtime()
        if (lastStatsMs != 0L && nowMs - lastStatsMs < STATS_INTERVAL_MS) return
        lastStatsMs = nowMs
        val stats = output.stats()

        // 首次推进后报一次：渲染侧据此才肯按容量折半延长睡眠，否则一直按默认节拍唤醒，
        // 每次都要在 write 里耗掉预算，getAudioTrackBufferSizeUs 也就白报
        if (!positionAdvancingReported && stats.framesPlayed > 0) {
            positionAdvancingReported = true
            listener.onPositionAdvancing(nowMs)
        }

        if (stats.underruns != lastReportedUnderruns) {
            val bufferSizeMs = capacityMillis(output)
            val sinceLastFeedMs = (nowMs - lastFedMs).coerceAtLeast(0)
            lastReportedUnderruns = stats.underruns
            listener.onUnderrun(
                /* bufferSize= */ output.capacityFrames * outputFrameBytes,
                /* bufferSizeMs= */ bufferSizeMs,
                /* elapsedSinceLastFeedMs= */ sinceLastFeedMs,
            )
        }
    }

    /** 媒体时间锚点，换算时按速率外推 */
    private class PositionCheckpoint(
        val mediaTimeUs: Long,
        val outputPositionUs: Long,
        val speed: Float,
    )

    private companion object {
        /** 渲染器尚未接管回调时的出口，事件不外泄 */
        val SILENT_LISTENER = object : AudioSink.Listener {
            override fun onPositionDiscontinuity() = Unit

            override fun onUnderrun(
                bufferSize: Int,
                bufferSizeMs: Long,
                elapsedSinceLastFeedMs: Long,
            ) = Unit

            override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) = Unit
        }
    }
}

/**
 * 解码输出位深，仅在源位深未知时兜底。
 * 浮点按 24 位计：取 32 会挡掉大量 24 位解码器。
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun sourceBitDepthOf(pcmEncoding: Int): Int = when (pcmEncoding) {
    C.ENCODING_PCM_8BIT -> 8
    C.ENCODING_PCM_16BIT -> 16
    C.ENCODING_PCM_24BIT -> 24
    C.ENCODING_PCM_32BIT -> 32
    C.ENCODING_PCM_FLOAT -> 24
    // 重采样交出的双精度没有量化台阶，按 32 位口径参与打包判定
    C.ENCODING_PCM_DOUBLE -> 32
    else -> 0
}

/** 子槽宽度对应的平台编码，供音频信息面板展示 */
private fun encodingForSubslot(subslotBytes: Int): Int = when (subslotBytes) {
    1 -> C.ENCODING_PCM_8BIT
    2 -> C.ENCODING_PCM_16BIT
    3 -> C.ENCODING_PCM_24BIT
    else -> C.ENCODING_PCM_32BIT
}

/**
 * 是否为「与设备子槽排布一致」的整型编码，即小端整型。
 *
 * 8 位不含在内：平台按无符号偏移码表示，设备子槽是补码，必须转换。
 */
private fun isDeviceOrderedInteger(pcmEncoding: Int): Boolean = when (pcmEncoding) {
    C.ENCODING_PCM_16BIT, C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT -> true
    else -> false
}
