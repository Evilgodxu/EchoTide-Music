package com.yichao.evilgodxu.feature.home.component.search

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.core.ui.AppIcons
import com.yichao.evilgodxu.feature.home.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// 标签最大宽 180dp，超长关键词截断
private val TagMaxWidth = 180.dp

// 标签 10dp 圆角，12% 白填充、18% 白描边。
// 用半透明白而非底色，任意渐变底色都成立。
private val TagShape = RoundedCornerShape(10.dp)
private val TagHeight = 32.dp
private val TagFill = Color.White.copy(alpha = 0.12f)
private val TagBorder = Color.White.copy(alpha = 0.18f)
private val TagTextColor = Color.White.copy(alpha = 0.92f)

// 上滑越过 20dp 进入待清理，最多抬起 28dp；抬起量映射为淡出与微缩
private val TagSwipeClearDistance = 20.dp
private val TagSwipeMaxLift = 28.dp
private const val TagSwipeFade = 0.65f
private const val TagSwipeShrink = 0.06f

// 渐隐 40dp，仅在有横滑余量时绘制
private val TagFadeWidth = 40.dp

// 认领标签行的横向余量与余速，避免拖标签时翻页；纵向放行
private val TagScrollBlocker = object : NestedScrollConnection {
    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset = Offset(available.x, 0f)

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
        Velocity(available.x, 0f)
}

/** 标签上滑清理：向上抬起为正，越过阈值进入待清理，拖回阈值以下取消 */
@Stable
internal class SearchHistoryTagSwipe(
    private val clearDistancePx: Float,
    private val maxLiftPx: Float,
) {
    var liftedPx by mutableFloatStateOf(0f)
        private set

    var armed by mutableStateOf(false)
        private set

    // 0..1，越过阈值后保持 1 供视觉淡出定格
    val progress: Float
        get() = if (clearDistancePx <= 0f) 1f else (liftedPx / clearDistancePx).coerceIn(0f, 1f)

    // deltaY 为手指纵向位移，向上为负
    fun dragBy(deltaY: Float) {
        liftedPx = (liftedPx - deltaY).coerceIn(0f, maxLiftPx)
        armed = liftedPx >= clearDistancePx
    }

    fun settleTo(lifted: Float) {
        liftedPx = lifted.coerceIn(0f, maxLiftPx)
        if (liftedPx < clearDistancePx) armed = false
    }

    // 松手：待清理态返回 true 由调用方移除该标签
    fun release(): Boolean {
        val clear = armed
        armed = false
        return clear
    }

    fun cancel() {
        armed = false
    }
}

// 搜索历史：单行横滑标签，历史增减不影响区块高度；底部锚定时刷新收在清空右侧
@Composable
internal fun SearchHistoryTags(
    history: List<String>,
    onQueryClick: (String) -> Unit,
    onRemove: (String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    onRefresh: (() -> Unit)? = null,
    refreshEnabled: Boolean = true,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // 下 4dp 是标签贴标题，顶部留白交给外层布局
                .padding(start = 12.dp, end = 12.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SearchSectionLabel(
                text = stringResource(R.string.music_panel_search_history_recent),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SearchPanelAction(
                    icon = AppIcons.Delete,
                    label = stringResource(R.string.music_panel_search_history_clear_action),
                    onClick = onClear,
                )
                if (onRefresh != null) {
                    SearchPanelAction(
                        icon = AppIcons.Refresh,
                        label = stringResource(R.string.music_panel_search_refresh),
                        enabled = refreshEnabled,
                        onClick = onRefresh,
                    )
                }
            }
        }
        val listState = rememberLazyListState()
        val fadeWidthPx = with(LocalDensity.current) { TagFadeWidth.toPx() }
        // 到尽头的一侧不渐隐，否则白压暗边上的标签
        val fadeLeading = listState.canScrollBackward
        val fadeTrailing = listState.canScrollForward
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .nestedScroll(TagScrollBlocker)
        ) {
            LazyRow(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                    .drawWithContent {
                        drawContent()
                        // DstOut 抹透明度，不叠底色渐变，避免留色带
                        if (fadeLeading) {
                            drawRect(
                                brush = Brush.horizontalGradient(
                                    colors = listOf(Color.Black, Color.Transparent),
                                    startX = 0f,
                                    endX = fadeWidthPx,
                                ),
                                blendMode = BlendMode.DstOut,
                            )
                        }
                        if (fadeTrailing) {
                            drawRect(
                                brush = Brush.horizontalGradient(
                                    colors = listOf(Color.Transparent, Color.Black),
                                    startX = size.width - fadeWidthPx,
                                    endX = size.width,
                                ),
                                blendMode = BlendMode.DstOut,
                            )
                        }
                    },
                contentPadding = PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(history, key = { it }) { query ->
                    SearchHistoryTag(
                        query = query,
                        onClick = { onQueryClick(query) },
                        onRemove = { onRemove(query) },
                    )
                }
            }
        }
    }
}

// 点正文检索；上滑抬起标签，越阈值后松手删除该条，未松手拖回即取消
@Composable
private fun SearchHistoryTag(
    query: String,
    onClick: () -> Unit,
    onRemove: () -> Unit,
) {
    val density = LocalDensity.current
    val clearDistancePx = with(density) { TagSwipeClearDistance.toPx() }
    val maxLiftPx = with(density) { TagSwipeMaxLift.toPx() }
    val swipe = remember(clearDistancePx, maxLiftPx) {
        SearchHistoryTagSwipe(clearDistancePx, maxLiftPx)
    }
    val scope = rememberCoroutineScope()
    var settleJob by remember { mutableStateOf<Job?>(null) }
    val currentOnRemove by rememberUpdatedState(onRemove)
    val deleteLabel = stringResource(R.string.music_panel_search_history_delete)

    fun settleBack() {
        settleJob?.cancel()
        swipe.cancel()
        settleJob = scope.launch {
            animate(
                initialValue = swipe.liftedPx,
                targetValue = 0f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            ) { value, _ -> swipe.settleTo(value) }
        }
    }

    Row(
        modifier = Modifier
            .widthIn(max = TagMaxWidth)
            .height(TagHeight)
            .graphicsLayer {
                translationY = -swipe.liftedPx
                alpha = 1f - TagSwipeFade * swipe.progress
                val scale = 1f - TagSwipeShrink * swipe.progress
                scaleX = scale
                scaleY = scale
            }
            .clip(TagShape)
            .background(TagFill)
            .border(width = 1.dp, color = TagBorder, shape = TagShape)
            .pointerInput(query, clearDistancePx, maxLiftPx) {
                detectVerticalDragGestures(
                    onDragStart = {
                        settleJob?.cancel()
                        swipe.cancel()
                    },
                    onVerticalDrag = { change, dragAmount ->
                        change.consume()
                        swipe.dragBy(dragAmount)
                    },
                    onDragEnd = {
                        if (swipe.release()) currentOnRemove() else settleBack()
                    },
                    onDragCancel = { settleBack() },
                )
            }
            .clickable(onClick = onClick)
            .semantics {
                // 无独立删除按钮，读屏经自定义操作移除该条
                customActions = listOf(
                    CustomAccessibilityAction(label = deleteLabel) {
                        onRemove()
                        true
                    }
                )
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = query,
            color = TagTextColor,
            fontSize = 12.5.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            // fill=false 让短词按内容收窄
            modifier = Modifier
                .weight(1f, fill = false)
                .padding(horizontal = 12.dp),
        )
    }
}
