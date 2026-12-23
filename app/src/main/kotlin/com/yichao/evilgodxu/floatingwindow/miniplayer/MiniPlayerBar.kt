package com.yichao.evilgodxu.floatingwindow.miniplayer

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.awaitTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.data.settings.wordByWordRenderingFlow
import com.yichao.evilgodxu.data.music.playback.MusicPlaybackState
import com.yichao.evilgodxu.data.music.playback.TrackSwitchKind
import com.yichao.evilgodxu.data.music.playback.playTrackAt
import com.yichao.evilgodxu.data.music.playback.togglePlayPause
import com.yichao.evilgodxu.R
import com.yichao.evilgodxu.floatingwindow.shouldDockOnVerticalSwipe
import com.yichao.evilgodxu.ui.icons.AppIcons
import com.yichao.evilgodxu.ui.component.MarqueeText
import com.yichao.evilgodxu.ui.component.playModeMenuOrder
import com.yichao.evilgodxu.ui.component.PlayModeOptionButton
import com.yichao.evilgodxu.ui.component.PlayModeToggleButton
import com.yichao.evilgodxu.ui.component.PlaylistToggleIcon
import com.yichao.evilgodxu.ui.component.selectPlayMode
import com.yichao.evilgodxu.ui.component.TrackSwitchStyle
import com.yichao.evilgodxu.ui.component.TrackSwitchTransition
import com.yichao.evilgodxu.ui.component.rememberTrackSwitchAnchor
import com.yichao.evilgodxu.ui.component.player.DiscArt
import com.yichao.evilgodxu.ui.component.player.lyricEndLeadMs
import com.yichao.evilgodxu.ui.component.player.lyricWordEnds
import com.yichao.evilgodxu.ui.component.player.lyricWordFillFraction
import kotlin.math.abs
import kotlin.math.min
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
internal fun MiniPlayerBar(
    playbackState: MusicPlaybackState,
    barHeight: Dp,
    playlistExpanded: Boolean,
    positionLocked: Boolean,
    onTogglePlaylist: () -> Unit,
    onOpenApp: () -> Unit,
    onDismissRequest: () -> Unit,
    onDockToEdge: () -> Unit,
    onDragStart: () -> Unit,
    onDragMove: () -> Unit,
    onDragEnd: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // 关闭后整行高亮
    val wordByWordEnabled by context.wordByWordRenderingFlow().collectAsState(initial = true)
    val current = playbackState.currentTrack
    // 切歌锚点：歌名与歌词整体淡入淡出
    val trackAnchor = rememberTrackSwitchAnchor(
        current,
        playbackState.lastSwitchKind,
    )

    // 3 秒无操作隐藏控件，改显歌名与歌词
    var controlsVisible by remember { mutableStateOf(true) }
    var interactionTick by remember { mutableIntStateOf(0) }
    // 播放模式展开态：控制按钮让位给模式选项
    var playModeSelectorExpanded by remember { mutableStateOf(false) }
    fun resetAutoHide() {
        controlsVisible = true
        interactionTick++
    }
    LaunchedEffect(interactionTick, playModeSelectorExpanded, playlistExpanded) {
        // 展开期间不自动隐藏，避免只剩点外部收起
        if (playModeSelectorExpanded || playlistExpanded) {
            controlsVisible = true
            return@LaunchedEffect
        }
        delay(3000)
        controlsVisible = false
    }
    // 歌词进度跟随当前曲目，切曲重置；起步取状态层时间轴
    val seedPosition = remember(playbackState.currentTrack?.id) {
        playbackState.seedLyricPosition(playbackState.currentTrack?.id)
    }
    // 逐帧位置只供当前行绘制读取；切行与回写按固定间隔取样
    val framePosition = remember(playbackState.currentTrack?.id) { mutableLongStateOf(seedPosition) }
    var lyricPosition by remember(playbackState.currentTrack?.id) { mutableLongStateOf(seedPosition) }
    val livePosition = remember(framePosition) { { framePosition.longValue } }
    // 控件显示期间歌词不渲染，不逐帧推进
    val lyricVisible = !controlsVisible
    LaunchedEffect(playbackState.currentTrack?.id, playbackState.isPlaying, lyricVisible) {
        // 本次跟随所属曲目，切曲不沿用
        val trackId = playbackState.currentTrack?.id
        var lastSyncMs = 0L
        var lastPublishMs = 0L
        while (isActive) {
            if (!playbackState.isPlaying || !lyricVisible) {
                // 暂停或歌词不可见时不占 vsync：位置冻结，仅跟外部跳转
                lastSyncMs = 0L
                delay(MINI_LYRIC_IDLE_POLL_MS)
                val candidate = playbackState.lyricPositionMs
                val held = framePosition.longValue
                framePosition.longValue = when {
                    candidate >= held -> candidate
                    held - candidate > MINI_LYRIC_SEEK_TOLERANCE_MS -> candidate
                    else -> held
                }
                lyricPosition = framePosition.longValue
                continue
            }
            // 与设备刷新率同拍推进，点亮不再靠固定时长补间
            withFrameNanos { }
            val now = System.currentTimeMillis()
            val elapsed = if (lastSyncMs == 0L) 0L else (now - lastSyncMs).coerceAtLeast(0L)
            lastSyncMs = now
            // 锚点取即时位置，已换算为整曲绝对时间
            val candidate = playbackState.lyricPositionMs
            val held = framePosition.longValue
            framePosition.longValue = when {
                // 长空档（息屏、帧钟停摆）不外推，直接改用锚点
                elapsed > MINI_LYRIC_STALL_MS -> candidate
                candidate >= held -> candidate
                // 大幅回退视为回卷或拖动，直接锚定
                held - candidate > MINI_LYRIC_SEEK_TOLERANCE_MS -> candidate
                else -> held + elapsed
            }
            // 切行与回写进度按固定间隔取样，不跟随逐帧抖动
            if (lastPublishMs == 0L || now - lastPublishMs >= MINI_LYRIC_PUBLISH_MS) {
                lyricPosition = framePosition.longValue
                lastPublishMs = now
                // 回写进度，供首页重建接续
                playbackState.recordLyricPosition(trackId, framePosition.longValue)
            }
        }
    }

    LaunchedEffect(playlistExpanded) {
        if (playlistExpanded) playModeSelectorExpanded = false
    }

    // 触点统一走窗口原始屏幕坐标，避免局部坐标随窗口位置变化产生反馈
    val verticalSwipeThresholdPx = with(LocalDensity.current) { MINI_SWIPE_VERTICAL_THRESHOLD_DP.dp.toPx() }
    val coverTouchEndPx = with(LocalDensity.current) {
        (MINI_PADDING_H_DP + MINI_COVER_DP).dp.toPx()
    }

    // 展开时才挂的兜底点击：点空隙收起选择
    val dismissSelectorModifier = if (playModeSelectorExpanded) {
        Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
        ) {
            playModeSelectorExpanded = false
            resetAutoHide()
        }
    } else {
        Modifier
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(barHeight)
            // 非封面区域只识别竖向下拉收纳；横向滑动不触发切歌
            .pointerInput(positionLocked) {
                if (positionLocked) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (down.position.x < coverTouchEndPx) return@awaitEachGesture
                    var directionDecided = false
                    var axisVertical = false
                    var totalDy = 0f
                    val drag = awaitTouchSlopOrCancellation(down.id) { change, over ->
                        if (!directionDecided) {
                            directionDecided = true
                            axisVertical = abs(over.y) >= abs(over.x)
                            totalDy = over.y
                            if (axisVertical) change.consume()
                        }
                    }
                    if (drag == null || !axisVertical) {
                        resetAutoHide()
                        return@awaitEachGesture
                    }
                    drag.consume()
                    var gestureEnded = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            gestureEnded = event.type == PointerEventType.Release
                            break
                        }
                        totalDy += (change.position - change.previousPosition).y
                        change.consume()
                    }
                    if (gestureEnded && shouldDockOnVerticalSwipe(
                            totalDy = totalDy,
                            verticalThresholdPx = verticalSwipeThresholdPx,
                            positionLocked = positionLocked,
                        )
                    ) {
                        onDockToEdge()
                    }
                }
            }
            .pointerInput(positionLocked) {
                if (positionLocked) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    if (down.position.x < coverTouchEndPx) return@awaitEachGesture
                    if (awaitLongPressOrCancellation(down.id) == null) return@awaitEachGesture
                    onDragStart()
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            change.consume()
                            onDragMove()
                        }
                    } finally {
                        onDragEnd()
                    }
                }
            }
            .then(dismissSelectorModifier)
            .padding(horizontal = MINI_PADDING_H_DP.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(0.dp, Alignment.CenterHorizontally)
    ) {
        // 专辑封面：旋转 + 黑胶质感
        Box(
            modifier = Modifier
                .size(MINI_COVER_DP.dp)
                .pointerInput(positionLocked) {
                    if (positionLocked) return@pointerInput
                    detectDragGestures(
                        onDragStart = { onDragStart() },
                        onDragEnd = onDragEnd,
                        onDragCancel = onDragEnd,
                        onDrag = { change, _ ->
                            change.consume()
                            onDragMove()
                        },
                    )
                }
                .clip(CircleShape)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    // 展开时点封面只收起选择
                    onClick = {
                        if (playModeSelectorExpanded) playModeSelectorExpanded = false else onOpenApp()
                    }
                ),
            contentAlignment = Alignment.Center,
        ) {
            DiscArt(
                track = current,
                isPlaying = playbackState.isPlaying,
                discSize = MINI_COVER_DP.dp,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        if (controlsVisible) {
            if (playlistExpanded) {
                MiniControlButton(
                    icon = AppIcons.Close,
                    contentDescription = stringResource(R.string.mini_player_close),
                    onClick = {
                        playModeSelectorExpanded = false
                        onDismissRequest()
                    },
                )
            } else {
                PlayModeToggleButton(
                    playMode = playbackState.playMode,
                    expanded = playModeSelectorExpanded,
                    onExpandedChange = { expanded ->
                        playModeSelectorExpanded = expanded
                        resetAutoHide()
                    },
                    size = MINI_BUTTON_DP.dp,
                    iconSize = 20.dp,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (playModeSelectorExpanded) {
                // 选中即切换模式并收起
                playModeMenuOrder.forEach { mode ->
                    PlayModeOptionButton(
                        mode = mode,
                        selected = mode == playbackState.playMode,
                        onClick = {
                            selectPlayMode(playbackState, mode)
                            playModeSelectorExpanded = false
                        },
                        size = MINI_BUTTON_DP.dp,
                        iconSize = 20.dp,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        selectedTint = MaterialTheme.colorScheme.primary,
                    )
                }
            } else {
                // 上一曲
                MiniControlButton(
                    icon = AppIcons.SkipPrevious,
                    contentDescription = stringResource(R.string.mini_player_previous),
                    enabled = playbackState.playlist.isNotEmpty(),
                    onClick = {
                        val prev = playbackState.previousIndex()
                        if (prev >= 0) {
                            scope.launch {
                                playTrackAt(context, playbackState, prev, switchKind = TrackSwitchKind.Previous)
                            }
                        }
                    }
                )
                // 暂停 / 播放
                MiniControlButton(
                    icon = if (playbackState.isPlaying) AppIcons.Pause else AppIcons.PlayArrow,
                    contentDescription = stringResource(
                        if (playbackState.isPlaying) R.string.music_panel_pause else R.string.music_panel_play
                    ),
                    onClick = { togglePlayPause(playbackState) }
                )
                // 下一曲
                MiniControlButton(
                    icon = AppIcons.SkipNext,
                    contentDescription = stringResource(R.string.mini_player_next),
                    enabled = playbackState.playlist.isNotEmpty(),
                    onClick = {
                        val next = playbackState.nextIndex()
                        if (next >= 0) {
                            scope.launch {
                                playTrackAt(context, playbackState, next, switchKind = TrackSwitchKind.Next)
                            }
                        }
                    }
                )
            }
            // 队列按钮常驻：展开时镜像左侧模式钮，旋转成左箭头用于收起，占位与收起时一致
            MiniControlButton(
                icon = AppIcons.QueueMusic,
                contentDescription = stringResource(R.string.mini_player_playlist),
                onClick = {
                    if (playModeSelectorExpanded) {
                        playModeSelectorExpanded = false
                        resetAutoHide()
                        onTogglePlaylist()
                    } else {
                        onTogglePlaylist()
                    }
                },
                tint = if (playlistExpanded) MaterialTheme.colorScheme.primary else null,
                toggleExpanded = playlistExpanded || playModeSelectorExpanded,
            )
        } else {
            // 隐藏控件：展示歌曲名与当前歌词
            val lyricLines = current?.lyricLines.orEmpty()
            val lyricIndex = if (lyricLines.isNotEmpty()) {
                lyricLines.indexOfLast { it.timeMs <= lyricPosition }.coerceAtLeast(0)
            } else -1
            val lyricLine = lyricLines.getOrNull(lyricIndex)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(horizontal = 8.dp),
                verticalArrangement = Arrangement.Center
            ) {
                // 整块交叠淡出；小窗格子固定，横移会越界
                TrackSwitchTransition(
                    anchor = trackAnchor,
                    modifier = Modifier.fillMaxWidth(),
                    style = TrackSwitchStyle.Crossfade,
                ) { info ->
                    Column(modifier = Modifier.fillMaxWidth()) {
                        MarqueeText(
                            text = info.title,
                            color = MaterialTheme.colorScheme.onSurface,
                            style = TextStyle(
                                fontSize = 12.sp,
                                lineHeight = 15.sp,
                                fontWeight = FontWeight.Medium,
                            ),
                        )
                        if (lyricLine == null) {
                            // 无歌词时退化为歌手名静态展示
                            Text(
                                text = info.artist,
                                color = MaterialTheme.colorScheme.primary,
                                fontSize = 10.sp,
                                lineHeight = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontWeight = FontWeight.Medium,
                            )
                        } else {
                            val lineEndMs = lyricLines
                                .getOrNull(lyricIndex + 1)
                                ?.timeMs ?: (lyricLine.timeMs + 3000L)
                            val lineDuration = (lineEndMs - lyricLine.timeMs).coerceAtLeast(1L)
                            // 行尾提前量：切行前完成点亮
                            val endLeadMs = lyricEndLeadMs(lyricLine, lineEndMs)
                            // 逐字按词时序；普通歌词按行时长均分
                            val wordEnds = remember(lyricLine.words, lineEndMs, endLeadMs) {
                                lyricWordEnds(lyricLine.words, lineEndMs, tailLeadMs = endLeadMs)
                            }
                            val fillSpanMs = (lineDuration - endLeadMs).toFloat()
                            MiniPlayerLyricText(
                                text = lyricLine.text,
                                // 逐帧位置在绘制期读取，进度不经过补间与重组
                                progress = {
                                    val positionMs = livePosition()
                                    if (wordByWordEnabled && lyricLine.words.isNotEmpty()) {
                                        lyricWordFillFraction(lyricLine.words, wordEnds, positionMs)
                                    } else {
                                        ((positionMs - lyricLine.timeMs).toFloat() / fillSpanMs)
                                            .coerceIn(0f, 1f)
                                    }
                                },
                                wordByWordEnabled = wordByWordEnabled,
                                activeColor = MaterialTheme.colorScheme.primary,
                                pendingColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
                                style = TextStyle(
                                    fontSize = 10.sp,
                                    lineHeight = 12.sp,
                                    fontWeight = FontWeight.Medium,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }
}

// 歌词行自左向右点亮；超宽时随点亮边缘平移
// progress 在绘制期读取逐帧位置：只失效绘制，不触发重组
@Composable
private fun MiniPlayerLyricText(
    text: String,
    progress: () -> Float,
    wordByWordEnabled: Boolean,
    activeColor: Color,
    pendingColor: Color,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val layout = remember(text, style) { textMeasurer.measure(AnnotatedString(text), style) }
    Box(
        modifier = modifier
            .height(with(density) { layout.size.height.toDp() })
            .drawWithContent {
                val textWidth = layout.size.width.toFloat()
                if (textWidth <= 0f || size.width <= 0f) return@drawWithContent
                val progressValue = progress().coerceIn(0f, 1f)
                // 逐字按进度，整行恒为全宽
                val revealEdge = if (wordByWordEnabled) progressValue * textWidth else textWidth
                // 文字宽于视口时向左平移，让唱到的字始终可见
                val translateX = min(0f, size.width - progressValue * textWidth)
                if (wordByWordEnabled) {
                    // 待唱层：整行以暗色常显
                    clipRect(left = 0f, right = size.width) {
                        drawText(layout, color = pendingColor, topLeft = Offset(translateX, 0f))
                    }
                    // 点亮层：边缘左侧整字高亮，右侧保持待唱色
                    clipRect(left = 0f, right = translateX + revealEdge) {
                        drawText(layout, color = activeColor, topLeft = Offset(translateX, 0f))
                    }
                } else {
                    // 整行统一高亮，仍在视口内随进度滚动平移
                    clipRect(left = 0f, right = size.width) {
                        drawText(layout, color = activeColor, topLeft = Offset(translateX, 0f))
                    }
                }
            }
    )
}

// 圆环小于触控热区，避免贴边
@Composable
private fun MiniControlButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    // 指定色用于标出持续状态
    tint: Color? = null,
    // 非空时按展开态在两枚图标间旋转切换（播放列表钮用）
    toggleExpanded: Boolean? = null,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(MINI_BUTTON_DP.dp)
    ) {
        Box(
            modifier = Modifier.size(28.dp),
            contentAlignment = Alignment.Center
        ) {
            val iconTint = tint
                ?: if (enabled) MaterialTheme.colorScheme.onSurfaceVariant
                else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
            if (toggleExpanded == null) {
                Icon(
                    imageVector = icon,
                    contentDescription = contentDescription,
                    modifier = Modifier.size(20.dp),
                    tint = iconTint
                )
            } else {
                PlaylistToggleIcon(
                    expanded = toggleExpanded,
                    contentDescription = contentDescription,
                    iconSize = 20.dp,
                    tint = iconTint,
                )
            }
        }
    }
}

// 切行与回写取样的间隔；点亮另有逐帧通道
private const val MINI_LYRIC_PUBLISH_MS = 50L
// 暂停或歌词不可见时的低频跟随间隔，不占 vsync
private const val MINI_LYRIC_IDLE_POLL_MS = 200L
// 超过此帧间隔视为帧钟停摆，位置改用锚点
private const val MINI_LYRIC_STALL_MS = 1_000L
// 超过此回退视为回卷或拖动
private const val MINI_LYRIC_SEEK_TOLERANCE_MS = 1500L