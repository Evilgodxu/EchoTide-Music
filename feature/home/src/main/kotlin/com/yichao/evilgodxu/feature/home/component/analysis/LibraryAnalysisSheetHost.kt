package com.yichao.evilgodxu.feature.home.component.analysis

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.core.data.metadata.MetadataEnricher
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState

// 曲库分析面板接线：工厂在非组合上下文执行，依赖先取出
@Composable
internal fun LibraryAnalysisSheetHost(
    visible: Boolean,
    playbackState: MusicPlaybackState,
    metadataEnricher: MetadataEnricher,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val viewModel: LibraryAnalysisViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                LibraryAnalysisViewModel(
                    PlaybackLibraryAnalysisSource(playbackState, context, metadataEnricher)
                )
            }
        },
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    LibraryAnalysisSheet(
        visible = visible,
        uiState = uiState,
        onFormatSelected = viewModel::onFormatSelected,
        onDismiss = onDismiss,
    )
}
