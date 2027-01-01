package com.yichao.evilgodxu.feature.home.component.player.portrait

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yichao.evilgodxu.core.data.settings.LyricLayoutDefaults
import com.yichao.evilgodxu.core.data.settings.homePortraitLyricLayoutFlow
import com.yichao.evilgodxu.core.ui.AppIcons
import com.yichao.evilgodxu.feature.home.R
import com.yichao.evilgodxu.feature.home.component.lyrics.LyricsUiState
import com.yichao.evilgodxu.feature.home.component.player.LyricsPanel
import com.yichao.evilgodxu.feature.home.component.player.libraryEmptyHint
import com.yichao.evilgodxu.feature.home.component.player.textRes
import kotlinx.coroutines.delay

// 歌词微调单次步长（毫秒）
private const val LyricFineTuneStepMs = 100L

// 竖屏歌词区：可见行数按偏好，点击切换微调，长按开菜单
@Composable
internal fun PortraitLyricsSection(
    uiState: LyricsUiState,
    // 授权状态，用于区分空态文案
    mediaAudioGranted: Boolean,
    onVerticalFling: ((next: Boolean) -> Unit)?,
    onLongPress: (Long) -> Unit,
    // 歌词面板的进度取样与跳转链路
    seedLyricPosition: (Long?) -> Long,
    livePositionMs: () -> Long,
    // 长按取实时位置
    lyricPositionMs: () -> Long,
    onLyricPositionSampled: (Long?, Long) -> Unit,
    onRequestMetadata: () -> Unit,
    onSeekToLyricTime: (Long) -> Unit,
    onAdjustLyricsOffset: (Long) -> Unit,
    modifier: Modifier = Modifier,
    // 菜单须挂在本区域，Popup 以调用处为锚点
    menuContent: @Composable () -> Unit = {},
) {
    val context = LocalContext.current
    val homePortraitLayout by context.homePortraitLyricLayoutFlow()
        .collectAsStateWithLifecycle(initialValue = LyricLayoutDefaults.HOME_PORTRAIT_LAYOUT)

    // 高度按行数、字号、行距算，与歌词区一致
    // 末尾补 4dp，避免外层偏矮裁剪歌词。
    val textMeasurer = rememberTextMeasurer()
    val lyricTextStyle = LocalTextStyle.current
    val lyricLineHeight = with(LocalDensity.current) {
        textMeasurer.measure(
            AnnotatedString("歌词"),
            lyricTextStyle.merge(TextStyle(fontSize = homePortraitLayout.fontSizeSp.sp)),
        ).size.height.toDp()
    }
    val lyricsAreaHeight = (lyricLineHeight + 4.dp) * homePortraitLayout.visibleLines +
        homePortraitLayout.lineSpacingDp.dp * (homePortraitLayout.visibleLines - 1) + 4.dp

    // 歌词微调按钮显示状态：点击歌词区切换
    var lyricTuneVisible by remember { mutableStateOf(false) }
    // 调整计数，自增以重置隐藏计时
    var tuneVersion by remember { mutableIntStateOf(0) }
    // 浮动提示：显示当前微调的毫秒数
    var tuneHintText by remember { mutableStateOf("") }
    var tuneHintVersion by remember { mutableIntStateOf(0) }
    // 显示后 2 秒无操作自动隐藏
    LaunchedEffect(lyricTuneVisible, tuneVersion) {
        if (lyricTuneVisible) {
            delay(2000)
            lyricTuneVisible = false
        }
    }
    // 浮动提示暂显后自动消失
    LaunchedEffect(tuneHintVersion) {
        if (tuneHintText.isNotEmpty()) {
            delay(800)
            tuneHintText = ""
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        // 封面与歌词间距（下限）
        Spacer(Modifier.height(8.dp))
        // 高度随可见行数自适应，点击切换微调
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(lyricsAreaHeight),
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (uiState.hasDisplayTrack) {
                    LyricsPanel(
                        trackId = uiState.displayTrackId,
                        lines = uiState.lines,
                        lyricCachePath = uiState.lyricCachePath,
                        lyricFailed = uiState.lyricFailed,
                        isPlaying = uiState.isPlaying,
                        seedLyricPosition = seedLyricPosition,
                        livePositionMs = livePositionMs,
                        onLyricPositionSampled = onLyricPositionSampled,
                        onRequestMetadata = onRequestMetadata,
                        onSeekToLyricTime = onSeekToLyricTime,
                        onClick = { lyricTuneVisible = !lyricTuneVisible },
                        onLongClick = {
                            if (uiState.currentTrackId != null) {
                                // 长按取整曲绝对时间，避免定位错行
                                onLongPress(lyricPositionMs())
                            }
                        },
                        fontSize = homePortraitLayout.fontSizeSp.sp,
                        visibleLines = homePortraitLayout.visibleLines,
                        lineSpacing = homePortraitLayout.lineSpacingDp.dp,
                        alignment = homePortraitLayout.alignment,
                        fadeLines = homePortraitLayout.fadeLines,
                        fadeInsetLines = homePortraitLayout.fadeInsetLines,
                        contentColor = Color.White,
                        onVerticalFling = onVerticalFling,
                    )
                } else {
                    Text(
                        text = stringResource(
                            libraryEmptyHint(mediaAudioGranted, uiState.isScanning).textRes
                        ),
                        fontSize = 14.sp,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 32.dp),
                    )
                }
            }
            // 左减速、右加速，每次一步长
            if (lyricTuneVisible && uiState.canTuneLyrics) {
                IconButton(
                    onClick = {
                        onAdjustLyricsOffset(LyricFineTuneStepMs)
                        tuneVersion++
                        tuneHintText = "+${LyricFineTuneStepMs}ms"
                        tuneHintVersion++
                    },
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 16.dp)
                        .size(34.dp)
                        .background(Color.White.copy(alpha = 0.18f), CircleShape),
                ) {
                    Icon(
                        imageVector = AppIcons.Remove,
                        contentDescription = stringResource(R.string.home_player_lyric_delay),
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
                IconButton(
                    onClick = {
                        onAdjustLyricsOffset(-LyricFineTuneStepMs)
                        tuneVersion++
                        tuneHintText = "-${LyricFineTuneStepMs}ms"
                        tuneHintVersion++
                    },
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 16.dp)
                        .size(34.dp)
                        .background(Color.White.copy(alpha = 0.18f), CircleShape),
                ) {
                    Icon(
                        imageVector = AppIcons.Add,
                        contentDescription = stringResource(R.string.home_player_lyric_advance),
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            // 浮动提示：居中显示微调的毫秒数
            if (tuneHintText.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = tuneHintText,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                    )
                }
            }
            menuContent()
        }
        // 歌词与歌曲信息间距（下限）
        Spacer(Modifier.height(8.dp))
    }
}
