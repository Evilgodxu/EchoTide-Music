package com.yichao.evilgodxu.feature.home.component

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import com.yichao.evilgodxu.core.data.metadata.CoverColorCache
import com.yichao.evilgodxu.core.data.metadata.CurrentCoverCache
import com.yichao.evilgodxu.core.data.metadata.MusicCoverLoader
import com.yichao.evilgodxu.core.data.metadata.extractCoverBackgroundColors
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.ui.listCoverThumbnailSize
import com.yichao.evilgodxu.core.ui.toColor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 代现算的一次更新：展示曲目与封面版本号 */
internal data class CoverFlowFrameRequest(val track: MusicTrack?, val coverRevision: Int)

/**
 * 代现算缓存：切歌起播即算好帧，显示端直接命中。
 * 只消费内存中的封面与取色，不触发取图，取不到则作罢。
 * 按曲目驻留最近 3 首，封面版本号进键。
 */
internal object CoverFlowFrameStore {

    // 驻留 3 首，帧约占视口 1/256，占用可忽略
    private const val RESIDENT_CAPACITY = 3

    /**
     * 起算延迟 500ms，压掉连点切歌并等封面准备落定
     */
    private const val PREPARE_DELAY_MS = 500L

    // 封面未就绪（在线曲封面晚于切歌落盘）时的重试间隔与次数上限，覆盖缓存内嵌封面的耗时
    private const val COVER_WAIT_POLL_MS = 250L
    private const val COVER_WAIT_ATTEMPTS = 24

    private data class Key(val audioUri: String, val coverRevision: Int)

    private val resident = object : LruCache<Key, ImageBitmap>(RESIDENT_CAPACITY) {}

    // 帧就绪计数：显示端在组合期读它，晚于组合备好的帧也能被取到
    var version by mutableIntStateOf(0)
        private set

    // 代现算专用缓冲，collectLatest 逐一收尾，不与显示端共用
    private val renderer = CoverFlowFrameRenderer()

    // 显示尺寸由显示端上报，两处按同尺寸渲染
    @Volatile
    private var viewport = IntSize.Zero

    // 观察与现算在独立作用域，后台照常运行
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var started = false

    /** 取已备好的帧，未命中返回 null */
    fun peek(audioUri: String?, coverRevision: Int): ImageBitmap? =
        audioUri?.let { resident.get(Key(it, coverRevision)) }

    /** 更新显示尺寸 */
    fun setViewport(size: IntSize) {
        viewport = size
    }

    /**
     * 观察切歌并代为现算，首页首次组合调用一次。
     * 只收已拼好的更新流，不关心更新来自哪种播放态
     */
    fun start(density: Float, updates: Flow<CoverFlowFrameRequest>) {
        if (started) return
        started = true
        // 与显示端同一小图档，避免多解一份不同尺寸
        val thumbnailSizePx = listCoverThumbnailSize(Density(density))
        scope.launch {
            // 换曲即弃掉上一轮等待与现算
            updates.collectLatest { request ->
                request.track?.let { prepare(it, request.coverRevision, thumbnailSizePx) }
            }
        }
    }

    // 尺寸、取图与取色口径与显示端一致
    private suspend fun prepare(track: MusicTrack, coverRevision: Int, thumbnailSizePx: Int) {
        delay(PREPARE_DELAY_MS)
        // 封面可能晚于切歌就绪（在线曲要等缓存落盘内嵌），在有限窗口内等它出现，超窗再作罢
        val cover = awaitCover(track, thumbnailSizePx) ?: return
        val size = viewport
        if (size.width <= 0 || size.height <= 0) return
        // 优先命中预取取色，未命中现算并回填
        val colors = CoverColorCache.get(track.audioUri)
            ?: extractCoverBackgroundColors(cover)?.also { CoverColorCache.put(track.audioUri, it) }
            ?: return
        // 相位取零点，与显示端接管后同相位
        val frame = withContext(Dispatchers.Default) {
            renderer.render(cover, size, colors.representative.toColor(), timeMs = 0L)
        }
        resident.put(Key(track.audioUri, coverRevision), frame)
        version++
    }

    // 按显示端同一顺序取内存封面，取不到在窗口期内轮询等待
    private suspend fun awaitCover(track: MusicTrack, thumbnailSizePx: Int): Bitmap? {
        repeat(COVER_WAIT_ATTEMPTS) { attempt ->
            val cover = MusicCoverLoader.cachedThumbnail(track, thumbnailSizePx)
                ?: CurrentCoverCache.peek(track.audioUri)
            if (cover != null) return cover
            if (attempt < COVER_WAIT_ATTEMPTS - 1) delay(COVER_WAIT_POLL_MS)
        }
        return null
    }
}
