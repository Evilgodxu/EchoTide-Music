package com.yichao.evilgodxu.data.cache

import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import com.yichao.evilgodxu.data.music.metadata.CurrentCoverCache
import com.yichao.evilgodxu.data.music.metadata.LargeCoverStore
import com.yichao.evilgodxu.data.music.metadata.MusicMetadataCache
import com.yichao.evilgodxu.data.music.metadata.ThumbnailDiskCache
import com.yichao.evilgodxu.data.music.playback.clearSearchHistory
import com.yichao.evilgodxu.data.persistence.StoragePaths
import java.io.File

/** 缓存台账：统计各类产出占用与明细，并按分类回收 */
internal object CacheInventory {

    // 安装包只回收隔日残留，避免删掉下载中
    private const val STALE_UPDATE_PACKAGE_MS = 24 * 60 * 60 * 1000L

    // 只回收静置 60s 外的 .tmp，避开写入
    private const val TEMP_RESIDUE_GRACE_MS = 60_000L

    // 明细只列最大的这些项，其余只计数
    private const val DETAIL_LIMIT = 30

    /** 统计全部分类占用；遍历为阻塞 IO，须在 IO 线程调用 */
    fun sample(context: Context): List<CacheUsage> = StorageCategory.entries.map { category ->
        val (fileCount, sizeBytes) = measureAll(filesOf(context, category))
        CacheUsage(category, fileCount, sizeBytes)
    }

    /** 单类明细：按体积倒序，超出上限只留最大的；阻塞 IO，须在 IO 线程调用 */
    fun detail(context: Context, category: StorageCategory): CacheDetail {
        val files = filesOf(context, category)
            .flatMap { flatten(it) }
            .sortedByDescending { it.length() }
        return CacheDetail(
            category = category,
            files = files.take(DETAIL_LIMIT).map { CacheFile(it.name, it.length()) },
            totalCount = files.size,
        )
    }

    /** 清理单个可清理分类，返回释放字节数；阻塞 IO，须在 IO 线程调用 */
    suspend fun clear(context: Context, category: StorageCategory): Long {
        if (!category.clearable) return 0L
        // 搜索历史在内存里有副本，只走存储接口重置，不直接删文件
        if (category == StorageCategory.SEARCH_HISTORY) {
            clearSearchHistory(context)
            return 0L
        }
        // 先经 MediaStore 删条目，避免留下无文件的幽灵行
        when (category) {
            StorageCategory.AUDIO -> deleteDownloadsUnder(context, downloadsSubDir(StoragePaths.AUDIO_DIR_NAME))
            StorageCategory.LYRIC -> deleteDownloadsUnder(
                context,
                downloadsSubDir(MusicMetadataCache.LYRIC_DIR),
            )
            else -> Unit
        }
        return filesOf(context, category).sumOf { deleteRecursively(it) }
    }

    /** 一键清理：只清日志、更新包与搜索记录；阻塞 IO，须在 IO 线程调用 */
    suspend fun clearQuick(context: Context): Long =
        QUICK_CLEAR_CATEGORIES.sumOf { clear(context, it) }

    /** 冷启动回收残留，返回释放字节数 */
    fun reclaimOnColdStart(context: Context): Long {
        var freedBytes = 0L
        StorageRegistry.tempFiles(context).forEach { file -> freedBytes += deleteFileQuietly(file) }
        val now = System.currentTimeMillis()
        StorageRegistry.updatePackages(context)
            .filter { now - it.lastModified() > STALE_UPDATE_PACKAGE_MS }
            .forEach { file -> freedBytes += deleteFileQuietly(file) }
        return freedBytes
    }

    /**
     * 退出前回收封面中转；不动歌词目录
     * 删除为阻塞 IO，须在 IO 线程调用
     */
    fun reclaimOnExit(context: Context) {
        CurrentCoverCache.reclaimTempResidue(context, TEMP_RESIDUE_GRACE_MS)
        LargeCoverStore.reclaimTempResidue(context, TEMP_RESIDUE_GRACE_MS)
        ThumbnailDiskCache.reclaimTempResidue(context, TEMP_RESIDUE_GRACE_MS)
    }

    // 残留分类按落点根动态解析，其余按登记落点
    private fun filesOf(context: Context, category: StorageCategory): List<File> =
        if (category.group == StorageGroup.UNCLAIMED) {
            StorageRegistry.residueFiles(context, category)
        } else {
            StorageRegistry.locations(context, category)
        }

    // 明细按文件铺平，目录本身不计
    private fun flatten(location: File): List<File> {
        if (location.isFile) return listOf(location)
        val children = runCatching { location.listFiles() }.getOrNull() ?: return emptyList()
        return children.flatMap { flatten(it) }
    }

    private fun measureAll(locations: List<File>): Pair<Int, Long> {
        var fileCount = 0
        var sizeBytes = 0L
        locations.forEach { location ->
            val (count, size) = measure(location)
            fileCount += count
            sizeBytes += size
        }
        return fileCount to sizeBytes
    }

    // 不可读按 0 计，不中断调用方
    private fun measure(location: File): Pair<Int, Long> {
        if (location.isFile) return 1 to location.length()
        val children = runCatching { location.listFiles() }.getOrNull() ?: return 0 to 0L
        var fileCount = 0
        var sizeBytes = 0L
        children.forEach { child ->
            val (count, size) = measure(child)
            fileCount += count
            sizeBytes += size
        }
        return fileCount to sizeBytes
    }

    // 目录先累计再整棵删除；失败不抛异常，按 0 计
    private fun deleteRecursively(location: File): Long {
        val size = measure(location).second
        val deleted = runCatching {
            if (location.isDirectory) location.deleteRecursively() else location.delete()
        }.getOrDefault(false)
        return if (deleted) size else 0L
    }

    // 回收失败不抛异常，按 0 计
    private fun deleteFileQuietly(file: File): Long {
        val size = file.length()
        return if (runCatching { file.delete() }.getOrDefault(false)) size else 0L
    }

    // 按相对路径前缀删 Downloads 条目；无权限或无条目按 0 计
    private fun deleteDownloadsUnder(context: Context, relativePath: String): Int = runCatching {
        context.contentResolver.delete(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
            arrayOf("$relativePath%"),
        )
    }.getOrDefault(0)

    // Download/<缓存根>/<子目录>/
    private fun downloadsSubDir(dirName: String): String =
        "${Environment.DIRECTORY_DOWNLOADS}/${MusicMetadataCache.CACHE_DIR_NAME}/$dirName/"
}
