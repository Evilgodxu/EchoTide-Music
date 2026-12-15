package com.yichao.evilgodxu.data.music.metadata

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.log.CrashLogManager
import java.io.File

/**
 * 列表档缩略图落盘缓存，跨启动有效。
 *
 * 自解析 + 进程内解码省掉了系统缩略图的生成环节，但内存缓存重启即空；
 * 这份落盘让第二次冷启动不必再从原图解起（96px 一张约 10KB，整库 150 首约 1.5MB）。
 * 键里带文件修改时间：外部改写标签后自动失效，不需要额外的失效广播。
 */
internal object ThumbnailDiskCache {

    private const val DIR_NAME = "thumbnail"
    private const val TEMP_SUFFIX = ".tmp"
    // 缓存命名版本：键或档位策略变化时递增，旧文件在下次写入时清掉
    private const val FILE_PREFIX = "t2_"
    private const val JPEG_QUALITY = 85

    // 文件数与总字节双上限，按最近使用淘汰
    private const val MAX_FILES = 1200
    private const val MAX_BYTES = 24L * 1024 * 1024

    private const val TAG = "ThumbnailDiskCache"

    /** 缓存落点，供台账统计与回收 */
    fun location(context: Context): File = File(context.cacheDir, DIR_NAME)

    /** 读取缓存，未命中返回 null；命中顺带更新使用时间 */
    fun load(context: Context, track: MusicTrack, sizePx: Int): Bitmap? = runCatching {
        val file = fileFor(context, track, sizePx)
        if (!file.isFile) return null
        file.setLastModified(System.currentTimeMillis())
        BitmapFactory.decodeFile(file.absolutePath)
    }.getOrNull()

    /** 写入缓存，失败不影响调用方 */
    fun save(context: Context, track: MusicTrack, sizePx: Int, bitmap: Bitmap) {
        runCatching {
            val dir = location(context)
            if (!dir.isDirectory && !dir.mkdirs()) return
            val target = fileFor(context, track, sizePx)
            val temp = File(dir, target.name + TEMP_SUFFIX)
            // 硬件位图不可压缩，转软件位图
            val software = bitmap.takeIf { it.config != Bitmap.Config.HARDWARE }
                ?: bitmap.copy(Bitmap.Config.ARGB_8888, false)
                ?: return
            temp.outputStream().use { software.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
            if (software !== bitmap) software.recycle()
            if (!temp.renameTo(target)) {
                temp.delete()
                return
            }
            removeStale(dir, target, track, sizePx)
            prune(dir)
        }.onFailure {
            CrashLogManager.logException(TAG, "缩略图落盘失败: ${track.audioUri}", it)
        }
    }

    /** 作废全部落盘缩略图 */
    fun clear(context: Context) {
        val dir = location(context)
        if (!dir.exists()) return
        dir.deleteRecursively()
    }

    // 键含文件修改时间与尺寸，两者任一变化都落到新文件
    private fun fileFor(context: Context, track: MusicTrack, sizePx: Int): File {
        val key = "${uriKey(track)}-${track.fileModifiedMs}-$sizePx"
        return File(location(context), "$FILE_PREFIX$key.jpg")
    }

    private fun uriKey(track: MusicTrack): String =
        "${track.audioUri.hashCode()}-${track.audioUri.length}"

    // 同一曲目同一档位只留当前修改时间对应的文件，旧键随保存清掉
    private fun removeStale(dir: File, target: File, track: MusicTrack, sizePx: Int) {
        val prefix = "$FILE_PREFIX${uriKey(track)}-"
        val suffix = "-$sizePx.jpg"
        dir.listFiles()?.forEach { file ->
            if (file.name != target.name && file.name.startsWith(prefix) && file.name.endsWith(suffix)) {
                file.delete()
            }
        }
    }

    private fun prune(dir: File) {
        val files = dir.listFiles()?.filter { it.isFile && !it.name.endsWith(TEMP_SUFFIX) } ?: return
        // 旧版命名的缓存直接清掉，不参与配额
        val current = files.filter { file ->
            if (file.name.startsWith(FILE_PREFIX)) {
                true
            } else {
                file.delete()
                false
            }
        }
        var count = current.size
        var total = current.sumOf { it.length() }
        if (count <= MAX_FILES && total <= MAX_BYTES) return
        current.sortedBy { it.lastModified() }.forEach { file ->
            if (count <= MAX_FILES && total <= MAX_BYTES) return@forEach
            val length = file.length()
            if (runCatching { file.delete() }.getOrDefault(false)) {
                count--
                total -= length
            }
        }
    }
}
