package com.yichao.evilgodxu.ui.component.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.ui.icons.AppIcons
import com.yichao.evilgodxu.core.components.R
import com.yichao.evilgodxu.theme.AppAlpha
import com.yichao.evilgodxu.ui.common.DialogCard
import com.yichao.evilgodxu.ui.common.ExpandDirection
import com.yichao.evilgodxu.ui.common.ExpandPicker
import com.yichao.evilgodxu.ui.component.rememberOnlinePlatformOptions

/**
 * 刷新封面与刷新歌词共用的候选选择对话框。
 * 框架统一，候选内容由调用方注入。
 * 内容区 weight 且高度封顶，不挤压底部按钮。
 */
@Composable
public fun RefreshCandidateDialog(
    visible: Boolean,
    searching: Boolean,
    saving: Boolean,
    candidates: List<NeteaseSongSearchResult>,
    selectedId: Long?,
    source: MusicSearchSource,
    titleText: String,
    refreshLabel: String,
    noCandidatesText: String,
    onSourceSelected: (MusicSearchSource) -> Unit,
    onRefresh: () -> Unit,
    onCandidateSelected: (NeteaseSongSearchResult) -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    candidateItem: @Composable (NeteaseSongSearchResult, Boolean) -> Unit,
    footer: (@Composable ColumnScope.() -> Unit)? = null,
) {
    if (!visible) return
    DialogCard(onDismiss = onCancel) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            RefreshCandidateContent(
                titleText = titleText,
                refreshLabel = refreshLabel,
                noCandidatesText = noCandidatesText,
                searching = searching,
                saving = saving,
                candidates = candidates,
                selectedId = selectedId,
                source = source,
                onSourceSelected = onSourceSelected,
                onRefresh = onRefresh,
                onCandidateSelected = onCandidateSelected,
                onConfirm = onConfirm,
                onCancel = onCancel,
                candidateItem = candidateItem,
            )
            footer?.invoke(this)
        }
    }
}

// 标题行 + 候选状态 + 底部双按钮
@Composable
public fun RefreshCandidateContent(
    titleText: String,
    refreshLabel: String,
    noCandidatesText: String,
    searching: Boolean,
    saving: Boolean,
    candidates: List<NeteaseSongSearchResult>,
    selectedId: Long?,
    source: MusicSearchSource,
    onSourceSelected: (MusicSearchSource) -> Unit,
    onRefresh: () -> Unit,
    onCandidateSelected: (NeteaseSongSearchResult) -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    candidateItem: @Composable (NeteaseSongSearchResult, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 标题居中，点击向下选来源；右侧刷新
        Box(Modifier.fillMaxWidth()) {
            val platformOptions = rememberOnlinePlatformOptions()
            val currentPlatform = platformOptions.firstOrNull { it.source == source }
            ExpandPicker(
                options = platformOptions,
                selected = currentPlatform,
                enabled = !searching,
                expandDirection = ExpandDirection.Down,
                modifier = Modifier.align(Alignment.Center),
                trigger = {
                    Text(
                        text = titleText,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 16.sp,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                },
                itemContent = { platform, _ ->
                    Text(
                        text = platform.name,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 13.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                },
                onItemClick = { platform -> onSourceSelected(platform.source) },
            )
            IconButton(
                onClick = onRefresh,
                enabled = !searching,
                modifier = Modifier.align(Alignment.CenterEnd),
            ) {
                Icon(
                    imageVector = AppIcons.Refresh,
                    contentDescription = refreshLabel,
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        // 内容区可缩放，不挤压底部按钮
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false),
            contentAlignment = Alignment.Center,
        ) {
            when {
                searching -> CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                candidates.isEmpty() -> Text(
                    text = noCandidatesText,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                ) {
                    items(candidates, key = { it.id }) { candidate ->
                        candidateItem(candidate, candidate.id == selectedId)
                    }
                }
            }
        }
        // 底部双按钮：确定与取消同色，仅禁用态降低文字对比
        val confirmEnabled = selectedId != null && !saving
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = AppAlpha.DialogButtonSurface),
                onClick = onCancel,
            ) {
                Text(
                    text = stringResource(R.string.music_panel_rename_cancel),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp),
                )
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = AppAlpha.DialogButtonSurface),
                enabled = confirmEnabled,
                onClick = onConfirm,
            ) {
                Box(
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        stringResource(R.string.music_panel_rename_confirm),
                        color = when {
                            saving -> Color.Transparent
                            confirmEnabled -> MaterialTheme.colorScheme.onSurfaceVariant
                            else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = AppAlpha.Disabled)
                        },
                    )
                    if (saving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
