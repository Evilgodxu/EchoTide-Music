package com.yichao.evilgodxu.ui.component

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.graphics.toArgb
import androidx.media3.common.Player
import com.yichao.evilgodxu.data.music.metadata.CoverCacheStats
import com.yichao.evilgodxu.data.music.metadata.CoverLoadLedger
import com.yichao.evilgodxu.data.music.metadata.EmbeddedCoverCache
import com.yichao.evilgodxu.data.music.metadata.SystemThumbnailCache
import com.yichao.evilgodxu.data.music.playback.AudioChainLedger
import com.yichao.evilgodxu.data.music.playback.MusicPlaybackState
import java.util.Locale

// 采样周期与结算窗口同频，面板与日志都是这一档
internal const val FLOW_MONITOR_INTERVAL_MS = 500L

/** 面板与日志共用的一次采样 */
internal data class MonitorSample(
    val render: FlowMetrics?,
    // 最近一帧距今，负数表示从未出帧
    val frameAgeMs: Long,
    val refreshRate: Float,
    val screen: String,
    val transport: TransportState,
    val audio: AudioChainSample,
    val cover: CoverSample,
)

/** 播放器传输状态：缓冲与结束优先，暂停与播放由起播意图判定 */
internal enum class TransportState { Playing, Buffering, Paused, Ended, Idle, Unknown }

/** 播放链路：源格式、解码到写出的两端，以及环内水位与欠载 */
internal data class AudioChainSample(
    val sourceFormat: String,
    val sourceBitDepth: Int,
    val sourceRate: Int,
    val decoder: String,
    val decodedRate: Int,
    val decodedChannels: Int,
    val decodedEncoding: String,
    val writtenEncoding: String,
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
)

internal enum class OutputKind { Usb, Bluetooth, Speaker, Wired, Other }

/** 封面预取：驻留规模、本窗口增量与全程均值 */
internal data class CoverSample(
    val cache: CoverCacheStats,
    val window: CoverLoadLedger.Window,
    val lifetime: CoverLoadLedger.Window,
)

/** 取一次全链路采样：渲染取发布口，播放侧直接读各自账本 */
internal fun captureMonitorSample(
    context: Context,
    render: FlowMetrics?,
    playback: MusicPlaybackState,
    refreshRate: Float,
    transport: TransportState,
): MonitorSample {
    val metrics = context.resources.displayMetrics
    val path = AudioChainLedger.path
    val format = playback.audioSignalPathFormat
    val exclusive = playback.usbExclusiveRoute
    val sourceRate = format?.sampleRate?.takeIf { it > 0 } ?: path?.decodedRate ?: 0
    val platformRate = platformOutputRate(context)
    val outputRate = if (exclusive) sourceRate else platformRate
    val lastFrameUptimeMs = render?.lastFrameUptimeMs ?: NO_FRAME_UPTIME
    return MonitorSample(
        render = render,
        frameAgeMs = if (lastFrameUptimeMs == NO_FRAME_UPTIME) {
            -1L
        } else {
            SystemClock.uptimeMillis() - lastFrameUptimeMs
        },
        refreshRate = refreshRate,
        screen = "${metrics.widthPixels}×${metrics.heightPixels}",
        transport = transport,
        audio = AudioChainSample(
            sourceFormat = formatText(format?.format, format?.bitDepth, format?.sampleRate, format?.bitrate),
            sourceBitDepth = format?.bitDepth ?: 0,
            sourceRate = sourceRate,
            decoder = playback.audioDecoderName.orEmpty(),
            decodedRate = path?.decodedRate ?: 0,
            decodedChannels = path?.decodedChannels ?: 0,
            decodedEncoding = encodingText(path?.decodedEncoding ?: 0),
            writtenEncoding = encodingText(path?.writtenEncoding ?: 0),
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
        cover = CoverSample(
            cache = CoverCacheStats.combine(SystemThumbnailCache.stats(), EmbeddedCoverCache.stats()),
            window = CoverLoadLedger.drain(),
            lifetime = CoverLoadLedger.lifetime(),
        ),
    )
}

/** 覆盖写监控日志：固定文件名，调试时拉到本地即可看最近一个窗口 */
internal fun writeMonitorLog(context: Context, sample: MonitorSample) {
    val root = context.getExternalFilesDir(null) ?: context.filesDir
    val file = java.io.File(root, "monitor/flow_monitor.log")
    runCatching {
        file.parentFile?.mkdirs()
        file.writeText(sample.toLogText())
    }
}

// 日志用 ASCII 键值，便于 grep 与贴到别处比对
private fun MonitorSample.toLogText(): String {
    val window = render?.window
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
            "phase_ms=${window?.phaseMillis ?: -1} frame_age_ms=$frameAgeMs " +
                "blur=${render?.blurRadius ?: -1} dim=${render?.dimScale?.let(::decimal) ?: "-"} " +
                "anchor=${render?.anchorHueDeg?.let(::decimal) ?: "-"} tone=${toneText(render)}",
        )
        appendLine("frame=${render?.frameSize?.let { "${it.width}x${it.height}" } ?: "-"} viewport=${render?.viewport?.let { "${it.width}x${it.height}" } ?: "-"}")
        appendLine("transport=${transport.name.lowercase()} source=${audio.sourceFormat} bit_depth=${audio.sourceBitDepth}")
        appendLine("decoder=${audio.decoder.ifEmpty { "-" }} decoded=${audio.decodedRate}Hz/${audio.decodedChannels}ch/${audio.decodedEncoding} written=${audio.writtenEncoding}")
        appendLine(
            "path=${if (audio.exclusive) "exclusive" else "mixer"} source_rate=${rateText(audio.sourceRate)} " +
                "out_rate=${rateText(audio.outputRate)} resampled=${audio.resampled?.toString() ?: "unknown"}",
        )
        appendLine("buffer_ms=${audio.bufferedMs}/${audio.capacityMs} feed_ago_ms=${audio.feedAgoMs} underrun=${audio.underruns} last_underrun=${audio.lastUnderrunBufferMs}/${audio.lastUnderrunFeedAgoMs}")
        appendLine(
            "output=${audio.device.kind.name.lowercase()} name=${audio.device.name.ifEmpty { "-" }} " +
                "channels=${audio.device.channels} rates=${audio.device.sampleRates.joinToString("/") { it.toString() }} " +
                "encodings=${audio.device.encodings.joinToString("/").ifEmpty { "-" }}",
        )
        appendLine(
            "cover_cache=${cover.cache.count}/${byteText(cover.cache.bytes.toLong())} " +
                "decode_window=${cover.window.decodes}/${FLOW_MONITOR_INTERVAL_MS}ms " +
                "avg_ms_window=${decimal(cover.window.millisPerDecode)} " +
                "decode_total=${cover.lifetime.decodes} avg_ms_total=${decimal(cover.lifetime.millisPerDecode)} " +
                "hit_window=${cover.window.cacheHits} hit_total=${cover.lifetime.cacheHits}",
        )
    }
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

// 系统策略选出的输出设备：独占期间设备已离开系统音频，只能给出类型
private fun probeOutputDevice(context: Context, exclusive: Boolean): OutputDeviceSample {
    val audioManager = context.getSystemService(AudioManager::class.java)
    val devices = runCatching {
        audioManager?.getAudioDevicesForAttributes(PLAYBACK_ATTRIBUTES)
    }.getOrNull().orEmpty()
    val device = devices.firstOrNull { it.isSink } ?: return OutputDeviceSample(
        kind = if (exclusive) OutputKind.Usb else OutputKind.Other,
        name = "",
        channels = 0,
        sampleRates = emptyList(),
        encodings = emptyList(),
    )
    return OutputDeviceSample(
        kind = kindOf(device.type),
        name = device.productName?.toString()?.takeIf { it.isNotBlank() }.orEmpty(),
        channels = device.channelCounts.firstOrNull() ?: 0,
        sampleRates = device.sampleRates.filter { it > 0 }.distinct().sorted(),
        encodings = runCatching { audioManager?.getSupportedMixerAttributes(device) }
            .getOrNull()
            .orEmpty()
            .map { encodingText(it.format.encoding) }
            .filter { it != UNKNOWN_ENCODING }
            .distinct(),
    )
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

private fun formatText(format: String?, bitDepth: Int?, sampleRate: Int?, bitrate: Int?): String =
    listOfNotNull(
        format?.uppercase(Locale.US)?.removePrefix("AUDIO/"),
        bitDepth?.let { "${it}bit" },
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

internal fun byteText(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1fMB", bytes / 1024f / 1024f)
    bytes >= 1024L -> String.format(Locale.US, "%.0fKB", bytes / 1024f)
    else -> "${bytes}B"
}
