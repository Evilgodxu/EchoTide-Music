package com.yichao.evilgodxu.feature.home.component.dialog

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore
import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.core.ui.AppIcons
import com.yichao.evilgodxu.core.ui.DialogCard
import com.yichao.evilgodxu.core.ui.ExpandDirection
import com.yichao.evilgodxu.core.ui.ExpandPicker
import com.yichao.evilgodxu.core.ui.RemoteCover
import com.yichao.evilgodxu.feature.home.R
import com.yichao.evilgodxu.feature.home.component.rememberOnlinePlatformOptions

// 无损升级：按来源搜原曲，确认后下载无损版替换本地文件。
// 升级中不可关闭，失败保留供重试；状态来自 ViewModel，本组件只负责渲染
@Composable
internal fun LosslessUpgradeDialog(
    visible: Boolean,
    uiState: LosslessUpgradeUiState,
    proxySourceStore: ProxySourceStore,
    onSourceSelect: (MusicSearchSource) -> Unit,
    onRefresh: () -> Unit,
    onCandidateSelect: (NeteaseSongSearchResult) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible || uiState.trackId == null) return
    val actionsEnabled = !uiState.isSearching && !uiState.busy
    DialogCard(onDismiss = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 标题行：居中来源名可展开平台，右侧刷新
            Box(Modifier.fillMaxWidth()) {
                val platformOptions = rememberOnlinePlatformOptions(proxySourceStore = proxySourceStore)
                // 当前平台不在候选时回退平台键
                val currentPlatformName = platformOptions.firstOrNull { it.source == uiState.source }?.name
                    ?: uiState.source.key
                val currentPlatform = platformOptions.firstOrNull { it.source == uiState.source }
                ExpandPicker(
                    options = platformOptions,
                    selected = currentPlatform,
                    enabled = actionsEnabled,
                    expandDirection = ExpandDirection.Down,
                    modifier = Modifier.align(Alignment.Center),
                    trigger = {
                        Text(
                            text = currentPlatformName,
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
                    onItemClick = { platform -> onSourceSelect(platform.source) },
                )
                IconButton(
                    onClick = onRefresh,
                    enabled = actionsEnabled,
                    modifier = Modifier.align(Alignment.CenterEnd),
                ) {
                    Icon(
                        imageVector = AppIcons.Refresh,
                        contentDescription = stringResource(R.string.home_upgrade_lossless_title),
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            // 候选卡片：封面/标题/艺术家，点击选中
            when {
                uiState.isSearching -> {
                    CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                }
                uiState.candidates.isEmpty() -> {
                    Text(
                        stringResource(R.string.home_upgrade_lossless_no_candidates),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(uiState.candidates, key = { it.id }) { candidate ->
                        val selected = candidate.id == uiState.selectedCandidateId
                        Column(
                            modifier = Modifier
                                .width(112.dp)
                                .clickable { onCandidateSelect(candidate) },
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                border = if (selected) {
                                    BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                                } else null,
                            ) {
                                val coverUrl = candidate.coverUrl?.takeIf { it.isNotBlank() }
                                Box(
                                    modifier = Modifier
                                        .size(96.dp)
                                        .clip(RoundedCornerShape(8.dp)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    if (coverUrl != null) {
                                        RemoteCover(
                                            url = coverUrl,
                                            contentDescription = candidate.title,
                                            targetSize = 96.dp,
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    } else {
                                        Icon(
                                            imageVector = AppIcons.MusicNote,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(32.dp),
                                        )
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(1.dp))
                            Text(
                                text = candidate.title,
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 11.sp,
                                lineHeight = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = candidate.artist,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 10.sp,
                                lineHeight = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            // 最近一次升级失败提示
            uiState.error?.let { error ->
                Text(
                    text = error,
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            // 按钮升级中禁用并显示进度
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = .08f),
                    onClick = onDismiss,
                ) {
                    Text(
                        stringResource(R.string.home_upgrade_cancel),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp),
                    )
                }
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (uiState.selectedCandidateId != null && !uiState.busy) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant
                    },
                    onClick = onConfirm,
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            stringResource(R.string.home_upgrade_lossless_confirm),
                            color = if (uiState.busy) {
                                Color.Transparent
                            } else if (uiState.selectedCandidateId != null) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                        if (uiState.busy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        }
                    }
                }
            }
        }
    }
}
