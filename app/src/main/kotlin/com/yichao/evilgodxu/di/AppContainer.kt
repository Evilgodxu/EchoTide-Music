package com.yichao.evilgodxu.di

import android.app.Application
import com.yichao.evilgodxu.core.audio.analysis.MixProfileBatchController
import com.yichao.evilgodxu.core.audio.automix.MixProfileStore
import com.yichao.evilgodxu.core.audio.pipeline.ContainerTrackOpener
import com.yichao.evilgodxu.core.audio.pipeline.InProcessDecoderFactory
import com.yichao.evilgodxu.core.audio.pipeline.androidTrackSourceOpener
import com.yichao.evilgodxu.core.data.analysis.ReplayGainBatchController
import com.yichao.evilgodxu.core.data.library.PlaylistRefresher
import com.yichao.evilgodxu.core.data.metadata.MetadataEnricher
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.playlist.AlbumOrderStore
import com.yichao.evilgodxu.core.data.playlist.ArtistOrderStore
import com.yichao.evilgodxu.core.data.playlist.FavoriteOrderStore
import com.yichao.evilgodxu.core.data.playlist.PlaylistStore
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore
import com.yichao.evilgodxu.core.data.repository.DataStoreSettingsRepository
import com.yichao.evilgodxu.core.data.repository.SettingsRepository
import com.yichao.evilgodxu.floatingwindow.MiniPlayerController
import com.yichao.evilgodxu.service.AndroidPlaybackServiceLauncher
import com.yichao.evilgodxu.update.UpdateStore
import com.yichao.evilgodxu.update.UpdateViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** 应用级依赖容器：只构造持有单例 */
class AppContainer(val application: Application) {

    /** 进程级作用域：随进程存活，不随 Activity 取消 */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val settingsRepository: SettingsRepository by lazy { DataStoreSettingsRepository(application) }

    val playlistStore: PlaylistStore by lazy { PlaylistStore(application, appScope) }

    val artistOrderStore: ArtistOrderStore by lazy { ArtistOrderStore(application, appScope) }

    val albumOrderStore: AlbumOrderStore by lazy { AlbumOrderStore(application, appScope) }

    val favoriteOrderStore: FavoriteOrderStore by lazy { FavoriteOrderStore(application, appScope) }

    val proxySourceStore: ProxySourceStore by lazy { ProxySourceStore(application, appScope) }

    val metadataEnricher: MetadataEnricher by lazy { MetadataEnricher() }

    val playlistRefresher: PlaylistRefresher by lazy {
        PlaylistRefresher(playlistStore, albumOrderStore, artistOrderStore, favoriteOrderStore)
    }

    val playbackState: MusicPlaybackState by lazy {
        MusicPlaybackState(
            appContext = application,
            persistenceScope = appScope,
            metadataEnricher = metadataEnricher,
            playlistStore = playlistStore,
            proxySourceStore = proxySourceStore,
            playlistRefresher = playlistRefresher,
            serviceLauncher = AndroidPlaybackServiceLauncher,
        )
    }

    // 迷你播放器单例：应用级悬浮窗生命周期
    val miniPlayerController: MiniPlayerController by lazy {
        MiniPlayerController(
            context = application,
            playbackState = playbackState,
            playlistRefresher = playlistRefresher,
            metadataEnricher = metadataEnricher,
            settingsRepository = settingsRepository,
        )
    }

    // 更新检查单例：主页与设置页共享状态
    val updateStore: UpdateStore by lazy { UpdateStore(application, appScope) }

    // 批量增益计算：跑在应用作用域，离开设置页不中断
    val replayGainBatch: ReplayGainBatchController by lazy {
        ReplayGainBatchController(
            context = application,
            scope = appScope,
            libraryTracks = { playbackState.libraryTracks },
            onApplied = { playbackState.invalidateReplayGainTags() },
        )
    }

    // 曲目混音画像缓存：播放侧与批量预分析共用同一目录
    internal val mixProfileStore: MixProfileStore by lazy { MixProfileStore(application) }

    // 混音画像批量预分析：跑在应用作用域，离开设置页不中断
    val mixProfileBatch: MixProfileBatchController by lazy {
        MixProfileBatchController(
            scope = appScope,
            opener = ContainerTrackOpener(androidTrackSourceOpener(application), InProcessDecoderFactory),
            store = mixProfileStore,
            libraryTracks = { playbackState.libraryTracks },
        )
    }

    val updateViewModel: UpdateViewModel by lazy {
        UpdateViewModel(application.applicationContext, updateStore)
    }

    // 扫描范围变化后重建曲库；任务放应用作用域，不随发起页面销毁取消
    fun refreshLibrary() {
        appScope.launch {
            playlistRefresher.refresh(application, playbackState, restoreCurrent = true) {
                metadataEnricher.enrichAndCleanup(application, playbackState)
            }
        }
    }
}
