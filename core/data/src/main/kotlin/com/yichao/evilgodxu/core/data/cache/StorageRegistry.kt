package com.yichao.evilgodxu.core.data.cache

import android.content.Context
import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.data.metadata.CurrentCoverCache
import com.yichao.evilgodxu.core.data.metadata.LargeCoverStore
import com.yichao.evilgodxu.core.data.metadata.MusicMetadataCache
import com.yichao.evilgodxu.core.data.metadata.ThumbnailDiskCache
import com.yichao.evilgodxu.core.data.persistence.PersistedData
import com.yichao.evilgodxu.core.data.persistence.StoragePaths
import com.yichao.evilgodxu.core.data.persistence.UPDATE_STORE
import com.yichao.evilgodxu.core.data.playback.search.SEARCH_HISTORY_STORE
import com.yichao.evilgodxu.core.data.playback.store.BOOT_MIRROR_STORE
import com.yichao.evilgodxu.core.data.playback.store.PLAYBACK_QUEUE_STORE
import com.yichao.evilgodxu.core.data.playback.store.RECENT_PLAYED_STORE
import com.yichao.evilgodxu.core.data.playlist.ALBUM_ORDER_STORE
import com.yichao.evilgodxu.core.data.playlist.ARTIST_ORDER_STORE
import com.yichao.evilgodxu.core.data.playlist.FAVORITE_ORDER_STORE
import com.yichao.evilgodxu.core.data.playlist.PLAYLISTS_STORE
import com.yichao.evilgodxu.core.data.proxy.PROXY_SOURCE_STORE
import com.yichao.evilgodxu.core.data.settings.MINI_PLAYER_LAYOUT_STORE
import com.yichao.evilgodxu.core.data.settings.SETTINGS_STORE
import com.yichao.evilgodxu.core.data.uiplugin.UI_PLUGIN_STORE
import com.yichao.evilgodxu.core.data.uiplugin.uiPluginPackagesRoot
import java.io.File

/** 存储页分组：按用途划分，界面按此顺序成卡 */
enum class StorageGroup {
    /** 封面图：可重建 */
    IMAGE,

    /** 歌词与在线音频：可重建、可重下 */
    MEDIA,

    /** 运行期文件：日志、中转、安装包、性能配置 */
    RUNTIME,

    /** 播放现场与浏览痕迹 */
    PLAYBACK,

    /** 音乐库：歌单与各类曲序 */
    LIBRARY,

    /** 设置与更新信息 */
    SETTINGS,

    /** 未登记的产出：按目录列明，不并入其它分类 */
    UNCLAIMED,
}

/**
 * 存储分类：一行明细
 * [clearable] 为真表示删除后可由使用过程重建，纳入清理范围
 */
enum class StorageCategory(val group: StorageGroup, val clearable: Boolean) {
    /** 当前曲目封面 */
    COVER_CURRENT(StorageGroup.IMAGE, true),

    /** 首页与详情大图封面 */
    COVER_LARGE(StorageGroup.IMAGE, true),

    /** 列表与歌单缩略图 */
    COVER_THUMBNAIL(StorageGroup.IMAGE, true),

    /** 在线曲目落盘音频 */
    AUDIO(StorageGroup.MEDIA, true),

    /** 歌词缓存 */
    LYRIC(StorageGroup.MEDIA, true),

    /** 中转文件，流程结束即删 */
    TEMP_FILE(StorageGroup.RUNTIME, true),

    /** 运行日志：崩溃、异常与诊断信息 */
    LOG(StorageGroup.RUNTIME, true),

    /** 更新安装包 */
    UPDATE_PACKAGE(StorageGroup.RUNTIME, true),

    /** 系统写入的基线配置标记，删后由系统重建 */
    PROFILE_INSTALL(StorageGroup.RUNTIME, true),

    /** 最近播放记录 */
    RECENT_PLAYED(StorageGroup.PLAYBACK, false),

    /** 搜索历史 */
    SEARCH_HISTORY(StorageGroup.PLAYBACK, true),

    /** 播放列表缓存：上次播放队列的快照 */
    PLAY_QUEUE(StorageGroup.PLAYBACK, false),

    /** 启动镜像：冷启动首帧播放现场 */
    BOOT_MIRROR(StorageGroup.PLAYBACK, false),

    /** 自定义歌单 */
    PLAYLIST(StorageGroup.LIBRARY, false),

    /** 收藏歌单曲序 */
    FAVORITE_ORDER(StorageGroup.LIBRARY, false),

    /** 歌手页曲序 */
    ARTIST_ORDER(StorageGroup.LIBRARY, false),

    /** 专辑页曲序 */
    ALBUM_ORDER(StorageGroup.LIBRARY, false),

    /** 代理音源 */
    PROXY_SOURCE(StorageGroup.LIBRARY, false),

    /** 设置与播放状态及背景取色 */
    SETTINGS(StorageGroup.SETTINGS, false),

    /** 悬浮播放器的位置与交互偏好 */
    MINI_PLAYER_LAYOUT(StorageGroup.SETTINGS, false),

    /** 待更新信息 */
    UPDATE_INFO(StorageGroup.SETTINGS, false),

    /** 第三方 UI 插件索引与包文件 */
    UI_PLUGIN(StorageGroup.SETTINGS, false),

    /** 缓存目录里未登记的产出 */
    RESIDUE_CACHE(StorageGroup.UNCLAIMED, true),

    /** 私有目录里未登记的产出 */
    RESIDUE_PRIVATE(StorageGroup.UNCLAIMED, true),

    /** 外部专属目录里未登记的产出 */
    RESIDUE_EXTERNAL(StorageGroup.UNCLAIMED, true),

    /** 公共下载目录里未登记的产出 */
    RESIDUE_MEDIA(StorageGroup.UNCLAIMED, true),
}

/** 一键清理的范围：只清可随时重建的痕迹与未登记文件，不动音频、歌词与封面 */
val QUICK_CLEAR_CATEGORIES: Set<StorageCategory> = setOf(
    StorageCategory.LOG,
    StorageCategory.UPDATE_PACKAGE,
    StorageCategory.SEARCH_HISTORY,
    StorageCategory.RESIDUE_CACHE,
    StorageCategory.RESIDUE_PRIVATE,
    StorageCategory.RESIDUE_EXTERNAL,
    StorageCategory.RESIDUE_MEDIA,
)

/** 单类产出占用 */
data class CacheUsage(
    val category: StorageCategory,
    val fileCount: Int,
    val sizeBytes: Long,
)

/** 明细里的单个文件 */
data class CacheFile(
    val name: String,
    val sizeBytes: Long,
)

/** 分类明细：文件按体积倒序，超出上限只保留最大的部分 */
data class CacheDetail(
    val category: StorageCategory,
    val files: List<CacheFile>,
    val totalCount: Int,
)

/** 登记条目：归类与落点；路径引用产出方入口 */
class StorageEntry(
    val category: StorageCategory,
    /** 具名持久化声明；目录类产出为 null */
    val persisted: PersistedData? = null,
    val resolve: (Context) -> List<File>,
)

/** 落点根：根内未主张的产出计入该根的残留分类 */
class StorageRoot(
    val category: StorageCategory,
    val resolve: (Context) -> File?,
)

/**
 * 产出登记表：存储页按此枚举统计
 * 每个可写根都列在这里，未登记项会落到对应根名的残留分类，不会被静默漏掉
 */
object StorageRegistry {

    /** 登记条目：顺序即分类展示顺序 */
    val entries: List<StorageEntry> = listOf(
        // 图片缓存：目录整体可重建
        locations(StorageCategory.COVER_CURRENT) { context -> listOf(CurrentCoverCache.location(context)) },
        locations(StorageCategory.COVER_LARGE) { context -> listOf(LargeCoverStore.location(context)) },
        locations(StorageCategory.COVER_THUMBNAIL) { context -> listOf(ThumbnailDiskCache.location(context)) },
        // 在线音频与歌词：公共下载目录，另含私有兜底目录
        locations(StorageCategory.AUDIO) { context ->
            listOf(File(MusicMetadataCache.mediaRoot(context), StoragePaths.AUDIO_DIR_NAME))
        },
        locations(StorageCategory.LYRIC) { context -> metadataLocations(context, MusicMetadataCache.lyricRoot(context)) },

        // 中转文件，残留只在存储页手动清理
        locations(StorageCategory.TEMP_FILE) { context -> tempFiles(context) },
        // 日志仅保留今日，清理时逐文件删
        locations(StorageCategory.LOG) { context -> logFiles(context) },
        // 安装包校验后即删，残留只在存储页手动清理
        locations(StorageCategory.UPDATE_PACKAGE) { context -> updatePackages(context) },
        // 基线配置标记由系统写入，删后重建
        locations(StorageCategory.PROFILE_INSTALL) { context -> profileFiles(context) },
        // 以下为具名持久化数据
        persisted(StorageCategory.RECENT_PLAYED, RECENT_PLAYED_STORE),
        persisted(StorageCategory.SEARCH_HISTORY, SEARCH_HISTORY_STORE),
        persisted(StorageCategory.PLAY_QUEUE, PLAYBACK_QUEUE_STORE),
        persisted(StorageCategory.BOOT_MIRROR, BOOT_MIRROR_STORE),
        persisted(StorageCategory.PLAYLIST, PLAYLISTS_STORE),
        persisted(StorageCategory.FAVORITE_ORDER, FAVORITE_ORDER_STORE),
        persisted(StorageCategory.ARTIST_ORDER, ARTIST_ORDER_STORE),
        persisted(StorageCategory.ALBUM_ORDER, ALBUM_ORDER_STORE),
        persisted(StorageCategory.PROXY_SOURCE, PROXY_SOURCE_STORE),
        // 设置与播放状态同一文件
        persisted(StorageCategory.SETTINGS, SETTINGS_STORE),
        persisted(StorageCategory.MINI_PLAYER_LAYOUT, MINI_PLAYER_LAYOUT_STORE),
        persisted(StorageCategory.UPDATE_INFO, UPDATE_STORE),
        StorageEntry(StorageCategory.UI_PLUGIN, persisted = UI_PLUGIN_STORE) { context ->
            listOf(UI_PLUGIN_STORE.locate(context), uiPluginPackagesRoot(context))
        },
    )

    /**
     * 落点根：每个可写根目录一条
     * 根之间不得包含，重合目录去重
     */
    val roots: List<StorageRoot> = listOf(
        StorageRoot(StorageCategory.RESIDUE_CACHE) { context -> context.cacheDir },
        StorageRoot(StorageCategory.RESIDUE_PRIVATE) { context -> context.filesDir },
        StorageRoot(StorageCategory.RESIDUE_EXTERNAL) { context -> context.getExternalFilesDir(null) },
        StorageRoot(StorageCategory.RESIDUE_MEDIA) { context -> MusicMetadataCache.mediaRoot(context) },
    )

    /** 分类登记的落点；残留分类动态计算，此处返回空 */
    fun locations(context: Context, category: StorageCategory): List<File> =
        entries.filter { it.category == category }.flatMap { it.resolve(context) }

    /** 已被主张的路径，供残留扫描剪枝 */
    fun claimedPaths(context: Context): Set<String> =
        entries.flatMap { entry -> entry.resolve(context).map { it.absolutePath } }.toSet()

    /** 某个残留分类下的文件：根目录内未被任何条目主张的部分 */
    fun residueFiles(context: Context, category: StorageCategory): List<File> {
        val root = roots.firstOrNull { it.category == category }?.resolve(context) ?: return emptyList()
        return collectUnclaimedFiles(root, claimedPaths(context))
    }

    private fun persisted(category: StorageCategory, data: PersistedData) =
        StorageEntry(category, persisted = data) { context -> listOf(data.locate(context)) }

    private fun locations(category: StorageCategory, resolve: (Context) -> List<File>) =
        StorageEntry(category, resolve = resolve)

    // cacheDir 中转文件，按前缀匹配
    fun tempFiles(context: Context): List<File> = context.cacheDir
        .listFiles { file -> file.isFile && StoragePaths.TEMP_FILE_PREFIXES.any { file.name.startsWith(it) } }
        ?.toList()
        .orEmpty()

    // 只认文件；目录保留供继续写入
    fun logFiles(context: Context): List<File> = CrashLogManager.logDirectory(context)
        .listFiles { file -> file.isFile }
        ?.toList()
        .orEmpty()

    // 专属下载目录下按 apk 扩展名匹配
    fun updatePackages(context: Context): List<File> = File(
        context.getExternalFilesDir(null),
        StoragePaths.UPDATE_DIR_NAME,
    )
        .listFiles { file -> file.isFile && file.extension.equals("apk", ignoreCase = true) }
        ?.toList()
        .orEmpty()

    // 基线配置由系统在安装与更新时写入，按前缀匹配
    fun profileFiles(context: Context): List<File> = context.filesDir
        .listFiles { file -> file.isFile && StoragePaths.PROFILE_FILE_PREFIXES.any { file.name.startsWith(it) } }
        ?.toList()
        .orEmpty()

    // 公共下载与专属目录两处，重合只留一处
    private fun metadataLocations(context: Context, primary: File): List<File> {
        val fallback = context.getExternalFilesDir(null)?.let { File(it, primary.name) }
        return listOfNotNull(primary, fallback).distinctBy { it.absolutePath }
    }
}

/** 收集根目录内未被主张的残留项；整份主张剪枝，部分主张下钻 */
fun collectUnclaimedFiles(dir: File, claimedPaths: Set<String>): List<File> {
    val found = mutableListOf<File>()
    collectUnclaimed(dir, claimedPaths) { found += it }
    return found
}

private fun collectUnclaimed(dir: File, claimedPaths: Set<String>, onUnclaimed: (File) -> Unit) {
    val children = runCatching { dir.listFiles() }.getOrNull() ?: return
    children.forEach { child ->
        val path = child.absolutePath
        when {
            // 已被主张，整棵剪掉
            path in claimedPaths -> Unit
            // 部分主张则下钻，剩多少记多少
            claimedPaths.any { it.startsWith(path + File.separator) } ->
                collectUnclaimed(child, claimedPaths, onUnclaimed)
            // 无人主张，整份计入残留
            else -> onUnclaimed(child)
        }
    }
}
