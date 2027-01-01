package com.yichao.evilgodxu.feature.home

import android.content.Context
import com.yichao.evilgodxu.core.data.library.MusicScanner
import com.yichao.evilgodxu.core.data.library.PlaylistRefresher
import com.yichao.evilgodxu.core.data.metadata.MetadataEnricher
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.permission.PermissionMonitor

/** 首页平台能力出口：权限查询与曲库扫描恢复都经环境执行，ViewModel 不持 Context */
internal interface HomeEnvironment {
    fun isMediaAudioGranted(): Boolean

    suspend fun restoreSavedState(state: MusicPlaybackState)

    suspend fun librarySignature(): String?

    suspend fun refreshPlaylist(state: MusicPlaybackState, playlistRefresher: PlaylistRefresher, scannedSignature: String?)

    suspend fun warmUpArtwork(state: MusicPlaybackState)

    suspend fun enrichMetadata(state: MusicPlaybackState, metadataEnricher: MetadataEnricher)
}

internal class AndroidHomeEnvironment(private val context: Context) : HomeEnvironment {
    private val permissionMonitor = PermissionMonitor(context)

    override fun isMediaAudioGranted(): Boolean = permissionMonitor.isMediaAudioGranted()

    override suspend fun restoreSavedState(state: MusicPlaybackState) {
        state.restoreSavedState(context)
    }

    override suspend fun librarySignature(): String? = MusicScanner.signature(context)

    override suspend fun refreshPlaylist(state: MusicPlaybackState, playlistRefresher: PlaylistRefresher, scannedSignature: String?) {
        playlistRefresher.refresh(
            context = context,
            state = state,
            restoreCurrent = true,
            scannedSignature = scannedSignature,
        )
    }

    override suspend fun warmUpArtwork(state: MusicPlaybackState) {
        state.artworkCache.warmUpArtwork(context)
    }

    override suspend fun enrichMetadata(state: MusicPlaybackState, metadataEnricher: MetadataEnricher) {
        metadataEnricher.enrichAndCleanup(context, state)
    }
}
