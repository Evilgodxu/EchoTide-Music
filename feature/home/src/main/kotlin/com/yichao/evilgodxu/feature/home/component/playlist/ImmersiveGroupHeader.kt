package com.yichao.evilgodxu.feature.home.component.playlist

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.model.TrackSwitchKind
import com.yichao.evilgodxu.core.ui.theme.AppShape
import com.yichao.evilgodxu.feature.home.component.player.HomeImmersiveCover
import com.yichao.evilgodxu.feature.home.component.player.SweepInfoLine

// 矮屏头高最多占半屏，给标签与列表留出空间
internal const val IMMERSIVE_HEADER_MAX_HEIGHT_RATIO = 0.5f

// 与竖屏播放页同口径：封面取全宽正方形，仅在剩余高度不足时收窄高度
internal fun immersiveHeaderHeight(maxWidth: Dp, maxHeight: Dp): Dp =
    minOf(maxWidth, maxHeight * IMMERSIVE_HEADER_MAX_HEIGHT_RATIO)

/**
 * 分组详情页沉浸头图：全宽正方形封面置顶、下缘渐隐，标题叠在下缘。
 * 歌手页与专辑页共用，保证两页头图尺寸与播放页一致。
 */
@Composable
internal fun ImmersiveGroupHeader(
    track: MusicTrack?,
    title: String,
    subtitle: String,
    height: Dp,
) {
    Box(modifier = Modifier.fillMaxWidth().height(height)) {
        HomeImmersiveCover(
            track = track,
            // 换分组是整页跳转，无方向；同图不重播过渡
            kind = TrackSwitchKind.Select,
            modifier = Modifier.fillMaxSize(),
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = 20.dp, end = 20.dp, bottom = 16.dp),
        ) {
            // 与播放页同款扫掠揭示：进页时标题与副标题从左向右显影，改名后原地切换
            SweepInfoLine(
                text = title,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                textAlign = TextAlign.Start,
                revealOnFirstAppear = true,
                modifier = Modifier.fillMaxWidth(),
            )
            SweepInfoLine(
                text = subtitle,
                fontSize = 12.sp,
                fontWeight = FontWeight.Normal,
                color = Color.White.copy(alpha = 0.75f),
                textAlign = TextAlign.Start,
                revealOnFirstAppear = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * 沉浸页标签栏：选中项高亮加下划线。
 * 标签须按最大固有宽度定宽，下划线才不会撑满整行。
 */
@Composable
internal fun ImmersiveTabBar(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (index: Int) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        labels.forEachIndexed { index, label ->
            val isSelected = index == selectedIndex
            Column(
                modifier = Modifier
                    .width(IntrinsicSize.Max)
                    .clip(AppShape.Micro)
                    .clickable { onSelect(index) }
                    .padding(vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    // 字重不变，避免标签宽度与下划线抖动
                    text = label,
                    color = if (isSelected) Color.White else Color.White.copy(alpha = 0.6f),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(
                            color = if (isSelected) Color.White else Color.Transparent,
                            shape = RoundedCornerShape(1.dp),
                        ),
                )
            }
        }
    }
}
