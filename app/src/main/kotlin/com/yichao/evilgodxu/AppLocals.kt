package com.yichao.evilgodxu

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import com.yichao.evilgodxu.di.AppContainer
import com.yichao.evilgodxu.floatingwindow.LocalMiniPlayerController
import com.yichao.evilgodxu.ui.component.CoverVisuals
import com.yichao.evilgodxu.ui.component.LocalCoverVisuals
import com.yichao.evilgodxu.ui.component.LocalProxySources
import com.yichao.evilgodxu.update.LocalUpdateViewModel

// 应用级 CompositionLocal 本体在 :core:components（DependencyLocals.kt），这里只负责注入

// 界面树根部统一注入应用级依赖
@Composable
fun ProvideAppDependencies(container: AppContainer, content: @Composable () -> Unit) {
    // 封面版本与落盘色收成界面层窄接口，共享封面组件不直接依赖播放状态；
    // 两者来自数据层状态流，先收集进组合态，版本号或取色变化时重装接口触发重取
    val playbackState = container.playbackState
    val coverRevision by playbackState.coverRevisionFlow.collectAsState()
    val savedBackgroundColor by playbackState.backgroundColors.state.collectAsState()
    val coverVisuals = remember(playbackState, coverRevision, savedBackgroundColor) {
        CoverVisuals(
            revisionProvider = { coverRevision },
            restoredColorProvider = { savedBackgroundColor.colorsFor(it)?.representative },
            metadataRequester = { playbackState.requestMetadata(it) },
        )
    }
    // 共享对话框只认代理源列表本身，不直连数据层存储
    val proxySources by container.proxySourceStore.sources.collectAsState()
    CompositionLocalProvider(
        LocalCoverVisuals provides coverVisuals,
        LocalProxySources provides proxySources,
        LocalMiniPlayerController provides container.miniPlayerController,
        LocalUpdateViewModel provides container.updateViewModel,
        LocalPlaybackState provides container.playbackState,
        LocalPlaylistStore provides container.playlistStore,
        LocalArtistOrderStore provides container.artistOrderStore,
        LocalAlbumOrderStore provides container.albumOrderStore,
        LocalFavoriteOrderStore provides container.favoriteOrderStore,
        LocalProxySourceStore provides container.proxySourceStore,
        LocalMetadataEnricher provides container.metadataEnricher,
        LocalPlaylistRefresher provides container.playlistRefresher,
        LocalApplication provides container.application,
        LocalSettingsRepository provides container.settingsRepository,
        LocalReplayGainBatch provides container.replayGainBatch,
        LocalMixProfileBatch provides container.mixProfileBatch,
        content = content,
    )
}