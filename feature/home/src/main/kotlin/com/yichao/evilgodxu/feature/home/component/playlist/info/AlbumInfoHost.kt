package com.yichao.evilgodxu.feature.home.component.playlist.info

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.feature.home.R
import com.yichao.evilgodxu.feature.home.component.playlist.EmptyHint

// 专辑「信息」栏接线：工厂在非组合上下文执行，依赖先取出；目标曲目为空时显示空态
@Composable
internal fun AlbumInfoHost(
    track: MusicTrack?,
    // 不可见时不读文件；两页常驻合成树
    visible: Boolean,
    playbackState: MusicPlaybackState,
    proxySourceStore: ProxySourceStore,
) {
    if (track == null) {
        EmptyHint(text = stringResource(R.string.playlist_empty))
        return
    }
    val context = LocalContext.current
    // 按曲目 id 分开实例：换曲即重新读取
    val viewModel: AlbumInfoViewModel = viewModel(
        key = "playlist-album-info-${track.id}",
        factory = viewModelFactory {
            initializer {
                AlbumInfoViewModel(PlaybackAlbumInfoSource(playbackState, context), track)
            }
        },
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(visible, track.id) {
        if (visible) viewModel.onVisible()
    }
    // 一次性写入结果提示，显示后复位
    LaunchedEffect(uiState.fillMessage) {
        val message = uiState.fillMessage ?: return@LaunchedEffect
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        viewModel.onFillMessageShown()
    }
    AlbumInfoContent(
        uiState = uiState,
        onOpenFill = viewModel::onOpenFill,
        onFillSourceSelected = viewModel::onFillSourceSelected,
        onFillReload = viewModel::onFillReload,
        onFillCandidateSelected = viewModel::onFillCandidateSelected,
        onFillConfirm = viewModel::onFillConfirm,
        onFillCancel = viewModel::onFillCancel,
        onFillOverwriteChange = viewModel::onFillOverwriteChange,
        onFillApply = viewModel::onFillApply,
        onFillModeDismiss = viewModel::onFillModeDismiss,
        proxySourceStore = proxySourceStore,
    )
}
