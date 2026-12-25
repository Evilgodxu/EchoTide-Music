package com.yichao.evilgodxu.data.cache

import android.content.Context
import android.os.Environment
import android.provider.MediaStore
import com.yichao.evilgodxu.data.music.metadata.MusicMetadataCache
import com.yichao.evilgodxu.data.music.playback.search.clearSearchHistory
import com.yichao.evilgodxu.data.persistence.StoragePaths
import java.io.File

/** 缓存台账：统计各类产出占用与明细，并按分类回收 */
internal object CacheInventory {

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
        // 搜索历史在内存里有副本，走存储接口重置，由数据流同步内存
        if (category == StorageCategory.SEARCH_HISTORY) {
            val size = measureAll(filesOf(context, category)).second
            clearSearchHistory(context)
            return size
        }
        // 先经 MediaStore 删条目，避免留下无文件的幽灵行
        when (category) {
            StorageCategory.AUDIO -> deleteDownloadsUnder(context, downloadsSubDir(StoragePaths.AUDIO_DIR_NAME))
            StorageCategory.LYRIC -> deleteDownloadsUnder(
                context,
                downloadsSubDir(MusicMetadataCache.LYRIC_DIR),
            )
            StorageCategory.RESIDUE_MEDIA -> deleteResidueDownloads(context)
            else -> Unit
        }
        return filesOf(context, category).sumOf { deleteRecursively(it) }
    }

    /** 一键清理：清日志、更新包、搜索记录与未登记文件；阻塞 IO，须在 IO 线程调用 */
    suspend fun clearQuick(context: Context): Long =
        QUICK_CLEAR_CATEGORIES.sumOf { clear(context, it) }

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

    // 按相对路径前缀删 Downloads 条目；无权限或无条目按 0 计
    private fun deleteDownloadsUnder(context: Context, relativePath: String): Int = runCatching {
        context.contentResolver.delete(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI,
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
            arrayOf("$relativePath%"),
        )
    }.getOrDefault(0)

    // 删公共缓存根下除音频与歌词目录外的未登记条目
    private fun deleteResidueDownloads(context: Context): Int = runCatching {
        val root = "${Environment.DIRECTORY_DOWNLOADS}/${MusicMetadataCache.CACHE_DIR_NAME}/"
        val excluded = listOf(StoragePaths.AUDIO_DIR_NAME, MusicMetadataCache.LYRIC_DIR)
        val selection = buildString {
            append("${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?")
            excluded.forEach { append(" AND ${MediaStore.MediaColumns.RELATIVE_PATH} NOT LIKE ?") }
        }
        val args = Array(excluded.size + 1) { index ->
            if (index == 0) "$root%" else "$root${excluded[index - 1]}/%"
        }
        context.contentResolver.delete(MediaStore.Downloads.EXTERNAL_CONTENT_URI, selection, args)
    }.getOrDefault(0)

    // Download/<缓存根>/<子目录>/
    private fun downloadsSubDir(dirName: String): String =
        "${Environment.DIRECTORY_DOWNLOADS}/${MusicMetadataCache.CACHE_DIR_NAME}/$dirName/"
}
