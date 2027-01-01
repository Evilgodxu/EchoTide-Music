package com.yichao.evilgodxu

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yichao.evilgodxu.core.data.metadata.CoverColorCache
import com.yichao.evilgodxu.core.data.metadata.CurrentCoverCache
import com.yichao.evilgodxu.core.data.metadata.LargeCoverStore
import com.yichao.evilgodxu.core.data.metadata.MusicCoverLoader
import com.yichao.evilgodxu.core.data.metadata.extractCoverBackgroundColors
import com.yichao.evilgodxu.core.data.remote.RemoteCoverLoader
import com.yichao.evilgodxu.core.ui.CoverVisuals
import com.yichao.evilgodxu.core.ui.LocalCoverVisuals
import com.yichao.evilgodxu.di.AppContainer
import com.yichao.evilgodxu.floatingwindow.LocalMiniPlayerController
import com.yichao.evilgodxu.update.LocalUpdateViewModel

// 应用壳自身的全局组合本地：只含主题封面、悬浮窗与更新入口；feature 业务依赖由各 Screen 显式入参传递

@Composable
internal fun ProvideAppDependencies(container: AppContainer, content: @Composable () -> Unit) {
    val playbackState = container.playbackState
    val coverRevision by playbackState.coverRevisionFlow.collectAsStateWithLifecycle()
    val savedBackgroundColor by playbackState.backgroundColors.state.collectAsStateWithLifecycle()
    val appContext = container.application.applicationContext
    val coverVisuals = remember(playbackState, coverRevision, savedBackgroundColor) {
        CoverVisuals(
            revisionProvider = { coverRevision },
            restoredColorProvider = { savedBackgroundColor.colorsFor(it)?.representative },
            metadataRequester = { playbackState.requestMetadata(it) },
            cachedThumbnailProvider = { track, sizePx -> MusicCoverLoader.cachedThumbnail(track, sizePx) },
            currentCoverPeeker = { audioUri -> CurrentCoverCache.peek(audioUri) },
            currentCoverLoader = { audioUri -> CurrentCoverCache.load(appContext, audioUri) },
            thumbnailLoader = { track, sizePx -> MusicCoverLoader.load(appContext, track, sizePx) },
            largeCoverPeeker = { audioUri -> LargeCoverStore.peek(audioUri) },
            largeCoverLoader = { track -> LargeCoverStore.get(appContext, track) },
            sharedColorProvider = { track -> CoverColorCache.get(track.audioUri)?.representative },
            coverColorDeriver = { bitmap -> extractCoverBackgroundColors(bitmap)?.representative },
            remoteCoverPeeker = { url, sizePx -> RemoteCoverLoader.peek(url, sizePx) },
            remoteCoverLoader = { url, sizePx -> RemoteCoverLoader.load(appContext, url, sizePx) },
        )
    }
    CompositionLocalProvider(
        LocalCoverVisuals provides coverVisuals,
        LocalMiniPlayerController provides container.miniPlayerController,
        LocalUpdateViewModel provides container.updateViewModel,
        content = content,
    )
}
