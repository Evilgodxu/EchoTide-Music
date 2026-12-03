package com.yichao.evilgodxu.ui.component

import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.LocalPlaybackState
import com.yichao.evilgodxu.R
import com.yichao.evilgodxu.theme.AppAlpha
import com.yichao.evilgodxu.theme.AppShape
import com.yichao.evilgodxu.theme.AppSpacing
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// 信息密集，字号取紧凑档并等宽对齐
private val FLOW_MONITOR_TEXT_SIZE = 10.sp

// 目录遍历与进程内存读取都有成本，每 10 个采样周期补采一次
private const val SLOW_SAMPLE_TICKS = 10

// 面板分页：渲染、播放链路、输出设备、封面预取各占一页，右上角切换
// 背景与歌词都属逐帧重绘，合在渲染页内分段呈现，掉帧时同一屏对照
private enum class MonitorPage(@StringRes val label: Int) {
    Render(R.string.flow_monitor_tab_render),
    Chain(R.string.flow_monitor_tab_chain),
    Output(R.string.flow_monitor_tab_output),
    Cache(R.string.flow_monitor_tab_cache),
}

/**
 * 全链路监控面板：渲染、播放链路、输出设备与缓存占用分页展示
 * 只接管竖向拖动以便避开顶部按钮，点击仍照常下传
 * 双击面板空白处关闭监控，与设置里的开关同一写入口
 * 挂在应用根容器最上层，才不会被封面等大块内容盖住
 * 开启期间每 500ms 覆盖写一份日志，供 adb 拉取比对
 */
@Composable
internal fun FlowMonitorOverlay(
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val playback = LocalPlaybackState.current
    // 面板刷新率取实际显示模式，与帧间隔互为印证
    val view = LocalView.current
    val refreshRate = remember(view) { view.display?.mode?.refreshRate ?: 0f }
    var sample by remember { mutableStateOf<MonitorSample?>(null) }
    var page by remember { mutableStateOf(MonitorPage.Render) }
    var appCache by remember { mutableStateOf(AppCacheSample.Unknown) }
    var memory by remember { mutableStateOf(AppMemorySample.Unknown) }
    LaunchedEffect(context, playback, refreshRate) {
        var tick = 0
        while (true) {
            if (tick++ % SLOW_SAMPLE_TICKS == 0) {
                withContext(Dispatchers.IO) {
                    appCache = sampleAppCache(context)
                    memory = sampleAppMemory()
                }
            }
            // 控制器只认自己的线程：先把传输状态在主线程取好，再交后台拼装
            val transport = transportOf(playback)
            val captured = withContext(Dispatchers.Default) {
                captureMonitorSample(
                    context = context,
                    render = FlowMonitor.metrics.value,
                    lyrics = LyricMonitor.metrics.value,
                    playback = playback,
                    refreshRate = refreshRate,
                    transport = transport,
                    appCache = appCache,
                    memory = memory,
                )
            }
            sample = captured
            withContext(Dispatchers.IO) { writeMonitorLog(context, captured) }
            delay(FLOW_MONITOR_INTERVAL_MS)
        }
    }
    // 拖动只往下让，且不越出屏底
    var panelHeightPx by remember { mutableIntStateOf(0) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    val containerHeightPx = LocalWindowInfo.current.containerSize.height
    val maxOffsetY = (containerHeightPx - panelHeightPx).coerceAtLeast(0).toFloat()
    Column(
        modifier = modifier
            .widthIn(max = 480.dp)
            .offset { IntOffset(0, dragOffsetY.roundToInt()) }
            .onSizeChanged { panelHeightPx = it.height }
            .clip(AppShape.Control)
            .background(Color.Black.copy(alpha = AppAlpha.FloatingSurface))
            .pointerInput(maxOffsetY) {
                detectVerticalDragGestures { change, dragAmount ->
                    change.consume()
                    dragOffsetY = (dragOffsetY + dragAmount).coerceIn(0f, maxOffsetY)
                }
            }
            // 双击关闭：只观察不消费，面板压着的顶部按钮照常可点
            // 抬手被下层消费（比如点中页签）时不计为一次轻点
            .pointerInput(onClose) {
                var lastTapUptimeMs = 0L
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    if (waitForUpOrCancellation() == null) return@awaitEachGesture
                    val now = SystemClock.uptimeMillis()
                    val isDouble =
                        now - lastTapUptimeMs <= viewConfiguration.doubleTapTimeoutMillis
                    lastTapUptimeMs = if (isDouble) 0L else now
                    if (isDouble) onClose()
                }
            }
            .padding(horizontal = 10.dp, vertical = 8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            MonitorLine(stringResource(R.string.flow_monitor_title))
            MonitorTabs(selected = page, onSelect = { page = it })
        }
        when (page) {
            MonitorPage.Render -> RenderRows(sample)
            MonitorPage.Chain -> ChainRows(sample)
            MonitorPage.Output -> OutputRows(sample)
            MonitorPage.Cache -> CacheRows(sample)
        }
    }
}

// 渲染页分两段：背景流动与歌词重绘各自逐帧重绘，谁先掉帧要能一眼对照
@Composable
private fun RenderRows(sample: MonitorSample?) {
    MonitorSection(R.string.flow_monitor_group_background, topGap = 0.dp)
    BackgroundRows(sample)
    MonitorSection(R.string.flow_monitor_group_lyrics, topGap = AppSpacing.Gap)
    LyricsRows(sample)
}

// 分段小标题：只调字色与上间距，不加分隔线，保持信息密集面板的紧凑
@Composable
private fun MonitorSection(@StringRes label: Int, topGap: Dp) {
    Text(
        text = stringResource(label),
        fontSize = FLOW_MONITOR_TEXT_SIZE,
        fontFamily = FontFamily.Monospace,
        color = Color.White.copy(alpha = AppAlpha.Disabled),
        modifier = Modifier.padding(top = topGap),
    )
}

// 各页只换内容，共用同一套行距
@Composable
private fun BackgroundRows(sample: MonitorSample?) {
    val render = sample?.render
    val window = render?.window
    val none = stringResource(R.string.flow_monitor_none)
    MonitorLine(
        stringResource(
            R.string.flow_monitor_render,
            window?.framesPerSecond?.toString() ?: none,
            window?.let { decimal(it.intervalMillis) } ?: none,
            pairText(window?.renderMillis, window?.renderMillisMax) ?: none,
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_pipeline,
            pairText(window?.pipelineMillis, window?.pipelineMillisMax) ?: none,
            frameAgeTextOf(sample?.renderFrameAge),
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_scene,
            window?.phaseMillis?.let { decimal(it / 1000f) } ?: none,
            render?.blurRadius?.toString() ?: none,
            render?.dimScale?.let(::decimal) ?: none,
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_tone,
            render?.tone?.let { String.format(Locale.US, "#%06X", 0xFFFFFF and it.toArgb()) } ?: none,
            render?.anchorHueDeg?.let { decimal(it) + "°" } ?: none,
            stringResource(coverLabelOf(render?.cover)),
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_state,
            stringResource(if (render?.flowEnabled == true) R.string.flow_monitor_on else R.string.flow_monitor_off),
            stringResource(
                if (render?.pageActive == true) R.string.flow_monitor_active else R.string.flow_monitor_idle,
            ),
            render?.loopStarts?.toString() ?: none,
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_frame,
            render?.frameSize?.let(::sizeText) ?: none,
            render?.viewport?.let(::sizeText) ?: none,
        ),
    )
}

// 歌词段与背景段同构：先读速率与耗时，再看工作量、版式与视口
@Composable
private fun LyricsRows(sample: MonitorSample?) {
    val lyrics = sample?.lyrics
    val state = lyrics?.state
    val window = lyrics?.window
    val none = stringResource(R.string.flow_monitor_none)
    MonitorLine(
        stringResource(
            R.string.flow_monitor_lyric_render,
            window?.framesPerSecond?.toString() ?: none,
            window?.let { decimal(it.intervalMillis) } ?: none,
            pairText(window?.drawMillis, window?.drawMillisMax) ?: none,
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_lyric_paint,
            pairText(window?.paintMillis, window?.paintMillisMax) ?: none,
            frameAgeTextOf(sample?.lyricFrameAge),
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_lyric_phase,
            state?.let { positionText(it.positionMs) } ?: none,
            state?.activeIndex?.toString() ?: none,
            state?.lineCount?.toString() ?: none,
            stringResource(advanceLabelOf(state?.advance)),
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_lyric_workload,
            stringResource(fillLabelOf(state?.fill)),
            state?.lineChars?.toString() ?: none,
            state?.lineWords?.toString() ?: none,
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_lyric_style,
            state?.fontSizeSp?.let(::decimal) ?: none,
            state?.lineSpacingDp?.let(::decimal) ?: none,
            state?.slotHeightPx?.toString() ?: none,
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_lyric_viewport,
            state?.viewport?.let(::sizeText) ?: none,
            state?.composedRows?.toString() ?: none,
            state?.loopStarts?.toString() ?: none,
        ),
    )
}

// 链路页回答「这一段声音经过了什么」：解码器、源文件、解码流、输出流各占一行
@Composable
private fun ChainRows(sample: MonitorSample?) {
    val audio = sample?.audio
    val none = stringResource(R.string.flow_monitor_none)
    MonitorLine(
        stringResource(R.string.flow_monitor_decoder, audio?.decoder?.ifEmpty { none } ?: none),
    )
    MonitorLine(
        stringResource(R.string.flow_monitor_source_file, audio?.sourceFormat ?: none),
    )
    MonitorLine(
        stringResource(R.string.flow_monitor_decoded_stream, audio?.decodedStream?.ifEmpty { none } ?: none),
    )
    MonitorLine(
        stringResource(R.string.flow_monitor_output_stream, audio?.writtenStream?.ifEmpty { none } ?: none),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_resample,
            audio?.let { rateText(it.sourceRate) } ?: none,
            audio?.let { rateText(it.outputRate) } ?: none,
            stringResourceOrNone(resampleLabelOf(audio?.resampled)),
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_buffer,
            audio?.bufferedMs?.takeIf { it >= 0 }?.toString() ?: none,
            audio?.capacityMs?.takeIf { it >= 0 }?.toString() ?: none,
            audio?.feedAgoMs?.takeIf { it >= 0 }?.toString() ?: none,
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_underrun,
            audio?.underruns?.toString() ?: none,
            audio?.lastUnderrunBufferMs?.takeIf { it >= 0 }?.toString() ?: none,
            audio?.lastUnderrunFeedAgoMs?.takeIf { it >= 0 }?.toString() ?: none,
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_transport,
            stringResource(transportLabelOf(sample?.transport)),
            stringResource(if (audio?.exclusive == true) R.string.flow_monitor_path_exclusive else R.string.flow_monitor_path_mixer),
        ),
    )
}

@Composable
private fun OutputRows(sample: MonitorSample?) {
    val audio = sample?.audio
    val device = audio?.device
    val none = stringResource(R.string.flow_monitor_none)
    MonitorLine(
        stringResource(
            R.string.flow_monitor_device,
            android.os.Build.MODEL,
            android.os.Build.VERSION.RELEASE,
            sample?.refreshRate?.takeIf { it > 0 }?.let { decimal(it) + "Hz" } ?: none,
            sample?.screen ?: none,
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_output_device,
            stringResource(outputLabelOf(device?.kind)),
            device?.name?.ifEmpty { none } ?: none,
        ),
    )
    MonitorLine(
        stringResource(R.string.flow_monitor_output_source, stringResource(sourceLabelOf(device?.source))),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_output_channels,
            device?.channels?.takeIf { it > 0 }?.let { "${it}ch" } ?: none,
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_output_rates,
            device?.sampleRates?.takeIf { it.isNotEmpty() }?.joinToString("/") { rateText(it) } ?: none,
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_output_encodings,
            device?.encodings?.takeIf { it.isNotEmpty() }?.joinToString("/") ?: none,
        ),
    )
}

// 缓存页：内存三项带容量上限，应用内存与自身缓存各占一行
@Composable
private fun CacheRows(sample: MonitorSample?) {
    val cache = sample?.cache
    val memory = sample?.memory
    val none = stringResource(R.string.flow_monitor_none)
    MonitorLine(
        stringResource(
            R.string.flow_monitor_memory,
            memory?.pssBytes?.takeIf { it >= 0 }?.let(::byteText) ?: none,
            memory?.takeIf { it.heapUsedBytes >= 0 && it.heapMaxBytes >= 0 }
                ?.let { byteText(it.heapUsedBytes) + "/" + byteText(it.heapMaxBytes) }
                ?: none,
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_cache_thumb,
            usageTextOf(cache?.systemThumbnail) ?: none,
            countTextOf(cache?.systemThumbnail) ?: none,
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_cache_embedded,
            usageTextOf(cache?.embeddedThumbnail) ?: none,
            countTextOf(cache?.embeddedThumbnail) ?: none,
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_cache_large,
            usageTextOf(cache?.large) ?: none,
            countTextOf(cache?.large) ?: none,
        ),
    )
    val app = cache?.appCache
    MonitorLine(
        stringResource(
            R.string.flow_monitor_cache_app,
            app?.totalBytes?.takeIf { it >= 0 }?.let(::byteText) ?: none,
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_cache_image,
            app?.imageBytes?.takeIf { it >= 0 }?.let(::byteText) ?: none,
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_cache_temp,
            app?.tempBytes?.takeIf { it >= 0 }?.let(::byteText) ?: none,
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_cache_other,
            app?.otherBytes?.takeIf { it >= 0 }?.let(::byteText) ?: none,
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_decode_total,
            cache?.ledger?.decodes?.toString() ?: none,
            cache?.ledger?.let { decimal(it.millisPerDecode) } ?: none,
            cache?.ledger?.let { percentText(it.hitRate) } ?: none,
        ),
    )
}

// 按字节限制的显示「已用/上限」，只按条数限制的只显示已用
private fun usageTextOf(sample: CoverMemorySample?): String? = when {
    sample == null -> null
    sample.maxBytes > 0 -> byteText(sample.stats.bytes.toLong()) + "/" + byteText(sample.maxBytes.toLong())
    else -> byteText(sample.stats.bytes.toLong())
}

private fun countTextOf(sample: CoverMemorySample?): String? = when {
    sample == null -> null
    sample.maxCount > 0 -> "${sample.stats.count}/${sample.maxCount}"
    else -> sample.stats.count.toString()
}

// 右上角分页：选中项提亮，未选中随整体透明度后退
@Composable
private fun MonitorTabs(selected: MonitorPage, onSelect: (MonitorPage) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(AppSpacing.Gap)) {
        MonitorPage.entries.forEach { page ->
            Text(
                text = stringResource(page.label),
                fontSize = FLOW_MONITOR_TEXT_SIZE,
                fontFamily = FontFamily.Monospace,
                color = Color.White.copy(alpha = if (page == selected) 1f else AppAlpha.Disabled),
                modifier = Modifier
                    .clip(AppShape.Control)
                    .clickable { onSelect(page) }
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
    }
}

// 各行走同一套字号与字色，保证逐行对齐
@Composable
private fun MonitorLine(text: String) {
    Text(
        text = text,
        fontSize = FLOW_MONITOR_TEXT_SIZE,
        fontFamily = FontFamily.Monospace,
        color = Color.White,
    )
}

@Composable
private fun stringResourceOrNone(resId: Int?): String =
    if (resId == null) stringResource(R.string.flow_monitor_none) else stringResource(resId)

private fun pairText(average: Float?, peak: Float?): String? =
    if (average == null || peak == null) null else decimal(average) + "/" + decimal(peak)

// 帧龄只在流动时是数字，静止与无帧各有一个读数
@Composable
private fun frameAgeTextOf(age: FrameAge?): String = when (age) {
    is FrameAge.Rolling -> "${age.millis}ms"
    FrameAge.Still -> stringResource(R.string.flow_monitor_still)
    FrameAge.None, null -> stringResource(R.string.flow_monitor_none)
}

// 位置按分:秒.十分位显示，逐字点的抖动也看得见
private fun positionText(millis: Long): String {
    val total = millis.coerceAtLeast(0L)
    val minutes = total / 60_000L
    val seconds = total % 60_000L / 1000L
    val tenths = total % 1000L / 100L
    return String.format(Locale.US, "%02d:%02d.%d", minutes, seconds, tenths)
}

private fun fillLabelOf(fill: LyricFillMode?): Int = when (fill) {
    LyricFillMode.WordTimed -> R.string.flow_monitor_fill_word
    LyricFillMode.LineTimed -> R.string.flow_monitor_fill_line
    LyricFillMode.WholeLine -> R.string.flow_monitor_fill_whole
    LyricFillMode.Empty, null -> R.string.flow_monitor_fill_empty
}

private fun advanceLabelOf(advance: LyricAdvance?): Int = when (advance) {
    LyricAdvance.Following -> R.string.flow_monitor_advance_following
    LyricAdvance.Paused -> R.string.flow_monitor_advance_paused
    LyricAdvance.Hidden -> R.string.flow_monitor_advance_hidden
    null -> R.string.flow_monitor_none
}

private fun sizeText(size: IntSize): String = "${size.width}×${size.height}"

private fun coverLabelOf(readiness: CoverReadiness?): Int = when (readiness) {
    CoverReadiness.Ready -> R.string.flow_monitor_cover_ready
    CoverReadiness.Loading -> R.string.flow_monitor_cover_loading
    CoverReadiness.Skipped -> R.string.flow_monitor_cover_skipped
    CoverReadiness.Missing, null -> R.string.flow_monitor_cover_missing
}

private fun resampleLabelOf(resampled: Boolean?): Int? = when (resampled) {
    true -> R.string.flow_monitor_resample_yes
    false -> R.string.flow_monitor_resample_no
    null -> null
}

private fun outputLabelOf(kind: OutputKind?): Int = when (kind) {
    OutputKind.Usb -> R.string.flow_monitor_output_usb
    OutputKind.Bluetooth -> R.string.flow_monitor_output_bluetooth
    OutputKind.Wired -> R.string.flow_monitor_output_wired
    OutputKind.Speaker -> R.string.flow_monitor_output_speaker
    OutputKind.Other, null -> R.string.flow_monitor_output_other
}

// 能力口径：USB 有声明就按声明，其余按平台上报
private fun sourceLabelOf(source: OutputCapabilitySource?): Int = when (source) {
    OutputCapabilitySource.Descriptor -> R.string.flow_monitor_source_descriptor
    OutputCapabilitySource.Platform, null -> R.string.flow_monitor_source_platform
}

// 传输状态取自采样，缺采样时不显示
private fun transportLabelOf(state: TransportState?): Int = when (state) {
    TransportState.Playing -> R.string.flow_monitor_playing
    TransportState.Buffering -> R.string.flow_monitor_buffering
    TransportState.Paused -> R.string.flow_monitor_paused
    TransportState.Ended -> R.string.flow_monitor_ended
    TransportState.Idle -> R.string.flow_monitor_stopped
    TransportState.Unknown, null -> R.string.flow_monitor_none
}
