package com.yichao.evilgodxu.ui.component

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import androidx.compose.ui.graphics.toArgb
import androidx.media3.common.Player
import com.yichao.evilgodxu.data.cache.CacheCategory
import com.yichao.evilgodxu.data.cache.CacheInventory
import com.yichao.evilgodxu.data.music.metadata.CoverCacheStats
import com.yichao.evilgodxu.data.music.metadata.CoverLoadLedger
import com.yichao.evilgodxu.data.music.metadata.EmbeddedCoverCache
import com.yichao.evilgodxu.data.music.metadata.LargeCoverStore
import com.yichao.evilgodxu.data.music.metadata.SystemThumbnailCache
import com.yichao.evilgodxu.data.music.playback.AudioChainLedger
import com.yichao.evilgodxu.data.music.playback.MusicPlaybackState
import com.yichao.evilgodxu.data.music.playback.OutputEncoding
import com.yichao.evilgodxu.data.music.playback.UsbExclusiveDeviceInfo
import com.yichao.evilgodxu.data.music.playback.usb.UsbAudioCapabilities
import com.yichao.evilgodxu.utils.ignoreFailure
import java.util.Locale

// 采样周期与结算窗口同频，面板与日志都是这一档
internal const val FLOW_MONITOR_INTERVAL_MS = 500L

/** 面板与日志共用的一次采样 */
internal data class MonitorSample(
    val render: FlowMetrics?,
    val lyrics: LyricRenderMetrics?,
    // 两条渲染链路各有自己的帧龄口径：背景按时钟，歌词按最近一次绘制
    val renderFrameAge: FrameAge,
    val lyricFrameAge: FrameAge,
    val refreshRate: Float,
    val screen: String,
    val transport: TransportState,
    val audio: AudioChainSample,
    val cache: CacheSample,
    val memory: AppMemorySample,
)

/** 播放器传输状态：缓冲与结束优先，暂停与播放由起播意图判定 */
internal enum class TransportState { Playing, Buffering, Paused, Ended, Idle, Unknown }

/** 播放链路：源格式、解码到写出的两端，以及环内水位与欠载 */
internal data class AudioChainSample(
    val sourceFormat: String,
    val sourceBitDepth: Int,
    val sourceRate: Int,
    val decoder: String,
    /** 解码流：编码/声道/位深/采样率 */
    val decodedStream: String,
    /** 输出流：编码/声道/位深/采样率 */
    val writtenStream: String,
    val exclusive: Boolean,
    val outputRate: Int,
    // 源速率与输出速率不同即经过重采样；未知为 null
    val resampled: Boolean?,
    val bufferedMs: Long,
    val capacityMs: Long,
    val feedAgoMs: Long,
    val underruns: Long,
    val lastUnderrunBufferMs: Long,
    val lastUnderrunFeedAgoMs: Long,
    val device: OutputDeviceSample,
)

/** 输出设备：档位、声道与支持的编码 */
internal data class OutputDeviceSample(
    val kind: OutputKind,
    val name: String,
    val channels: Int,
    val sampleRates: List<Int>,
    val encodings: List<String>,
    /** 能力取自设备声明还是平台上报 */
    val source: OutputCapabilitySource,
)

/** 能力口径：USB 描述符声明比平台动态混音端口更接近设备真实能力 */
internal enum class OutputCapabilitySource { Descriptor, Platform }

internal enum class OutputKind { Usb, Bluetooth, Speaker, Wired, Other }

/** 单个内存封面缓存：当前占用与容量上限 */
internal data class CoverMemorySample(
    val stats: CoverCacheStats,
    /** 字节上限，0 表示按条数限制 */
    val maxBytes: Int = 0,
    /** 条数上限，0 表示按字节限制 */
    val maxCount: Int = 0,
)

/** 应用自身缓存占用（cacheDir）：总量与已归类的产出 */
internal data class AppCacheSample(
    /** 封面落盘 */
    val imageBytes: Long,
    /** 中转文件 */
    val tempBytes: Long,
    /** cacheDir 合计 */
    val totalBytes: Long,
) {
    /** 未归类部分，用合计减已分类 */
    val otherBytes: Long get() = (totalBytes - imageBytes - tempBytes).coerceAtLeast(0L)

    companion object {
        val Unknown = AppCacheSample(imageBytes = -1, tempBytes = -1, totalBytes = -1)
    }
}

/**
 * 统计应用自身缓存；只走 cacheDir 一处，不碰下载的音频
 * 遍历目录为阻塞 IO，须在 IO 线程且低频调用
 */
internal fun sampleAppCache(context: Context): AppCacheSample = AppCacheSample(
    imageBytes = CacheInventory.usageOf(context, CacheCategory.IMAGE)?.sizeBytes ?: 0L,
    tempBytes = CacheInventory.usageOf(context, CacheCategory.TEMP_FILE)?.sizeBytes ?: 0L,
    totalBytes = CacheInventory.sizeOf(context.cacheDir),
)

/**
 * 应用运行内存：PSS 含位图等本地内存，比堆更能反映真实占用
 * 读 /proc 自述数据，与缓存统计同频在 IO 线程采样
 */
internal data class AppMemorySample(
    /** 进程实际驻留的物理内存 */
    val pssBytes: Long,
    val heapUsedBytes: Long,
    val heapMaxBytes: Long,
) {
    companion object {
        val Unknown = AppMemorySample(pssBytes = -1, heapUsedBytes = -1, heapMaxBytes = -1)
    }
}

internal fun sampleAppMemory(): AppMemorySample {
    val info = Debug.MemoryInfo()
    Debug.getMemoryInfo(info)
    val runtime = Runtime.getRuntime()
    return AppMemorySample(
        pssBytes = info.totalPss.toLong() * 1024L,
        heapUsedBytes = runtime.totalMemory() - runtime.freeMemory(),
        heapMaxBytes = runtime.maxMemory(),
    )
}

/** 缓存占用：内存按档分列，落盘按产出细分 */
internal data class CacheSample(
    val systemThumbnail: CoverMemorySample,
    val embeddedThumbnail: CoverMemorySample,
    val large: CoverMemorySample,
    val appCache: AppCacheSample,
    /** 封面解码累计 */
    val ledger: CoverLoadLedger.Stats,
)

/** 取一次全链路采样：渲染与歌词取发布口，播放侧直接读各自账本 */
internal fun captureMonitorSample(
    context: Context,
    render: FlowMetrics?,
    lyrics: LyricRenderMetrics?,
    playback: MusicPlaybackState,
    refreshRate: Float,
    transport: TransportState,
    appCache: AppCacheSample,
    memory: AppMemorySample,
): MonitorSample {
    val metrics = context.resources.displayMetrics
    val path = AudioChainLedger.path
    val format = playback.audioSignalPathFormat
    val exclusive = playback.usbExclusiveRoute
    val sourceRate = format?.sampleRate?.takeIf { it > 0 } ?: path?.decodedRate ?: 0
    val platformRate = platformOutputRate(context)
    val outputRate = if (exclusive) sourceRate else platformRate
    val nowUptimeMs = SystemClock.uptimeMillis()
    return MonitorSample(
        render = render,
        lyrics = lyrics,
        renderFrameAge = frameAgeOf(render, FlowMonitor.lastFrameUptimeMs, nowUptimeMs),
        lyricFrameAge = lyricFrameAgeOf(lyrics, LyricMonitor.lastFrameUptimeMs, nowUptimeMs),
        refreshRate = refreshRate,
        screen = "${metrics.widthPixels}×${metrics.heightPixels}",
        transport = transport,
        audio = AudioChainSample(
            sourceFormat = formatText(
                format?.format,
                format?.channels,
                format?.bitDepth,
                format?.sampleRate,
                format?.bitrate,
            ),
            sourceBitDepth = format?.bitDepth ?: 0,
            sourceRate = sourceRate,
            decoder = playback.audioDecoderName.orEmpty(),
            decodedStream = path?.let {
                streamText(it.decodedEncoding, it.decodedChannels, it.decodedRate)
            }.orEmpty(),
            writtenStream = path?.let {
                // 写出速率与声道沿用解码端，两处只可能换编码
                streamText(it.writtenEncoding, it.decodedChannels, it.decodedRate)
            }.orEmpty(),
            exclusive = exclusive,
            outputRate = outputRate,
            resampled = if (sourceRate > 0 && outputRate > 0) sourceRate != outputRate else null,
            bufferedMs = AudioChainLedger.bufferedMs,
            capacityMs = AudioChainLedger.capacityMs,
            feedAgoMs = AudioChainLedger.lastFeedAgoMs,
            underruns = AudioChainLedger.underruns(),
            lastUnderrunBufferMs = AudioChainLedger.lastUnderrunBufferMs,
            lastUnderrunFeedAgoMs = AudioChainLedger.lastUnderrunFeedAgoMs,
            device = probeOutputDevice(context, exclusive),
        ),
        cache = CacheSample(
            systemThumbnail = CoverMemorySample(
                stats = SystemThumbnailCache.stats(),
                maxBytes = SystemThumbnailCache.capacityBytes,
            ),
            embeddedThumbnail = CoverMemorySample(
                stats = EmbeddedCoverCache.stats(),
                maxBytes = EmbeddedCoverCache.CAPACITY_BYTES,
            ),
            large = CoverMemorySample(stats = LargeCoverStore.stats(), maxCount = LargeCoverStore.CAPACITY),
            appCache = appCache,
            ledger = CoverLoadLedger.snapshot(),
        ),
        memory = memory,
    )
}

/** 覆盖写监控日志：固定文件名，调试时拉到本地即可看最近一个窗口 */
internal fun writeMonitorLog(context: Context, sample: MonitorSample) {
    val root = context.getExternalFilesDir(null) ?: context.filesDir
    val file = java.io.File(root, "monitor/flow_monitor.log")
    ignoreFailure {
        file.parentFile?.mkdirs()
        file.writeText(sample.toLogText())
    }
}

// 日志用 ASCII 键值，便于 grep 与贴到别处比对
private fun MonitorSample.toLogText(): String {
    val window = render?.window
    val lyricWindow = lyrics?.window
    val flow = if (render?.flowEnabled == true) "on" else "off"
    val page = if (render?.pageActive == true) "active" else "idle"
    return buildString {
        appendLine("# EchoTide flow monitor, rewritten every ${FLOW_MONITOR_INTERVAL_MS}ms")
        appendLine("device=${Build.MODEL} android=${Build.VERSION.RELEASE} display_hz=${decimal(refreshRate)} screen=$screen")
        appendLine("flow=$flow page=$page cover=${render?.cover?.name?.lowercase() ?: "none"} loop_starts=${render?.loopStarts ?: -1}")
        appendLine(
            "fps=${window?.framesPerSecond ?: -1} interval_ms=${window?.let { decimal(it.intervalMillis) } ?: "-"} " +
                "render=${pair(window?.renderMillis, window?.renderMillisMax)} " +
                "pipeline=${pair(window?.pipelineMillis, window?.pipelineMillisMax)}",
        )
        appendLine(
            "phase_ms=${window?.phaseMillis ?: -1} frame_age=${frameAgeText(renderFrameAge)} " +
                "blur=${render?.blurRadius ?: -1} dim=${render?.dimScale?.let(::decimal) ?: "-"} " +
                "anchor=${render?.anchorHueDeg?.let(::decimal) ?: "-"} tone=${toneText(render)}",
        )
        appendLine("frame=${render?.frameSize?.let { "${it.width}x${it.height}" } ?: "-"} viewport=${render?.viewport?.let { "${it.width}x${it.height}" } ?: "-"}")
        appendLine("transport=${transport.name.lowercase()} source=${audio.sourceFormat} bit_depth=${audio.sourceBitDepth}")
        appendLine("decoder=${audio.decoder.ifEmpty { "-" }} decoded=${audio.decodedStream.ifEmpty { "-" }} written=${audio.writtenStream.ifEmpty { "-" }}")
        appendLine(
            "path=${if (audio.exclusive) "exclusive" else "mixer"} source_rate=${rateText(audio.sourceRate)} " +
                "out_rate=${rateText(audio.outputRate)} resampled=${audio.resampled?.toString() ?: "unknown"}",
        )
        appendLine(
            "buffer_ms=${audio.bufferedMs}/${audio.capacityMs} " +
                "feed_ago_ms=${audio.feedAgoMs} underrun=${audio.underruns} " +
                "last_underrun=${audio.lastUnderrunBufferMs}/${audio.lastUnderrunFeedAgoMs}",
        )
        appendLine(
            "output=${audio.device.kind.name.lowercase()} caps=${audio.device.source.name.lowercase()} " +
                "name=${audio.device.name.ifEmpty { "-" }} " +
                "channels=${audio.device.channels} rates=${audio.device.sampleRates.joinToString("/") { it.toString() }} " +
                "encodings=${audio.device.encodings.joinToString("/").ifEmpty { "-" }}",
        )
        appendLine(
            "cover_system=${byteText(cache.systemThumbnail.stats.bytes.toLong())}/${byteText(cache.systemThumbnail.maxBytes.toLong())} " +
                "cover_embedded=${byteText(cache.embeddedThumbnail.stats.bytes.toLong())}/${byteText(cache.embeddedThumbnail.maxBytes.toLong())} " +
                "cover_large=${byteText(cache.large.stats.bytes.toLong())}/${cache.large.maxCount}",
        )
        appendLine(
            "app_cache=${byteTextOrDash(cache.appCache.totalBytes)} " +
                "image=${byteTextOrDash(cache.appCache.imageBytes)} " +
                "temp=${byteTextOrDash(cache.appCache.tempBytes)} " +
                "other=${byteTextOrDash(cache.appCache.otherBytes)}",
        )
        appendLine(
            "app_memory_pss=${byteTextOrDash(memory.pssBytes)} " +
                "heap=${byteTextOrDash(memory.heapUsedBytes)}/${byteTextOrDash(memory.heapMaxBytes)}",
        )
        appendLine(
            "decode_total=${cache.ledger.decodes} avg_ms=${decimal(cache.ledger.millisPerDecode)} " +
                "hit_rate=${percentText(cache.ledger.hitRate)} hit_total=${cache.ledger.cacheHits}",
        )
        appendLine(
            "lyric_fill=${lyricFillText(lyrics?.state?.fill)} " +
                "line=${lyrics?.state?.activeIndex ?: -1}/${lyrics?.state?.lineCount ?: -1} " +
                "advance=${lyricAdvanceText(lyrics?.state?.advance)} loops=${lyrics?.state?.loopStarts ?: -1}",
        )
        appendLine(
            "lyric_fps=${lyricWindow?.framesPerSecond ?: -1} " +
                "interval_ms=${lyricWindow?.let { decimal(it.intervalMillis) } ?: "-"} " +
                "draw=${pair(lyricWindow?.drawMillis, lyricWindow?.drawMillisMax)} " +
                "paint=${pair(lyricWindow?.paintMillis, lyricWindow?.paintMillisMax)}",
        )
        appendLine(
            "lyric_frame_age=${frameAgeText(lyricFrameAge)} position_ms=${lyrics?.state?.positionMs ?: -1} " +
                "chars=${lyrics?.state?.lineChars ?: -1} words=${lyrics?.state?.lineWords ?: -1} " +
                "rows=${lyrics?.state?.visibleLines ?: -1}/${lyrics?.state?.composedRows ?: -1}",
        )
        appendLine(
            "lyric_style font_sp=${lyrics?.state?.fontSizeSp?.let(::decimal) ?: "-"} " +
                "spacing_dp=${lyrics?.state?.lineSpacingDp?.let(::decimal) ?: "-"} " +
                "slot_px=${lyrics?.state?.slotHeightPx ?: -1} " +
                "viewport=${lyrics?.state?.viewport?.let { "${it.width}x${it.height}" } ?: "-"}",
        )
    }
}

// 帧龄三态落到日志：静止与无帧都不是一个毫秒数，不能混进读数
private fun frameAgeText(age: FrameAge): String = when (age) {
    is FrameAge.Rolling -> "${age.millis}ms"
    FrameAge.Still -> "still"
    FrameAge.None -> "none"
}

// 日志键值保持 ASCII，面板另有一套本地化文案
private fun lyricFillText(fill: LyricFillMode?): String = when (fill) {
    LyricFillMode.WordTimed -> "word_timed"
    LyricFillMode.LineTimed -> "line_timed"
    LyricFillMode.WholeLine -> "whole_line"
    LyricFillMode.Empty -> "empty"
    null -> "none"
}

private fun lyricAdvanceText(advance: LyricAdvance?): String = when (advance) {
    LyricAdvance.Following -> "following"
    LyricAdvance.Paused -> "paused"
    LyricAdvance.Hidden -> "hidden"
    null -> "none"
}

/**
 * 传输状态：必须由主线程读取，MediaController 的方法只认它自己的线程
 * 采样在后台拼装，这一步由调用方先取好再传进去
 */
internal fun transportOf(playback: MusicPlaybackState): TransportState {
    val controller = playback.mediaController ?: return TransportState.Unknown
    return when (controller.playbackState) {
        Player.STATE_BUFFERING -> TransportState.Buffering
        Player.STATE_ENDED -> TransportState.Ended
        Player.STATE_IDLE -> TransportState.Idle
        else -> if (controller.playWhenReady) TransportState.Playing else TransportState.Paused
    }
}

// 媒体播放属性：与播放器自身申请的一致，才能取到同一条路由
private val PLAYBACK_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_MEDIA)
    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
    .build()

private val USB_OUTPUT_TYPES = setOf(
    AudioDeviceInfo.TYPE_USB_DEVICE,
    AudioDeviceInfo.TYPE_USB_HEADSET,
    AudioDeviceInfo.TYPE_USB_ACCESSORY,
)

private val BLUETOOTH_OUTPUT_TYPES = setOf(
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_BLE_SPEAKER,
    AudioDeviceInfo.TYPE_BLE_BROADCAST,
    AudioDeviceInfo.TYPE_HEARING_AID,
)

private val WIRED_OUTPUT_TYPES = setOf(
    AudioDeviceInfo.TYPE_WIRED_HEADSET,
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
)

// 系统策略选出的输出设备；USB 优先用描述符声明，平台只报动态混音端口
private fun probeOutputDevice(context: Context, exclusive: Boolean): OutputDeviceSample {
    val audioManager = context.getSystemService(AudioManager::class.java)
    val devices = runCatching {
        audioManager?.getAudioDevicesForAttributes(PLAYBACK_ATTRIBUTES)
    }.getOrNull().orEmpty()
    val device = devices.firstOrNull { it.isSink } ?: return exclusiveUsbDevice(exclusive)
    val kind = kindOf(device.type)
    val name = device.productName?.toString()?.takeIf { it.isNotBlank() }.orEmpty()
    if (kind == OutputKind.Usb) {
        // 独占期间读到的声明常驻，取不到才退回平台
        UsbAudioCapabilities.remembered(name)?.let { return declaredDevice(kind, name, it) }
    }
    return OutputDeviceSample(
        kind = kind,
        name = name,
        channels = device.channelCounts.firstOrNull() ?: 0,
        sampleRates = device.sampleRates.filter { it > 0 }.distinct().sorted(),
        encodings = runCatching { audioManager?.getSupportedMixerAttributes(device) }
            .getOrNull()
            .orEmpty()
            .map { encodingText(it.format.encoding) }
            .filter { it != UNKNOWN_ENCODING }
            .distinct(),
        source = OutputCapabilitySource.Platform,
    )
}

// 独占期间设备已离开平台，能力与名称只能由接管方给出
private fun exclusiveUsbDevice(exclusive: Boolean): OutputDeviceSample {
    val declared = UsbAudioCapabilities.remembered(null)
    if (declared != null) return declaredDevice(OutputKind.Usb, declared.name, declared)
    return OutputDeviceSample(
        kind = if (exclusive) OutputKind.Usb else OutputKind.Other,
        name = "",
        channels = 0,
        sampleRates = emptyList(),
        encodings = emptyList(),
        source = OutputCapabilitySource.Platform,
    )
}

// 描述符声明：位深折算成与平台同名的短标签，两处读数可直接对照
private fun declaredDevice(
    kind: OutputKind,
    name: String,
    declared: UsbExclusiveDeviceInfo,
): OutputDeviceSample = OutputDeviceSample(
    kind = kind,
    name = declared.name.ifBlank { name },
    channels = declared.channelCount ?: 0,
    sampleRates = declared.supportedSampleRates,
    encodings = declared.supportedEncodings.map(::outputEncodingText),
    source = OutputCapabilitySource.Descriptor,
)

private fun outputEncodingText(encoding: OutputEncoding): String = when (encoding) {
    OutputEncoding.PCM_8BIT -> "PCM_8"
    OutputEncoding.PCM_16BIT -> "PCM_16"
    OutputEncoding.PCM_24BIT -> "PCM_24"
    OutputEncoding.PCM_32BIT -> "PCM_32"
    OutputEncoding.PCM_FLOAT -> "FLOAT"
}

private fun kindOf(type: Int): OutputKind = when {
    type in USB_OUTPUT_TYPES -> OutputKind.Usb
    type in BLUETOOTH_OUTPUT_TYPES -> OutputKind.Bluetooth
    type in WIRED_OUTPUT_TYPES -> OutputKind.Wired
    type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER || type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE ->
        OutputKind.Speaker
    else -> OutputKind.Other
}

// 主输出 HAL 速率：混音路径的写出速率，与源速率不同即经过重采样
private fun platformOutputRate(context: Context): Int =
    runCatching {
        context.getSystemService(AudioManager::class.java)
            ?.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)
    }.getOrNull()?.toIntOrNull()?.takeIf { it > 0 } ?: 0

private const val UNKNOWN_ENCODING = "?"

private fun encodingText(encoding: Int): String = when (encoding) {
    AudioFormat.ENCODING_PCM_8BIT -> "PCM_8"
    AudioFormat.ENCODING_PCM_16BIT -> "PCM_16"
    AudioFormat.ENCODING_PCM_24BIT_PACKED -> "PCM_24"
    AudioFormat.ENCODING_PCM_32BIT -> "PCM_32"
    AudioFormat.ENCODING_PCM_FLOAT -> "FLOAT"
    else -> UNKNOWN_ENCODING
}

/** 流描述：编码/声道/位深/采样率四段固定，便于逐项比对 */
private fun streamText(encoding: Int, channels: Int, rate: Int): String = listOf(
    encodingText(encoding),
    "${channels}ch",
    "${encodingBitDepth(encoding)}bit",
    rateText(rate),
).joinToString("/")

// 编码常量折算每样本位深，未知为 0
private fun encodingBitDepth(encoding: Int): Int = when (encoding) {
    AudioFormat.ENCODING_PCM_8BIT -> 8
    AudioFormat.ENCODING_PCM_16BIT -> 16
    AudioFormat.ENCODING_PCM_24BIT_PACKED -> 24
    AudioFormat.ENCODING_PCM_32BIT, AudioFormat.ENCODING_PCM_FLOAT -> 32
    else -> 0
}

// 源文件描述与解码流/输出流同序：编码/声道/位深/采样率/码率
private fun formatText(
    format: String?,
    channels: Int?,
    bitDepth: Int?,
    sampleRate: Int?,
    bitrate: Int?,
): String = listOfNotNull(
    format?.uppercase(Locale.US)?.removePrefix("AUDIO/"),
    channels?.takeIf { it > 0 }?.let { "${it}ch" },
    bitDepth?.takeIf { it > 0 }?.let { "${it}bit" },
    sampleRate?.let(::rateText),
    bitrate?.let { "${it}kbps" },
).joinToString("/").ifEmpty { "-" }

// 整千按整数显示，44.1k 这类保留一位
internal fun rateText(rate: Int): String = when {
    rate <= 0 -> "-"
    rate % 1000 == 0 -> "${rate / 1000}kHz"
    else -> String.format(Locale.US, "%.1fkHz", rate / 1000f)
}

private fun pair(average: Float?, peak: Float?): String =
    if (average == null || peak == null) "-" else "${decimal(average)}/${decimal(peak)}ms"

private fun toneText(render: FlowMetrics?): String =
    render?.tone?.let { String.format(Locale.US, "#%06X", 0xFFFFFF and it.toArgb()) } ?: "-"

// 与面板同一位数，避免两处读数不一致
internal fun decimal(value: Float): String = String.format(Locale.US, "%.1f", value)

// 比例统一折成百分比，保留一位小数
internal fun percentText(ratio: Float): String = String.format(Locale.US, "%.1f%%", ratio * 100f)

internal fun byteText(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1fMB", bytes / 1024f / 1024f)
    bytes >= 1024L -> String.format(Locale.US, "%.0fKB", bytes / 1024f)
    else -> "${bytes}B"
}

// 磁盘统计是低频补采，尚未出结果时留空
private fun byteTextOrDash(bytes: Long): String = if (bytes >= 0) byteText(bytes) else "-"
