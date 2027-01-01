package com.yichao.evilgodxu.feature.metadata.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore
import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.core.ui.CoverRefreshDialog
import com.yichao.evilgodxu.core.ui.DialogCard
import com.yichao.evilgodxu.feature.metadata.MetadataUiState
import com.yichao.evilgodxu.feature.metadata.R

/** 封面浮层：同专辑选择与在线刷新候选 */
@Composable
internal fun MetadataCoverOverlays(
    uiState: MetadataUiState,
    proxySourceStore: ProxySourceStore,
    onSameAlbumDismiss: () -> Unit,
    onSameAlbumSelected: (ByteArray) -> Unit,
    onCoverRefreshSourceSelected: (MusicSearchSource) -> Unit,
    onCoverRefreshReload: () -> Unit,
    onCoverRefreshCandidateSelected: (NeteaseSongSearchResult) -> Unit,
    onCoverRefreshConfirm: () -> Unit,
    onCoverRefreshCancel: () -> Unit,
) {
    SameAlbumCoverPicker(
        visible = uiState.sameAlbumVisible,
        loading = uiState.sameAlbumLoading,
        covers = uiState.sameAlbumCovers,
        onDismiss = onSameAlbumDismiss,
        onSelected = onSameAlbumSelected,
    )
    CoverRefreshDialog(
        platformOptions = rememberOnlinePlatformOptions(proxySourceStore = proxySourceStore),
        visible = uiState.coverRefreshVisible,
        track = uiState.targetTrack,
        searching = uiState.isCoverSearching || uiState.coverRefreshSaving,
        candidates = uiState.coverCandidates,
        source = uiState.coverRefreshSource,
        selectedId = uiState.coverRefreshSelectedId,
        saving = uiState.coverRefreshSaving,
        onCandidateSelected = onCoverRefreshCandidateSelected,
        onSourceSelected = onCoverRefreshSourceSelected,
        onRefresh = onCoverRefreshReload,
        onConfirm = onCoverRefreshConfirm,
        onCancel = onCoverRefreshCancel,
    )
}

// 同专辑封面：横向候选，选中即回填
@Composable
private fun SameAlbumCoverPicker(
    visible: Boolean,
    loading: Boolean,
    covers: List<ByteArray>,
    onDismiss: () -> Unit,
    onSelected: (ByteArray) -> Unit,
) {
    if (!visible) return
    DialogCard(onDismiss = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.metadata_cover_same_album_title),
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 16.sp,
            )
            Box(
                modifier = Modifier.fillMaxWidth().height(96.dp),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    loading -> Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                        Text(
                            text = stringResource(R.string.metadata_cover_same_album_loading),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp,
                        )
                    }
                    covers.isEmpty() -> Text(
                        text = stringResource(R.string.metadata_cover_same_album_empty),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                    )
                    else -> LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    ) {
                        items(covers) { bytes ->
                            SameAlbumCoverItem(bytes = bytes, onClick = { onSelected(bytes) })
                        }
                    }
                }
            }
        }
    }
}
