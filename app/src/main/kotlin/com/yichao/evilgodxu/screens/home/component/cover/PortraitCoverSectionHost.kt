package com.yichao.evilgodxu.screens.home.component.cover

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.LocalApplication
import com.yichao.evilgodxu.LocalPlaybackState
import com.yichao.evilgodxu.screens.home.compact.player.PortraitCoverSection

// 竖屏封面区接线：工厂在非组合上下文执行，依赖先取出
@Composable
internal fun PortraitCoverSectionHost(
    topBarInset: Dp,
    swipePreviewText: String?,
    modifier: Modifier = Modifier,
) {
    val application = LocalApplication.current
    val playbackState = LocalPlaybackState.current
    val viewModel: PortraitCoverViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                PortraitCoverViewModel(PlaybackPortraitCoverSource(playbackState, application))
            }
        },
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    PortraitCoverSection(
        uiState = uiState,
        onOpenMenu = viewModel::onOpenMenu,
        onDismissMenu = viewModel::onDismissMenu,
        onOnlineCover = viewModel::onOnlineCover,
        onLocalCover = viewModel::onLocalCover,
        onLoadLocalCovers = viewModel::onLoadLocalCovers,
        onSaveCover = viewModel::onSaveCover,
        onLocalCoverSelected = viewModel::onLocalCoverSelected,
        onLocalCoverConfirm = viewModel::onLocalCoverConfirm,
        onLocalCoverCancel = viewModel::onLocalCoverCancel,
        onCandidateSelected = viewModel::onCandidateSelected,
        onSourceSelected = viewModel::onSourceSelected,
        onRefresh = viewModel::onRefresh,
        onCandidateConfirm = viewModel::onCandidateConfirm,
        onCandidateCancel = viewModel::onCandidateCancel,
        onReplaceConfirm = viewModel::onReplaceConfirm,
        onReplaceCancel = viewModel::onReplaceCancel,
        onDismissSaveFailed = viewModel::onDismissSaveFailed,
        onToastConsumed = viewModel::onToastConsumed,
        topBarInset = topBarInset,
        swipePreviewText = swipePreviewText,
        modifier = modifier,
    )
}