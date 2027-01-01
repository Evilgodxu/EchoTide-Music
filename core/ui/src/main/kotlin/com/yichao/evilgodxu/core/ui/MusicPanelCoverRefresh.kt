package com.yichao.evilgodxu.core.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.core.model.OnlinePlatformOption
import com.yichao.evilgodxu.core.ui.R
import com.yichao.evilgodxu.core.ui.theme.AppShape
import com.yichao.evilgodxu.core.ui.theme.AppAlpha

// 换封面预览显示边长
private val COVER_PREVIEW_DP = 96.dp

// 换封面候选对话框：状态由调用方（ViewModel）提供，本组件只负责渲染
@Composable
public fun CoverRefreshDialog(
    visible: Boolean,
    track: MusicTrack?,
    searching: Boolean,
    candidates: List<NeteaseSongSearchResult>,
    source: MusicSearchSource,
    platformOptions: List<OnlinePlatformOption>,
    selectedId: Long?,
    saving: Boolean,
    onCandidateSelected: (NeteaseSongSearchResult) -> Unit,
    onSourceSelected: (MusicSearchSource) -> Unit,
    onRefresh: () -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    RefreshCandidateDialog(
        visible = visible && track != null,
        searching = searching,
        saving = saving,
        candidates = candidates,
        selectedId = selectedId,
        source = source,
        titleText = platformOptions.firstOrNull { it.source == source }?.name ?: source.key,
        platformOptions = platformOptions,
        refreshLabel = stringResource(R.string.music_panel_refresh_cover),
        noCandidatesText = stringResource(R.string.music_panel_cover_no_candidates),
        onSourceSelected = onSourceSelected,
        onRefresh = onRefresh,
        onCandidateSelected = onCandidateSelected,
        onConfirm = onConfirm,
        onCancel = onCancel,
        candidateItem = { candidate, selected ->
            CoverCandidateItem(candidate = candidate, selected = selected, onSelected = onCandidateSelected)
        },
    )
}

// 封面候选：图 + 标题 + 歌手，元数据补全复用
@Composable
public fun CoverCandidateItem(
    candidate: NeteaseSongSearchResult,
    selected: Boolean,
    onSelected: (NeteaseSongSearchResult) -> Unit,
) {
    Column(
        modifier = Modifier.width(92.dp).clickable { onSelected(candidate) },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = AppShape.Option,
            border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
            color = MaterialTheme.colorScheme.surfaceVariant
        ) {
            RemoteCover(
                url = candidate.coverUrl,
                contentDescription = candidate.title,
                targetSize = 84.dp,
                modifier = Modifier.size(84.dp).clip(AppShape.Option)
            )
        }
        Spacer(modifier = Modifier.height(1.dp))
        Text(
            text = candidate.title,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 11.sp,
            lineHeight = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = candidate.artist,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 10.sp,
            lineHeight = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
public fun CoverReplaceDialog(
    visible: Boolean,
    track: MusicTrack?,
    candidate: NeteaseSongSearchResult?,
    saving: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    if (visible && track != null && candidate != null) {
        DialogCard(onDismiss = onCancel) {
            CoverReplaceContent(
                track = track,
                candidate = candidate,
                saving = saving,
                onConfirm = onConfirm,
                onCancel = onCancel,
                modifier = Modifier.padding(16.dp),
            )
        }
    }
}

@Composable
private fun CoverReplaceContent(
    track: MusicTrack,
    candidate: NeteaseSongSearchResult,
    saving: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(stringResource(R.string.music_panel_cover_replace_title), color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(vertical = 18.dp)) {
            AlbumArt(
                track = track,
                modifier = Modifier.size(COVER_PREVIEW_DP).clip(AppShape.Control),
                // 预览按控件尺寸换算请求档位
                thumbnailSize = coverThumbnailSize(LocalDensity.current, COVER_PREVIEW_DP),
            )
            RemoteCover(
                url = candidate.coverUrl,
                contentDescription = candidate.title,
                targetSize = COVER_PREVIEW_DP,
                modifier = Modifier.size(COVER_PREVIEW_DP).clip(AppShape.Control)
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(shape = AppShape.Control, color = MaterialTheme.colorScheme.onSurface.copy(alpha = AppAlpha.DialogButtonSurface), onClick = onCancel) {
                Text(stringResource(R.string.music_panel_rename_cancel), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp))
            }
            Surface(shape = AppShape.Control, color = MaterialTheme.colorScheme.primary, onClick = { if (!saving) onConfirm() }) {
                Box(modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(R.string.music_panel_rename_confirm),
                        color = if (saving) Color.Transparent else MaterialTheme.colorScheme.onPrimary
                    )
                    if (saving) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    }
                }
            }
        }
    }
}
