package com.yichao.evilgodxu.ui.component

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.LocalPlaybackState
import com.yichao.evilgodxu.R
import com.yichao.evilgodxu.theme.AppAlpha
import com.yichao.evilgodxu.theme.AppShape
import com.yichao.evilgodxu.theme.AppSpacing
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// 信息密集，字号取紧凑档并等宽对齐
private val FLOW_MONITOR_TEXT_SIZE = 10.sp

// 面板分页：渲染、播放链路、输出设备、封面预取各占一页，右上角切换
private enum class MonitorPage(@StringRes val label: Int) {
    Render(R.string.flow_monitor_tab_render),
    Chain(R.string.flow_monitor_tab_chain),
    Output(R.string.flow_monitor_tab_output),
    Cache(R.string.flow_monitor_tab_cache),
}

/**
 * 全链路监控面板：渲染、播放链路、输出设备与封面预取分页展示
 * 只读、不拦截手势；挂在应用根容器最上层，才不会被封面等大块内容盖住
 * 开启期间每 500ms 覆盖写一份日志，供 adb 拉取比对
 */
@Composable
internal fun FlowMonitorOverlay(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val playback = LocalPlaybackState.current
    // 面板刷新率取实际显示模式，与帧间隔互为印证
    val view = LocalView.current
    val refreshRate = remember(view) { view.display?.mode?.refreshRate ?: 0f }
    var sample by remember { mutableStateOf<MonitorSample?>(null) }
    var page by remember { mutableStateOf(MonitorPage.Render) }
    LaunchedEffect(context, playback, refreshRate) {
        while (true) {
            // 控制器只认自己的线程：先把传输状态在主线程取好，再交后台拼装
            val transport = transportOf(playback)
            val captured = withContext(Dispatchers.Default) {
                captureMonitorSample(context, FlowMonitor.metrics.value, playback, refreshRate, transport)
            }
            sample = captured
            withContext(Dispatchers.IO) { writeMonitorLog(context, captured) }
            delay(FLOW_MONITOR_INTERVAL_MS)
        }
    }
    Column(
        modifier = modifier
            .widthIn(max = 480.dp)
            .clip(AppShape.Control)
            .background(Color.Black.copy(alpha = AppAlpha.FloatingSurface))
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
            MonitorPage.Cache -> CacheRows(sample?.cover)
        }
    }
}

// 排版只换内容，四页共用同一套行距
@Composable
private fun RenderRows(sample: MonitorSample?) {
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
            sample?.frameAgeMs?.takeIf { it >= 0 }?.let { "${it}ms" } ?: none,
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

// 链路页回答「这一段声音经过了什么」：解码端、写出端、环内水位与欠载
@Composable
private fun ChainRows(sample: MonitorSample?) {
    val audio = sample?.audio
    val none = stringResource(R.string.flow_monitor_none)
    MonitorLine(
        stringResource(R.string.flow_monitor_source, audio?.sourceFormat ?: none),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_decode,
            audio?.decoder?.ifEmpty { none } ?: none,
            audio?.let { "${rateText(it.decodedRate)}/${it.decodedChannels}ch/${it.decodedEncoding}" } ?: none,
            audio?.writtenEncoding ?: none,
        ),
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
        stringResource(
            R.string.flow_monitor_output_caps,
            device?.channels?.takeIf { it > 0 }?.toString() ?: none,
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

@Composable
private fun CacheRows(cover: CoverSample?) {
    val none = stringResource(R.string.flow_monitor_none)
    MonitorLine(
        stringResource(
            R.string.flow_monitor_cover_cache,
            cover?.cache?.count?.toString() ?: none,
            cover?.cache?.let { byteText(it.bytes.toLong()) } ?: none,
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_cover_window,
            cover?.window?.decodes?.toString() ?: none,
            cover?.window?.let { decimal(it.millisPerDecode) } ?: none,
            cover?.window?.cacheHits?.toString() ?: none,
        ),
    )
    MonitorLine(
        stringResource(
            R.string.flow_monitor_cover_total,
            cover?.lifetime?.decodes?.toString() ?: none,
            cover?.lifetime?.let { decimal(it.millisPerDecode) } ?: none,
            cover?.lifetime?.cacheHits?.toString() ?: none,
        ),
    )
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

// 传输状态取自采样，缺采样时不显示
private fun transportLabelOf(state: TransportState?): Int = when (state) {
    TransportState.Playing -> R.string.flow_monitor_playing
    TransportState.Buffering -> R.string.flow_monitor_buffering
    TransportState.Paused -> R.string.flow_monitor_paused
    TransportState.Ended -> R.string.flow_monitor_ended
    TransportState.Idle -> R.string.flow_monitor_stopped
    TransportState.Unknown, null -> R.string.flow_monitor_none
}
