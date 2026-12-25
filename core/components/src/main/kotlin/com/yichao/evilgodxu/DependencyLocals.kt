package com.yichao.evilgodxu

import android.app.Application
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

// 应用级依赖的 CompositionLocal 定义：由 :app 的 ProvideAppDependencies 提供。
// 放在共享界面模块里，功能模块的 Host 才能只认依赖入口而不反向依赖应用壳。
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