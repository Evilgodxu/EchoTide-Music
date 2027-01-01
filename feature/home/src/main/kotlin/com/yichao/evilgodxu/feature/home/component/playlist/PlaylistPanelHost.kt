package com.yichao.evilgodxu.feature.home.component.playlist

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.core.data.metadata.MetadataEnricher
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.playlist.AlbumOrderStore
import com.yichao.evilgodxu.core.data.playlist.ArtistOrderStore
import com.yichao.evilgodxu.core.data.playlist.FavoriteOrderStore
import com.yichao.evilgodxu.core.data.playlist.PlaylistStore
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore

// 歌单面板接线：工厂在非组合上下文执行，依赖先取出；页面栈状态变化回报给首页面板
@Composable
internal fun PlaylistPanelHost(
    visible: Boolean,
    // 标题栏高度，非歌手页内容下移
    topInset: Dp,
    // 标题栏是否让位，随页面栈变化上报
    onImmersivePageChange: (Boolean) -> Unit,
    // 是否接管横滑，随页面栈变化上报
    onSwipeBackChange: (Boolean) -> Unit,
    // 关闭面板回播放器；歌手页直达时直接回
    onClose: () -> Unit,
    // 总览页继续左滑进入设置页
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    // 待打开的歌手名，非空时跳转
    pendingArtist: String? = null,
    playbackState: MusicPlaybackState,
    playlistStore: PlaylistStore,
    artistOrderStore: ArtistOrderStore,
    albumOrderStore: AlbumOrderStore,
    favoriteOrderStore: FavoriteOrderStore,
    proxySourceStore: ProxySourceStore,
    metadataEnricher: MetadataEnricher,
    onPendingArtistHandled: () -> Unit = {},
) {
    val context = LocalContext.current
    val viewModel: PlaylistPanelViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                PlaylistPanelViewModel(PlaybackPlaylistPanelSource(playbackState, context, playlistStore))
            }
        },
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    // 隐藏后等滑出结束再复位栈；重新显示取消复位
    LaunchedEffect(visible) { viewModel.onVisibleChanged(visible) }
    // 歌手直达：打开该歌手曲目列表并消费请求
    LaunchedEffect(pendingArtist) {
        val artist = pendingArtist?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        viewModel.onPendingArtist(artist)
        onPendingArtistHandled()
    }
    // 页面栈变化同步到首页面板：标题栏让位与横滑让位
    LaunchedEffect(uiState.immersive) { onImmersivePageChange(uiState.immersive) }
    LaunchedEffect(uiState.swipeBackEnabled) { onSwipeBackChange(uiState.swipeBackEnabled) }
    // 一次性关闭请求：回传上层并复位
    LaunchedEffect(uiState.closeRequested) {
        if (!uiState.closeRequested) return@LaunchedEffect
        onClose()
        viewModel.onCloseRequestHandled()
    }
    PlaylistPanel(
        visible = visible,
        uiState = uiState,
        topInset = topInset,
        onOpenSettings = onOpenSettings,
        onOpenSmart = viewModel::onOpenSmart,
        onOpenCustom = viewModel::onOpenCustom,
        onOpenGroup = viewModel::onOpenGroup,
        onOpenAlbum = viewModel::onOpenAlbum,
        onBack = viewModel::onBack,
        onCreateClick = viewModel::onCreateClick,
        onRenameClick = viewModel::onRenameClick,
        onDeleteClick = viewModel::onDeleteClick,
        onCreateConfirm = viewModel::onCreateConfirm,
        onCreateDismiss = viewModel::onCreateDismiss,
        onRenameConfirm = viewModel::onRenameConfirm,
        onRenameDismiss = viewModel::onRenameDismiss,
        onDeleteConfirm = viewModel::onDeleteConfirm,
        onDeleteDismiss = viewModel::onDeleteDismiss,
        modifier = modifier,
        playbackState = playbackState,
        playlistStore = playlistStore,
        artistOrderStore = artistOrderStore,
        albumOrderStore = albumOrderStore,
        favoriteOrderStore = favoriteOrderStore,
        proxySourceStore = proxySourceStore,
        metadataEnricher = metadataEnricher,
    )
}
