package com.yichao.evilgodxu.feature.settings.level.storage

import androidx.annotation.StringRes
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.core.common.formatBytes
import com.yichao.evilgodxu.core.data.cache.CacheDetail
import com.yichao.evilgodxu.core.data.cache.CacheFile
import com.yichao.evilgodxu.core.data.cache.CacheUsage
import com.yichao.evilgodxu.core.data.cache.StorageCategory
import com.yichao.evilgodxu.core.data.cache.StorageGroup
import com.yichao.evilgodxu.core.ui.AppDialog
import com.yichao.evilgodxu.core.ui.AppIcons
import com.yichao.evilgodxu.core.ui.DialogOption
import com.yichao.evilgodxu.core.ui.LIST_EDGE_FADE_BOTTOM_PADDING_DP
import com.yichao.evilgodxu.core.ui.theme.AppAlpha
import com.yichao.evilgodxu.core.ui.theme.AppShape
import com.yichao.evilgodxu.core.ui.theme.AppSpacing
import com.yichao.evilgodxu.core.ui.theme.EchoTideTheme
import com.yichao.evilgodxu.core.ui.verticalListEdgeFade
import com.yichao.evilgodxu.feature.settings.R

// 提示行展开后高度 40dp
private val REFRESH_ROW_HEIGHT = 40.dp

// 存储明细：总览 + 可展开分组 + 分类文件明细 + 清理
@Composable
internal fun CacheUsageGroups(
    state: CacheUiState,
    onRefresh: () -> Unit,
    onToggleGroup: (StorageGroup) -> Unit,
    onToggleCategory: (StorageCategory) -> Unit,
    onClearCategory: (StorageCategory) -> Unit,
    onClearQuick: () -> Unit,
    innerPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val refreshState = rememberPullToRefreshState()
    var confirmingClearAll by remember { mutableStateOf(false) }
    // 音频与歌词删除后要重新下载或重新解析，单独确认
    var confirmingCategory by remember { mutableStateOf<StorageCategory?>(null) }
    PullToRefreshBox(
        isRefreshing = state.refreshing,
        onRefresh = onRefresh,
        state = refreshState,
        // 不用默认指示器，改由顶部加载行提示
        indicator = {},
        modifier = modifier
            .fillMaxSize()
            .consumeWindowInsets(innerPadding)
            .padding(innerPadding),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 提示行参与布局，展开时下推明细
            RefreshLoadingRow(refreshState, state.refreshing)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    // 无底部栏代管，末项避让导航栏
                    .navigationBarsPadding()
                    .padding(horizontal = 16.dp)
                    .verticalListEdgeFade()
                    .verticalScroll(rememberScrollState())
                    // 顶部沿用首卡 20dp 上边距，底部小边距让末卡底缘入渐隐收尾
                    .padding(bottom = LIST_EDGE_FADE_BOTTOM_PADDING_DP),
            ) {
                CacheSummary(
                    totalBytes = state.totalBytes,
                    quickClearBytes = state.quickClearBytes,
                    clearing = state.clearing,
                    onClear = { confirmingClearAll = true },
                )
                StorageGroup.entries.forEach { group ->
                    val usages = state.usages.filter { it.category.group == group }
                    StorageGroupCard(
                        group = group,
                        usages = usages,
                        state = state,
                        onToggleGroup = onToggleGroup,
                        onToggleCategory = onToggleCategory,
                        onClearCategory = { category -> confirmingCategory = category },
                    )
                }
            }
        }
    }
    if (confirmingClearAll) {
        ClearConfirmDialog(
            quickClearBytes = state.quickClearBytes,
            onDismiss = { confirmingClearAll = false },
            onConfirm = {
                confirmingClearAll = false
                onClearQuick()
            },
        )
    }
    confirmingCategory?.let { category ->
        CategoryClearDialog(
            category = category,
            sizeBytes = state.usages.firstOrNull { it.category == category }?.sizeBytes ?: 0L,
            onDismiss = { confirmingCategory = null },
            onConfirm = {
                confirmingCategory = null
                onClearCategory(category)
            },
        )
    }
}

// 总览：总占用与可清理量，清理入口在下方
@Composable
private fun CacheSummary(
    totalBytes: Long,
    quickClearBytes: Long,
    clearing: Boolean,
    onClear: () -> Unit,
) {
    Card(
        shape = AppShape.Container,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = AppSpacing.SectionTop),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = AppSpacing.RowHorizontal, vertical = 16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.cache_summary_total),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = formatBytes(totalBytes),
                        fontSize = 26.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Text(
                    text = stringResource(R.string.cache_summary_clearable, formatBytes(quickClearBytes)),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // 清理范围写在按钮上方，避免误删歌单与设置
            Text(
                text = stringResource(R.string.cache_scope_hint),
                modifier = Modifier.padding(top = 6.dp),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = AppAlpha.Secondary),
            )
            Button(
                onClick = onClear,
                enabled = quickClearBytes > 0 && !clearing,
                shape = AppShape.Control,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp),
            ) {
                Text(
                    text = when {
                        clearing -> stringResource(R.string.cache_clearing)
                        quickClearBytes > 0 -> stringResource(R.string.cache_clear_with_size, formatBytes(quickClearBytes))
                        else -> stringResource(R.string.cache_none_clearable)
                    },
                )
            }
        }
    }
}

// 分组：左上角小字标题带合计，点击展开卡内分类
@Composable
private fun StorageGroupCard(
    group: StorageGroup,
    usages: List<CacheUsage>,
    state: CacheUiState,
    onToggleGroup: (StorageGroup) -> Unit,
    onToggleCategory: (StorageCategory) -> Unit,
    onClearCategory: (StorageCategory) -> Unit,
) {
    // 空组不出现在列表里
    if (usages.isEmpty() || usages.all { it.fileCount == 0 }) return
    val expanded = group in state.expandedGroups
    val totalBytes = usages.sumOf { it.sizeBytes }
    Card(
        shape = AppShape.Container,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = AppSpacing.SectionBottom),
    ) {
        Column(modifier = Modifier.animateContentSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onToggleGroup(group) }
                    .padding(horizontal = AppSpacing.RowHorizontal, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(group.labelRes),
                        fontSize = 15.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = pluralStringResource(
                            R.plurals.cache_group_usage,
                            usages.size,
                            usages.size,
                            formatBytes(totalBytes),
                        ),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = AppAlpha.Secondary),
                    )
                }
                Icon(
                    imageVector = AppIcons.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .size(20.dp)
                        .rotate(if (expanded) 90f else 0f),
                )
            }
            if (expanded) {
                Column(modifier = Modifier.padding(bottom = 6.dp)) {
                    usages.filter { it.fileCount > 0 }.forEach { usage ->
                        CategoryRow(
                            usage = usage,
                            expanded = state.expandedCategory == usage.category,
                            clearing = state.clearingCategory == usage.category,
                            onToggle = { onToggleCategory(usage.category) },
                            onClear = { onClearCategory(usage.category) },
                        )
                        if (state.expandedCategory == usage.category) {
                            CategoryDetail(category = usage.category, detail = state.detail)
                        }
                    }
                }
            }
        }
    }
}

// 分类行：名称、文件数、体积，可清理的右侧给入口
@Composable
private fun CategoryRow(
    usage: CacheUsage,
    expanded: Boolean,
    clearing: Boolean,
    onToggle: () -> Unit,
    onClear: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !clearing, onClick = onToggle)
            .padding(start = AppSpacing.RowHorizontal, end = 8.dp)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = AppIcons.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .size(16.dp)
                .rotate(if (expanded) 90f else 0f),
        )
        Spacer(modifier = Modifier.size(8.dp))
        Text(
            text = stringResource(usage.category.labelRes),
            modifier = Modifier.weight(1f),
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = pluralStringResource(
                R.plurals.cache_file_count,
                usage.fileCount,
                usage.fileCount,
            ),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = AppAlpha.Secondary),
        )
        Spacer(modifier = Modifier.size(10.dp))
        Text(
            text = formatBytes(usage.sizeBytes),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = AppAlpha.Secondary),
        )
        if (usage.category.clearable) {
            TextButton(
                onClick = onClear,
                enabled = !clearing && usage.fileCount > 0,
                modifier = Modifier.padding(start = 4.dp),
            ) {
                Text(
                    text = stringResource(if (clearing) R.string.cache_clearing else R.string.cache_clear_item),
                    fontSize = 13.sp,
                )
            }
        } else {
            Spacer(modifier = Modifier.size(12.dp))
        }
    }
}

// 文件明细：底色内嵌，列最大的若干项
@Composable
private fun CategoryDetail(
    category: StorageCategory,
    detail: CacheDetail?,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = AppSpacing.RowHorizontal)
            .padding(start = 24.dp, bottom = 8.dp),
    ) {
        if (detail == null || detail.category != category) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    modifier = Modifier.size(12.dp),
                    strokeWidth = 2.dp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.size(8.dp))
                Text(
                    text = stringResource(R.string.cache_detail_loading),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return@Column
        }
        if (detail.files.isEmpty()) {
            Text(
                text = stringResource(R.string.cache_detail_empty),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }
        detail.files.forEach { file ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = file.name,
                    modifier = Modifier.weight(1f),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = AppAlpha.Secondary),
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                )
                Spacer(modifier = Modifier.size(12.dp))
                Text(
                    text = formatBytes(file.sizeBytes),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = AppAlpha.Disabled),
                )
            }
        }
        if (detail.totalCount > detail.files.size) {
            Text(
                text = pluralStringResource(
                    R.plurals.cache_detail_truncated,
                    detail.totalCount,
                    detail.files.size,
                    detail.totalCount,
                ),
                modifier = Modifier.padding(top = 4.dp),
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = AppAlpha.Disabled),
            )
        }
    }
}

// 清全部前确认，避免误触
@Composable
private fun ClearConfirmDialog(
    quickClearBytes: Long,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AppDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.cache_clear_title),
    ) {
        Text(
            text = stringResource(R.string.cache_clear_message, formatBytes(quickClearBytes)),
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        DialogOption(
            label = stringResource(R.string.cache_clear_confirm),
            onClick = onConfirm,
        )
        DialogOption(
            label = stringResource(R.string.cache_clear_cancel),
            onClick = onDismiss,
        )
    }
}

// 音频与歌词删除后要重下或重新解析，单独确认
@Composable
private fun CategoryClearDialog(
    category: StorageCategory,
    sizeBytes: Long,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AppDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.cache_clear_item_title, stringResource(category.labelRes)),
    ) {
        Text(
            text = stringResource(
                when (category) {
                    StorageCategory.AUDIO -> R.string.cache_clear_audio_message
                    StorageCategory.LYRIC -> R.string.cache_clear_lyric_message
                    else -> R.string.cache_clear_item_message
                },
                formatBytes(sizeBytes),
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 8.dp),
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        DialogOption(
            label = stringResource(R.string.cache_clear_confirm),
            onClick = onConfirm,
        )
        DialogOption(
            label = stringResource(R.string.cache_clear_cancel),
            onClick = onDismiss,
        )
    }
}

// 提示行随下拉展开，按整行裁剪；分下拉/松开两段
@Composable
private fun RefreshLoadingRow(state: PullToRefreshState, refreshing: Boolean) {
    val expanded = state.distanceFraction.coerceIn(0f, 1f)
    // 收尾期间保持加载中，收起后再复位
    var settlingAfterRefresh by remember { mutableStateOf(false) }
    LaunchedEffect(refreshing, expanded <= 0f) {
        when {
            refreshing -> settlingAfterRefresh = true
            expanded <= 0f -> settlingAfterRefresh = false
        }
    }
    // 手势驱动为下拉，动画为收回
    val pulling = !state.isAnimating
    val loading = refreshing || settlingAfterRefresh
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(REFRESH_ROW_HEIGHT * expanded)
            .clipToBounds(),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .requiredHeight(REFRESH_ROW_HEIGHT),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when {
                loading -> {
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(modifier = Modifier.size(8.dp))
                    Text(
                        text = stringResource(R.string.cache_refreshing),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                // 收回途中不显示文案
                pulling -> Text(
                    text = stringResource(
                        if (expanded >= 1f) R.string.cache_release_refresh
                        else R.string.cache_pull_refresh
                    ),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// 分组名取自资源
@get:StringRes
private val StorageGroup.labelRes: Int
    get() = when (this) {
        StorageGroup.IMAGE -> R.string.cache_group_image
        StorageGroup.MEDIA -> R.string.cache_group_media
        StorageGroup.RUNTIME -> R.string.cache_group_runtime
        StorageGroup.PLAYBACK -> R.string.cache_group_playback
        StorageGroup.LIBRARY -> R.string.cache_group_library
        StorageGroup.SETTINGS -> R.string.cache_group_settings
        StorageGroup.UNCLAIMED -> R.string.cache_group_unclaimed
    }

// 分类名取自资源
@get:StringRes
private val StorageCategory.labelRes: Int
    get() = when (this) {
        StorageCategory.COVER_CURRENT -> R.string.cache_category_cover_current
        StorageCategory.COVER_LARGE -> R.string.cache_category_cover_large
        StorageCategory.COVER_THUMBNAIL -> R.string.cache_category_cover_thumbnail
        StorageCategory.AUDIO -> R.string.cache_category_audio
        StorageCategory.LYRIC -> R.string.cache_category_lyric
        StorageCategory.TEMP_FILE -> R.string.cache_category_temp
        StorageCategory.LOG -> R.string.cache_category_log
        StorageCategory.UPDATE_PACKAGE -> R.string.cache_category_update
        StorageCategory.PROFILE_INSTALL -> R.string.cache_category_profile
        StorageCategory.RECENT_PLAYED -> R.string.cache_category_recent_played
        StorageCategory.SEARCH_HISTORY -> R.string.cache_category_search_history
        StorageCategory.PLAY_QUEUE -> R.string.cache_category_playlist_cache
        StorageCategory.BOOT_MIRROR -> R.string.cache_category_boot_mirror
                StorageCategory.PLAYLIST -> R.string.cache_category_playlist
        StorageCategory.FAVORITE_ORDER -> R.string.cache_category_favorite_order
        StorageCategory.ARTIST_ORDER -> R.string.cache_category_artist_order
        StorageCategory.ALBUM_ORDER -> R.string.cache_category_album_order
        StorageCategory.MIX_PROFILE -> R.string.cache_category_mix_profile
        StorageCategory.PROXY_SOURCE -> R.string.cache_category_proxy_source
        StorageCategory.SETTINGS -> R.string.cache_category_settings
        StorageCategory.MINI_PLAYER_LAYOUT -> R.string.cache_category_mini_player_layout
        StorageCategory.UPDATE_INFO -> R.string.cache_category_update_info
        StorageCategory.RESIDUE_CACHE -> R.string.cache_category_residue_cache
        StorageCategory.RESIDUE_PRIVATE -> R.string.cache_category_residue_private
        StorageCategory.RESIDUE_EXTERNAL -> R.string.cache_category_residue_external
        StorageCategory.RESIDUE_MEDIA -> R.string.cache_category_residue_media
    }

// 预览样本：覆盖缓存、数据与残留
private fun previewState() = CacheUiState(
    usages = listOf(
        CacheUsage(StorageCategory.COVER_CURRENT, 1, 75_000),
        CacheUsage(StorageCategory.COVER_LARGE, 3, 1_150_000),
        CacheUsage(StorageCategory.COVER_THUMBNAIL, 165, 1_060_000),
        CacheUsage(StorageCategory.AUDIO, 128, 4_900_000_000),
        CacheUsage(StorageCategory.LYRIC, 64, 2_400_000),
        CacheUsage(StorageCategory.PLAYLIST, 1, 3_200),
        CacheUsage(StorageCategory.RESIDUE_PRIVATE, 2, 32),
    ),
    expandedGroups = setOf(StorageGroup.IMAGE),
    expandedCategory = StorageCategory.COVER_LARGE,
    detail = CacheDetail(
        category = StorageCategory.COVER_LARGE,
        files = listOf(
            CacheFile("large_cover_f6b1e904.webp", 650_000),
            CacheFile("large_cover_f6b17506.webp", 368_000),
        ),
        totalCount = 3,
    ),
)

@Preview(name = "存储管理 · 窄窗", widthDp = 412, heightDp = 860, showBackground = true)
@Composable
private fun CacheUsageGroupsPreview() {
    EchoTideTheme {
        CacheUsageGroups(
            state = previewState(),
            onRefresh = {},
            onToggleGroup = {},
            onToggleCategory = {},
            onClearCategory = {},
            onClearQuick = {},
            innerPadding = PaddingValues(0.dp),
        )
    }
}
