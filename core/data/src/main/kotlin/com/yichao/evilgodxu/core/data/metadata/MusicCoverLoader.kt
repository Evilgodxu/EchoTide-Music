package com.yichao.evilgodxu.core.data.metadata

import android.content.Context
import android.graphics.Bitmap
import android.util.Size
import androidx.core.graphics.scale
import androidx.core.net.toUri
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.model.SYSTEM_THUMBNAIL_MAX_SIZE_PX
import com.yichao.evilgodxu.core.model.listCoverThumbnailSizePx
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** 封面取图入口：内存命中复用，否则查系统缩略图或内嵌。
 *  缩略走 load，大图走 loadLarge。 */
object MusicCoverLoader {

    /** 系统媒体略缩图自身的尺寸上限：请求更大档位只是插值放大 */
    
    private data class Key(val audioUri: String, val sizePx: Int)

    // 同键并发只取一次图
    private val lock = Mutex()
    private val inflight = mutableMapOf<Key, Deferred<Bitmap?>>()
    // 在飞取图不随调用方取消
    private val scope = CoroutineScope(SupervisorJob() + THUMBNAIL_DECODE_DISPATCHER)

    /** 取曲目缩略图；无封面或失败返回 null */
    suspend fun load(context: Context, track: MusicTrack, sizePx: Int): Bitmap? {
        // 已判定无封面，不再重复查询
        if (CoverSkipRegistry.isSkipped(track)) return null
        // 内存命中直接返回，避免每次直连 load 都重新走解码
        cachedThumbnail(track, sizePx)?.let { return it }
        val key = Key(track.audioUri, sizePx)
        val pending = lock.withLock {
            inflight[key]?.let { return@withLock it }
            scope.async { decode(context, track, sizePx) }
                .also { job ->
                    inflight[key] = job
                    // 取图作业独立于调用方生命周期：任一等待方取消都不能取消共享中的解码，
                    // 作业结束后再由自己的作用域移除，避免其余等待方拿到取消异常当成无封面
                    job.invokeOnCompletion {
                        scope.launch { lock.withLock { if (inflight[key] === job) inflight.remove(key) } }
                    }
                }
        }
        val loaded = pending.await()
        // 在线曲封面可能稍后才落盘内嵌，不能因本次取不到就记成永久无封面
        if (loaded == null && track.isLocalAudioSource) {
            CoverSkipRegistry.markSkipped(track)
        }
        return loaded
    }

    /**
     * 发布已取到的封面位图（如在线曲刚落盘的封面字节）：按常用档位回填内存与落盘缓存，
     * 并落一份当前曲目封面，随后由调用方推进封面版本触发界面重取。
     */
    suspend fun publish(context: Context, track: MusicTrack, bitmap: Bitmap): Bitmap {
        val source = toSoftware(bitmap)
        val sizes = listOf(
            listCoverThumbnailSizePx(context.resources.displayMetrics.density),
            SYSTEM_THUMBNAIL_MAX_SIZE_PX,
        ).distinct()
        for (size in sizes) {
            val fitted = fitToSize(source.copy(Bitmap.Config.ARGB_8888, false) ?: source, size)
            SystemThumbnailCache.put(track.audioUri, size, fitted)
            ThumbnailDiskCache.save(context, track, size, fitted)
        }
        // 取色只算一次：背景端与切歌落盘都直接命中这份结果，不再各自重算
        extractCoverBackgroundColors(source)?.let { CoverColorCache.put(track.audioUri, it) }
        return CurrentCoverCache.ensure(context, track.audioUri) { source } ?: source
    }

    /** 内存命中查询；不上锁不触发取图，可同步调用 */
    fun cachedThumbnail(track: MusicTrack, sizePx: Int): Bitmap? =
        SystemThumbnailCache.get(track.audioUri, sizePx)

    /** 预取单曲封面，失败不打断调用方 */
    suspend fun prefetch(context: Context, track: MusicTrack, sizePx: Int) {
        try {
            load(context, track, sizePx)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 单首失败不影响后续预取，滚入时仍会重试
        }
    }

    /** 大封面：优先内嵌原图并按长边收口，回退系统略缩图 */
    suspend fun loadLarge(context: Context, track: MusicTrack, maxEdgePx: Int): Bitmap? {
        if (CoverSkipRegistry.isSkipped(track)) return null
        EmbeddedCoverReader.readFitted(context, track.audioUri, track.path, maxEdgePx)?.let { return it }
        return load(context, track, SYSTEM_THUMBNAIL_MAX_SIZE_PX)
    }

    // 阻塞取图直接跑在解码闸门线程上；再套一层 withContext 会跳出限流回到无界线程池
    private suspend fun decode(context: Context, track: MusicTrack, sizePx: Int): Bitmap? {
        // 排队期间可能已被其他路径回填
        SystemThumbnailCache.get(track.audioUri, sizePx)?.let { return it }
        // 所有档位共用落盘缓存：列表档、背景取样与 512 档都从这里命中
        ThumbnailDiskCache.load(context, track, sizePx)?.let {
            SystemThumbnailCache.put(track.audioUri, sizePx, it)
            return it
        }
        // 自解析容器取图：所有档位优先走，命中即省掉 provider/MMR 往返并落盘
        ContainerCoverReader.read(context, track.path, track.audioUri)
            ?.let { bytes -> EmbeddedCoverReader.decodeBytes(bytes, sizePx) }
            ?.let { decoded ->
                SystemThumbnailCache.put(track.audioUri, sizePx, decoded)
                ThumbnailDiskCache.save(context, track, sizePx, decoded)
                return decoded
            }
        // 系统略缩图兜底：仅 MediaStore 索引曲目可用
        if (track.isMediaStoreIndexed) {
            providerThumbnail(context, track, sizePx)?.let { thumbnail ->
                ThumbnailDiskCache.save(context, track, sizePx, thumbnail)
                return thumbnail
            }
        }
        // 最后兜底：内嵌封面原图按请求尺寸解码（WAV 等自解析未覆盖的容器）
        val result = EmbeddedCoverReader.readOnCaller(context, track.audioUri, track.path, sizePx)
        if (result is EmbeddedCoverReader.Result.Found) {
            SystemThumbnailCache.put(track.audioUri, sizePx, result.bitmap)
            ThumbnailDiskCache.save(context, track, sizePx, result.bitmap)
            return result.bitmap
        }
        return null
    }

    private fun providerThumbnail(context: Context, track: MusicTrack, sizePx: Int): Bitmap? =
        SystemThumbnailCache.get(track.audioUri, sizePx) ?: runCatching {
            val loaded = context.contentResolver.loadThumbnail(
                track.audioUri.toUri(),
                Size(sizePx, sizePx),
                null,
            )
            fitToSize(loaded, sizePx)
        }.getOrNull()?.also { SystemThumbnailCache.put(track.audioUri, sizePx, it) }

    // 系统可能返回大于请求的图，统一收口到请求尺寸
    private fun fitToSize(bitmap: Bitmap, sizePx: Int): Bitmap {
        val software = toSoftware(bitmap)
        // 转换出副本后释放硬件位图，避免显存滞留
        if (software !== bitmap) bitmap.recycle()
        return if (max(software.width, software.height) <= sizePx) software
        else runCatching { scaleDown(software, sizePx) }.getOrDefault(software)
    }

    // 硬件位图会让主题快照绘制失败，统一转软件位图
    private fun toSoftware(bitmap: Bitmap): Bitmap =
        if (bitmap.config != Bitmap.Config.HARDWARE) bitmap
        else bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: bitmap

    private fun scaleDown(bitmap: Bitmap, sizePx: Int): Bitmap {
        val longest = max(bitmap.width, bitmap.height)
        val scale = sizePx.toFloat() / longest
        val scaled = bitmap.scale(
            (bitmap.width * scale).roundToInt().coerceAtLeast(1),
            (bitmap.height * scale).roundToInt().coerceAtLeast(1),
            filter = true,
        )
        // 缩放产出新位图，立即释放原图
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }
}
