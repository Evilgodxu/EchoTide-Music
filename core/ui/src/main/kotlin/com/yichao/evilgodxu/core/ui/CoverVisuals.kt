package com.yichao.evilgodxu.core.ui

import android.graphics.Bitmap
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.yichao.evilgodxu.core.model.ArgbColor
import com.yichao.evilgodxu.core.model.MusicTrack

/**
 * 封面视觉与取图的界面层窄接口：共享封面组件只依赖这份接口，不直接触碰数据层缓存或网络加载器。
 * 生产实现由应用组合根装配，预览与测试可注入内存假实现。
 */
@Stable
public class CoverVisuals(
    private val revisionProvider: () -> Int,
    private val restoredColorProvider: (MusicTrack?) -> ArgbColor?,
    private val metadataRequester: (MusicTrack?) -> Unit,
    private val cachedThumbnailProvider: (MusicTrack, Int) -> Bitmap?,
    private val currentCoverPeeker: (String) -> Bitmap?,
    private val currentCoverLoader: suspend (String) -> Bitmap?,
    private val thumbnailLoader: suspend (MusicTrack, Int) -> Bitmap?,
    private val largeCoverPeeker: (String) -> Bitmap?,
    private val largeCoverLoader: suspend (MusicTrack) -> Bitmap?,
    private val sharedColorProvider: (MusicTrack) -> ArgbColor?,
    private val coverColorDeriver: suspend (Bitmap) -> ArgbColor?,
    private val remoteCoverPeeker: (String, Int) -> Bitmap?,
    private val remoteCoverLoader: suspend (String, Int) -> Bitmap?,
) {
    // 封面写盘后自增，取图与取色据此重算
    val revision: Int
        get() = revisionProvider()

    // 该曲上次落盘的背景代表色，取不到色时兜底
    fun restoredColor(track: MusicTrack?): Color? = restoredColorProvider(track)?.let { Color(it.argb) }

    // 封面上屏时按需补全元数据
    fun requestMetadata(track: MusicTrack?) {
        metadataRequester(track)
    }

    fun cachedThumbnail(track: MusicTrack, sizePx: Int): Bitmap? = cachedThumbnailProvider(track, sizePx)

    fun peekCurrentCover(audioUri: String): Bitmap? = currentCoverPeeker(audioUri)

    suspend fun loadCurrentCover(audioUri: String): Bitmap? = currentCoverLoader(audioUri)

    suspend fun loadMusicThumbnail(track: MusicTrack, sizePx: Int): Bitmap? = thumbnailLoader(track, sizePx)

    fun peekLargeCover(audioUri: String): Bitmap? = largeCoverPeeker(audioUri)

    suspend fun loadLargeCover(track: MusicTrack): Bitmap? = largeCoverLoader(track)

    fun sharedColor(track: MusicTrack): Color? = sharedColorProvider(track)?.let { Color(it.argb) }

    suspend fun deriveColor(bitmap: Bitmap): Color? = coverColorDeriver(bitmap)?.let { Color(it.argb) }

    fun peekRemote(url: String, sizePx: Int): Bitmap? = remoteCoverPeeker(url, sizePx)

    suspend fun loadRemote(url: String, sizePx: Int): Bitmap? = remoteCoverLoader(url, sizePx)
}

public val LocalCoverVisuals = staticCompositionLocalOf<CoverVisuals> {
    error("CoverVisuals is not provided")
}
