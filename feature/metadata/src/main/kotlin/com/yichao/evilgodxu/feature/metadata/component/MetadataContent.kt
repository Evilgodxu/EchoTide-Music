package com.yichao.evilgodxu.feature.metadata.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yichao.evilgodxu.core.data.metadata.TagField
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore
import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.core.ui.AppWindowWidthClass
import com.yichao.evilgodxu.core.ui.PageTopBar
import com.yichao.evilgodxu.feature.metadata.MetadataEditTarget
import com.yichao.evilgodxu.feature.metadata.MetadataMessage
import com.yichao.evilgodxu.feature.metadata.MetadataUiState
import com.yichao.evilgodxu.feature.metadata.R

// 左右留白：窄窗 16dp，宽窗 12dp
private val COMPACT_HORIZONTAL_PADDING = 16.dp
private val EXPANDED_HORIZONTAL_PADDING = 12.dp

// 元数据表单骨架：左右留白随宽度尺寸类调整
@Composable
internal fun MetadataContent(
    windowWidthClass: AppWindowWidthClass,
    proxySourceStore: ProxySourceStore,
    uiState: MetadataUiState,
    onBack: () -> Unit,
    onEditStart: (MetadataEditTarget) -> Unit,
    onEditEnd: () -> Unit,
    onFieldChange: (TagField, String) -> Unit,
    onLyricRawChange: (String) -> Unit,
    onLyricTranslationChange: (Int, String) -> Unit,
    onLyricsDelete: () -> Unit,
    onLyricLineDelete: (Int) -> Unit,
    onLyricReadingClear: (Int) -> Unit,
    onLyricTranslationClear: (Int) -> Unit,
    onLyricsWholeModeToggle: () -> Unit,
    onCoverSelected: (ByteArray) -> Unit,
    onCoverRemoved: () -> Unit,
    onCoverExport: () -> Unit,
    onSameAlbumRequest: () -> Unit,
    onSameAlbumDismiss: () -> Unit,
    onCoverRefreshOpen: () -> Unit,
    onCoverRefreshSourceSelected: (MusicSearchSource) -> Unit,
    onCoverRefreshReload: () -> Unit,
    onCoverRefreshCandidateSelected: (NeteaseSongSearchResult) -> Unit,
    onCoverRefreshConfirm: () -> Unit,
    onCoverRefreshCancel: () -> Unit,
    onFillOpen: () -> Unit,
    onFillSourceSelected: (MusicSearchSource) -> Unit,
    onFillReload: () -> Unit,
    onFillCandidateSelected: (NeteaseSongSearchResult) -> Unit,
    onFillOverwriteChange: (Boolean) -> Unit,
    onFillConfirm: () -> Unit,
    onFillApply: () -> Unit,
    onFillModeDismiss: () -> Unit,
    onFillCancel: () -> Unit,
    onReplayGainCompute: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val horizontalPadding = if (windowWidthClass == AppWindowWidthClass.Compact) {
        COMPACT_HORIZONTAL_PADDING
    } else {
        EXPANDED_HORIZONTAL_PADDING
    }
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            PageTopBar(title = stringResource(R.string.metadata_screen_title), onBack = onBack)
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { innerPadding ->
        Box(Modifier.fillMaxSize()) {
            MetadataForm(
                uiState = uiState,
                proxySourceStore = proxySourceStore,
                onEditStart = onEditStart,
                onEditEnd = onEditEnd,
                onFieldChange = onFieldChange,
                onLyricRawChange = onLyricRawChange,
                onLyricTranslationChange = onLyricTranslationChange,
                onLyricsDelete = onLyricsDelete,
                onLyricLineDelete = onLyricLineDelete,
                onLyricReadingClear = onLyricReadingClear,
                onLyricTranslationClear = onLyricTranslationClear,
                onLyricsWholeModeToggle = onLyricsWholeModeToggle,
                onCoverSelected = onCoverSelected,
                onCoverRemoved = onCoverRemoved,
                onCoverExport = onCoverExport,
                onSameAlbumRequest = onSameAlbumRequest,
                onSameAlbumDismiss = onSameAlbumDismiss,
                onCoverRefreshOpen = onCoverRefreshOpen,
                onCoverRefreshSourceSelected = onCoverRefreshSourceSelected,
                onCoverRefreshReload = onCoverRefreshReload,
                onCoverRefreshCandidateSelected = onCoverRefreshCandidateSelected,
                onCoverRefreshConfirm = onCoverRefreshConfirm,
                onCoverRefreshCancel = onCoverRefreshCancel,
                onFillOpen = onFillOpen,
                onFillSourceSelected = onFillSourceSelected,
                onFillReload = onFillReload,
                onFillCandidateSelected = onFillCandidateSelected,
                onFillOverwriteChange = onFillOverwriteChange,
                onFillConfirm = onFillConfirm,
                onFillApply = onFillApply,
                onFillModeDismiss = onFillModeDismiss,
                onFillCancel = onFillCancel,
                onReplayGainCompute = onReplayGainCompute,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    // 仅留左右白边，底缘留空避免键盘空隙
                    .padding(horizontal = horizontalPadding),
            )
            // 反馈浮层贴在标题区下方的右上角，滚动与键盘都不影响可见
            MetadataFeedbackOverlay(
                message = when (val msg = uiState.message) {
                    is MetadataMessage.Text -> stringResource(msg.resId)
                    is MetadataMessage.Plural ->
                        pluralStringResource(msg.resId, msg.quantity, msg.quantity)
                    null -> null
                },
                messageIsError = uiState.messageIsError,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(top = innerPadding.calculateTopPadding())
                    .navigationBarsPadding()
                    .padding(top = 4.dp, end = 12.dp),
            )
        }
    }
}
