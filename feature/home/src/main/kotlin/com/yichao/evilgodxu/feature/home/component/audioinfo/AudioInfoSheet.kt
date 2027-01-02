package com.yichao.evilgodxu.feature.home.component.audioinfo

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.core.audio.stream.AudioFault
import com.yichao.evilgodxu.core.audio.usb.BitPerfectReason
import com.yichao.evilgodxu.core.audio.usb.BitPerfectStatus
import com.yichao.evilgodxu.core.audio.usb.ClockVerification
import com.yichao.evilgodxu.core.audio.usb.ClockVerificationMethod
import com.yichao.evilgodxu.core.audio.usb.PayloadAudit
import com.yichao.evilgodxu.core.audio.usb.TransportLoss
import com.yichao.evilgodxu.core.data.settings.PlaybackSettings
import com.yichao.evilgodxu.core.ui.AppIcons
import com.yichao.evilgodxu.core.ui.LocalIsTopLayer
import com.yichao.evilgodxu.core.ui.immersiveBackdrop
import com.yichao.evilgodxu.core.ui.immersiveRaisedColor
import com.yichao.evilgodxu.core.ui.rememberWindowLandscape
import com.yichao.evilgodxu.core.ui.theme.AppShape
import com.yichao.evilgodxu.core.ui.theme.AppSpacing
import com.yichao.evilgodxu.feature.home.R
import com.yichao.evilgodxu.feature.home.component.player.audioStreamLabel

// 取值最多 2 行，超出省略
private const val VALUE_MAX_LINES = 2

// 与播放列表弹层同时长
private const val SLIDE_DURATION_MS = 300

// 竖屏半屏、横屏满高；横屏分双栏后各列独立滚动
private const val PORTRAIT_SHEET_HEIGHT_FRACTION = 0.5f
private const val LANDSCAPE_SHEET_HEIGHT_FRACTION = 1f

internal fun audioInfoSheetHeightFraction(isLandscape: Boolean): Float =
    if (isLandscape) LANDSCAPE_SHEET_HEIGHT_FRACTION else PORTRAIT_SHEET_HEIGHT_FRACTION

// 内容到顶后继续下拉 64dp 累计即收起，与播放列表弹层一致
private val SHEET_DISMISS_OVERSCROLL = 64.dp

/** 内容到顶后继续下拉的累计器：越过阈值只触发一次 */
internal class SheetPullDismiss(private val thresholdPx: Float) {
    private var accumulated = 0f
    private var dismissed = false

    fun onDrag(deltaY: Float, atTop: Boolean): Boolean {
        if (dismissed) return false
        if (!atTop || deltaY < 0f) {
            accumulated = 0f
            return false
        }
        if (deltaY == 0f) return false
        accumulated += deltaY
        if (accumulated <= thresholdPx) return false
        dismissed = true
        return true
    }

    /** 面板重新打开时复位：状态随面板常驻，否则一次收起后永久失效 */
    fun reset() {
        accumulated = 0f
        dismissed = false
    }
}

private fun sheetDismissConnection(
    scrollState: ScrollState,
    pullDismiss: SheetPullDismiss,
    latestOnDismiss: State<() -> Unit>,
): NestedScrollConnection = object : NestedScrollConnection {
    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
        if (source != NestedScrollSource.UserInput) return Offset.Zero
        if (pullDismiss.onDrag(available.y, atTop = scrollState.value == 0)) {
            latestOnDismiss.value()
        }
        return Offset.Zero
    }
}

/** 播放面板：上滑播放键唤出，点击遮罩或关闭按钮收起；状态来自 ViewModel，本组件只负责渲染 */
@Composable
internal fun AudioInfoSheet(
    visible: Boolean,
    uiState: AudioInfoUiState,
    playbackSettings: PlaybackSettings,
    onVolumeLevelChange: (Int) -> Unit,
    onUsbExclusiveChange: (Boolean) -> Unit,
    onScanVideosChange: (Boolean) -> Unit,
    onVolumeGainChange: (Boolean) -> Unit,
    onSwipeToChangeTrackChange: (Boolean) -> Unit,
    timerDialogVisible: Boolean,
    onTimerSwitchChange: (Boolean) -> Unit,
    onLandscapeModeChange: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    // 面板压住首页时接管返回键
    BackHandler(enabled = visible && LocalIsTopLayer.current, onBack = onDismiss)
    val isLandscape = rememberWindowLandscape()
    val scrollState = rememberScrollState()
    val chainScrollState = rememberScrollState()
    val controlScrollState = rememberScrollState()
    val dismissOverscrollPx = with(LocalDensity.current) { SHEET_DISMISS_OVERSCROLL.toPx() }
    val latestOnDismiss = rememberUpdatedState(onDismiss)
    val pullDismiss = remember(dismissOverscrollPx) { SheetPullDismiss(dismissOverscrollPx) }
    val chainPullDismiss = remember(dismissOverscrollPx) { SheetPullDismiss(dismissOverscrollPx) }
    val controlPullDismiss = remember(dismissOverscrollPx) { SheetPullDismiss(dismissOverscrollPx) }
    LaunchedEffect(visible) {
        if (visible) {
            pullDismiss.reset()
            chainPullDismiss.reset()
            controlPullDismiss.reset()
        }
    }
    val dismissNestedScroll = remember(scrollState, pullDismiss) {
        sheetDismissConnection(scrollState, pullDismiss, latestOnDismiss)
    }
    val chainDismissNestedScroll = remember(chainScrollState, chainPullDismiss) {
        sheetDismissConnection(chainScrollState, chainPullDismiss, latestOnDismiss)
    }
    val controlDismissNestedScroll = remember(controlScrollState, controlPullDismiss) {
        sheetDismissConnection(controlScrollState, controlPullDismiss, latestOnDismiss)
    }
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = visible,
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.4f))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            )
        }
        AnimatedVisibility(
            visible = visible,
            enter = slideInVertically(animationSpec = tween(SLIDE_DURATION_MS)) { it } + fadeIn(),
            exit = slideOutVertically(animationSpec = tween(SLIDE_DURATION_MS)) { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(audioInfoSheetHeightFraction(isLandscape))
                    .immersiveBackdrop(AppShape.SheetTop, MaterialTheme.colorScheme.surface)
                    .then(if (isLandscape) Modifier.statusBarsPadding() else Modifier)
                    .navigationBarsPadding(),
            ) {
                // 标题固定；竖屏内容整体滚动，横屏左右两栏各自独立滚动
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, end = 12.dp, top = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.audio_info_title),
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = AppIcons.Close,
                            contentDescription = stringResource(R.string.audio_info_close),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                if (isLandscape) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .padding(horizontal = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(AppSpacing.Dialog),
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .nestedScroll(chainDismissNestedScroll)
                                .verticalScroll(chainScrollState),
                        ) {
                            Spacer(Modifier.height(AppSpacing.Gap))
                            AudioInfoSectionLabel(stringResource(R.string.audio_info_section_chain))
                            AudioInfoRows(uiState)
                            Spacer(Modifier.height(AppSpacing.Dialog))
                        }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .nestedScroll(controlDismissNestedScroll)
                                .verticalScroll(controlScrollState),
                        ) {
                            Spacer(Modifier.height(AppSpacing.Gap))
                            AudioInfoSectionLabel(stringResource(R.string.audio_info_section_controls))
                            uiState.volumeScale?.let { scale ->
                                AudioInfoVolumeCard(
                                    scale = scale,
                                    onLevelChange = onVolumeLevelChange,
                                )
                            }
                            Spacer(Modifier.height(AppSpacing.Gap))
                            AudioInfoSwitchGrid(
                                settings = playbackSettings,
                                onUsbExclusiveChange = onUsbExclusiveChange,
                                onScanVideosChange = onScanVideosChange,
                                onVolumeGainChange = onVolumeGainChange,
                                onSwipeToChangeTrackChange = onSwipeToChangeTrackChange,
                                timerChecked = timerSwitchChecked(uiState.timerRemainingMinutes, timerDialogVisible),
                                onTimerChange = onTimerSwitchChange,
                                landscapeChecked = isLandscape,
                                onLandscapeChange = onLandscapeModeChange,
                            )
                            Spacer(Modifier.height(AppSpacing.Dialog))
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .nestedScroll(dismissNestedScroll)
                            .verticalScroll(scrollState)
                            .padding(horizontal = 12.dp),
                    ) {
                        Spacer(Modifier.height(AppSpacing.Gap))
                        AudioInfoSectionLabel(stringResource(R.string.audio_info_section_controls))
                        uiState.volumeScale?.let { scale ->
                            AudioInfoVolumeCard(
                                scale = scale,
                                onLevelChange = onVolumeLevelChange,
                            )
                        }
                        Spacer(Modifier.height(AppSpacing.Gap))
                        AudioInfoSwitchGrid(
                            settings = playbackSettings,
                            onUsbExclusiveChange = onUsbExclusiveChange,
                            onScanVideosChange = onScanVideosChange,
                            onVolumeGainChange = onVolumeGainChange,
                            onSwipeToChangeTrackChange = onSwipeToChangeTrackChange,
                            timerChecked = timerSwitchChecked(uiState.timerRemainingMinutes, timerDialogVisible),
                            onTimerChange = onTimerSwitchChange,
                            landscapeChecked = isLandscape,
                            onLandscapeChange = onLandscapeModeChange,
                        )
                        Spacer(Modifier.height(14.dp))
                        AudioInfoSectionLabel(stringResource(R.string.audio_info_section_chain))
                        AudioInfoRows(uiState)
                        Spacer(Modifier.height(14.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun AudioInfoSectionLabel(text: String) {
    Text(
        text = text,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 11.sp,
        modifier = Modifier.padding(start = 2.dp, bottom = 6.dp),
    )
}

@Composable
private fun AudioInfoRows(uiState: AudioInfoUiState) {
    val missing = stringResource(R.string.audio_info_value_missing)
    val bitPerfect = uiState.bitPerfect
    val bitPerfectValue = bitPerfectLabel(bitPerfect, uiState.volumeGainApplied)
    val rows = buildList {
        add(
            stringResource(R.string.audio_info_decoder) to
                (uiState.decoderName ?: missing),
        )
        add(
            stringResource(R.string.audio_info_source) to
                (uiState.sourceSpec?.let(::audioStreamLabel) ?: missing),
        )
        add(
            stringResource(R.string.audio_info_decoded) to
                (uiState.decodedSpec?.let(::audioStreamLabel) ?: missing),
        )
        add(
            stringResource(R.string.audio_info_output) to
                (uiState.outputSpec?.let(::audioStreamLabel) ?: missing),
        )
        add(
            stringResource(R.string.audio_info_output_mode) to stringResource(
                if (uiState.usbExclusiveRoute) R.string.audio_info_mode_exclusive
                else R.string.audio_info_mode_shared
            ),
        )
        add(
            stringResource(R.string.audio_info_bit_perfect) to bitPerfectValue,
        )
        if (uiState.usbExclusiveRoute) {
            // 三项证据只在未通过时成行，成立时结论行已涵盖，不再重复陈列
            val evidence = bitPerfectEvidenceRows(bitPerfect)
            if (evidence.clock) {
                add(stringResource(R.string.audio_info_clock_verify) to clockLabel(bitPerfect.clock))
            }
            if (evidence.payloadAudit) {
                add(stringResource(R.string.audio_info_payload_audit) to payloadLabel(bitPerfect.payloadAudit))
            }
            if (evidence.transportLoss) {
                add(stringResource(R.string.audio_info_transport_loss) to lossLabel(bitPerfect.transportLoss))
            }
        }
        add(
            stringResource(R.string.audio_info_play_state) to stringResource(playStateRes(uiState)),
        )
        add(
            stringResource(R.string.audio_info_fault_state) to stringResource(
                faultRes(uiState.fault)
            ),
        )
    }
    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.Gap)) {
        rows.forEach { (label, value) -> AudioInfoRow(label, value) }
    }
}

// 位完美证据行是否显示：通过即隐去，异常才成行
internal data class BitPerfectEvidenceRows(
    val clock: Boolean,
    val payloadAudit: Boolean,
    val transportLoss: Boolean,
)

// 传输被阻断时即使计数为零也要露出丢帧行，与阻断原因对照
internal fun bitPerfectEvidenceRows(status: BitPerfectStatus): BitPerfectEvidenceRows =
    BitPerfectEvidenceRows(
        clock = !status.clock.verified,
        payloadAudit = !status.payloadAudit.verified,
        transportLoss = !status.transportLoss.lossless || status.reason == BitPerfectReason.TRANSPORT_LOSS,
    )

// 位完美未成立时的末尾字段：各生效状态独立成项，不合并成固定文案；响度均衡按实际生效追加在末尾
internal fun bitPerfectFieldRes(status: BitPerfectStatus, volumeGainApplied: Boolean): List<Int> = buildList {
    reasonRes(status.reason)?.let(::add)
    if (volumeGainApplied && status.reason != BitPerfectReason.GAIN_APPLIED) {
        add(R.string.audio_info_reason_loudness)
    }
}

// 位完美结论与末尾字段合成一句，字段之间以分隔号并列
@Composable
private fun bitPerfectLabel(status: BitPerfectStatus, volumeGainApplied: Boolean): String {
    if (status.verified) return stringResource(R.string.audio_info_bit_perfect_verified)
    val fields = bitPerfectFieldRes(status, volumeGainApplied).map { stringResource(it) }
    return if (fields.isNotEmpty()) {
        stringResource(R.string.audio_info_bit_perfect_unverified_reason, fields.joinToString(" · "))
    } else {
        stringResource(R.string.audio_info_bit_perfect_unverified)
    }
}

// 字段行：标签列收窄、数值列放宽，长规格尽量一行显示
// 标签沿用主题默认行高以维持整行高度，数值保持紧凑行高；整行垂直居中并用居中行高样式对齐两侧字形
private val INFO_LABEL_LINE_HEIGHT = 24.sp
private val INFO_VALUE_LINE_HEIGHT = 17.sp
private val INFO_ROW_LINE_HEIGHT_STYLE = LineHeightStyle(
    alignment = LineHeightStyle.Alignment.Center,
    trim = LineHeightStyle.Trim.None,
)

@Composable
private fun AudioInfoRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                color = immersiveRaisedColor(),
                shape = AppShape.Option,
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            lineHeight = INFO_LABEL_LINE_HEIGHT,
            style = TextStyle(lineHeightStyle = INFO_ROW_LINE_HEIGHT_STYLE),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(58.dp),
        )
        Text(
            text = value,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 12.sp,
            lineHeight = INFO_VALUE_LINE_HEIGHT,
            style = TextStyle(lineHeightStyle = INFO_ROW_LINE_HEIGHT_STYLE),
            textAlign = TextAlign.End,
            maxLines = VALUE_MAX_LINES,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(start = 8.dp),
        )
    }
}

// 播放中优先于就绪：缓冲期未出声但已就绪，按暂停呈现与播放器一致
private fun playStateRes(uiState: AudioInfoUiState): Int = when {
    uiState.isPlaying -> R.string.audio_info_play_playing
    uiState.isPrepared -> R.string.audio_info_play_paused
    else -> R.string.audio_info_play_idle
}

private fun faultRes(fault: AudioFault): Int = when (fault) {
    AudioFault.NONE -> R.string.audio_info_fault_none
    AudioFault.FILE -> R.string.audio_info_fault_file
    AudioFault.DECODE -> R.string.audio_info_fault_decode
    AudioFault.OUTPUT -> R.string.audio_info_fault_output
    AudioFault.DEVICE -> R.string.audio_info_fault_device
}

private fun reasonRes(reason: BitPerfectReason): Int? = when (reason) {
    BitPerfectReason.NONE -> null
    BitPerfectReason.SHARED_OUTPUT -> R.string.audio_info_reason_shared
    BitPerfectReason.STREAM_INACTIVE -> R.string.audio_info_reason_stream_inactive
    BitPerfectReason.CLOCK_UNVERIFIED -> R.string.audio_info_reason_clock
    BitPerfectReason.RESAMPLED -> R.string.audio_info_reason_resampled
    BitPerfectReason.SOFTWARE_VOLUME -> R.string.audio_info_reason_software_volume
    BitPerfectReason.GAIN_APPLIED -> R.string.audio_info_reason_loudness
    BitPerfectReason.TRANSPORT_LOSS -> R.string.audio_info_reason_transport_loss
    BitPerfectReason.PAYLOAD_AUDIT -> R.string.audio_info_reason_payload_audit
}

@Composable
private fun clockLabel(clock: ClockVerification): String = when (clock.method) {
    ClockVerificationMethod.FIXED_RATE ->
        stringResource(R.string.audio_info_clock_fixed, clock.reportedRate ?: clock.requestedRate)
    ClockVerificationMethod.CONTROL_READBACK -> {
        val reported = clock.reportedRate
        when {
            clock.verified ->
                stringResource(R.string.audio_info_clock_verified, reported ?: clock.requestedRate)
            reported != null && reported != clock.requestedRate ->
                stringResource(R.string.audio_info_clock_mismatch, clock.requestedRate, reported)
            clock.attempted ->
                stringResource(R.string.audio_info_clock_unanswered, clock.requestedRate)
            else -> stringResource(R.string.audio_info_clock_not_attempted)
        }
    }
    ClockVerificationMethod.NONE -> stringResource(R.string.audio_info_clock_not_attempted)
}

@Composable
private fun payloadLabel(audit: PayloadAudit): String = when {
    audit.verified -> stringResource(R.string.audio_info_payload_verified)
    audit.constantSeconds > 0 ->
        stringResource(R.string.audio_info_payload_constant, audit.constantSeconds)
    else -> stringResource(R.string.audio_info_payload_pending)
}

@Composable
private fun lossLabel(loss: TransportLoss): String =
    if (loss.lossless) {
        stringResource(R.string.audio_info_transport_loss_none)
    } else {
        stringResource(
            R.string.audio_info_transport_loss_some,
            loss.lostFrames,
            loss.shortPackets,
            loss.zeroPackets,
            loss.failedUrbs,
        )
    }
