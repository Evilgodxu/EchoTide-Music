package com.yichao.evilgodxu.feature.home.component.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.feature.home.LocalHomeDependencies
import com.yichao.evilgodxu.feature.home.compact.player.PortraitTrackInfoSection

// 竖屏歌曲信息区接线：工厂在非组合上下文执行，依赖先取出
@Composable
internal fun PortraitTrackInfoSectionHost(
    onOpenOnlineSearch: (String) -> Unit,
    onOpenArtistPlaylist: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val appContext = LocalContext.current.applicationContext
    val playbackState = LocalHomeDependencies.current.playbackState
    val viewModel: PortraitTrackInfoViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                PortraitTrackInfoViewModel(PlaybackPortraitTrackInfoSource(playbackState, appContext))
            }
        },
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    PortraitTrackInfoSection(
        uiState = uiState,
        onTitleLongPress = viewModel::onTitleLongPress,
        onArtistLongPress = viewModel::onArtistLongPress,
        onDismissMenu = viewModel::onDismissMenu,
        onRenameRequest = viewModel::onRenameRequest,
        onRenameConfirm = viewModel::onRenameConfirm,
        onRenameCancel = viewModel::onRenameCancel,
        onOpenOnlineSearch = onOpenOnlineSearch,
        onOpenArtistPlaylist = onOpenArtistPlaylist,
        modifier = modifier,
    )
}
