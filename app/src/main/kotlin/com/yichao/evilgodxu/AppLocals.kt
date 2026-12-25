package com.yichao.evilgodxu

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import com.yichao.evilgodxu.data.music.analysis.MixProfileBatchController
import com.yichao.evilgodxu.data.music.analysis.ReplayGainBatchController
import com.yichao.evilgodxu.data.music.library.PlaylistRefresher
import com.yichao.evilgodxu.data.music.metadata.MetadataEnricher
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.data.music.proxy.ProxySourceStore
import com.yichao.evilgodxu.data.playlist.AlbumOrderStore
import com.yichao.evilgodxu.data.playlist.ArtistOrderStore
import com.yichao.evilgodxu.data.playlist.FavoriteOrderStore
import com.yichao.evilgodxu.data.playlist.PlaylistStore
import com.yichao.evilgodxu.data.repository.SettingsRepository
import com.yichao.evilgodxu.di.AppContainer
import com.yichao.evilgodxu.floatingwindow.LocalMiniPlayerController
import com.yichao.evilgodxu.ui.component.CoverVisuals
import com.yichao.evilgodxu.ui.component.LocalCoverVisuals
import com.yichao.evilgodxu.ui.component.LocalProxySources
import com.yichao.evilgodxu.update.LocalUpdateViewModel

// 依赖由 ProvideAppDependencies 提供
val LocalPlaybackState = staticCompositionLocalOf<MusicPlaybackState> {
    error("MusicPlaybackState is not provided")
}

val LocalPlaylistStore = staticCompositionLocalOf<PlaylistStore> {
    error("PlaylistStore is not provided")
}

val LocalArtistOrderStore = staticCompositionLocalOf<ArtistOrderStore> {
    error("ArtistOrderStore is not provided")
}

val LocalAlbumOrderStore = staticCompositionLocalOf<AlbumOrderStore> {
    error("AlbumOrderStore is not provided")
}

val LocalFavoriteOrderStore = staticCompositionLocalOf<FavoriteOrderStore> {
    error("FavoriteOrderStore is not provided")
}

val LocalProxySourceStore = staticCompositionLocalOf<ProxySourceStore> {
    error("ProxySourceStore is not provided")
}

val LocalMetadataEnricher = staticCompositionLocalOf<MetadataEnricher> {
    error("MetadataEnricher is not provided")
}

val LocalPlaylistRefresher = staticCompositionLocalOf<PlaylistRefresher> {
    error("PlaylistRefresher is not provided")
}

val LocalApplication = staticCompositionLocalOf<Application> {
    error("Application is not provided")
}

val LocalSettingsRepository = staticCompositionLocalOf<SettingsRepository> {
    error("SettingsRepository is not provided")
}

// 批量增益计算跨页共用，进度不随设置页销毁丢失
val LocalReplayGainBatch = staticCompositionLocalOf<ReplayGainBatchController> {
    error("ReplayGainBatchController is not provided")
}

// 混音画像批量预分析跨页共用，进度不随设置页销毁丢失
val LocalMixProfileBatch = staticCompositionLocalOf<MixProfileBatchController> {
    error("MixProfileBatchController is not provided")
}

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
