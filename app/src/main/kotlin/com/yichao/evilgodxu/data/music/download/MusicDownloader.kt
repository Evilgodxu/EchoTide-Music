package com.yichao.evilgodxu.data.music.download

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import androidx.core.net.toUri
import com.yichao.evilgodxu.data.music.api.LOSSLESS_TIERS
import com.yichao.evilgodxu.data.music.api.isHttpUrl
import com.yichao.evilgodxu.data.music.api.MusicHttpClient
import com.yichao.evilgodxu.data.music.api.NeteaseMusicApi
import com.yichao.evilgodxu.data.music.api.enrichTrackDetail
import com.yichao.evilgodxu.data.music.PlaylistRefresher
import com.yichao.evilgodxu.data.music.metadata.CoverUpdate
import com.yichao.evilgodxu.data.music.metadata.MetadataEnricher
import com.yichao.evilgodxu.data.music.metadata.MusicMetadataCache
import com.yichao.evilgodxu.data.music.metadata.MusicMetadataEditor
import com.yichao.evilgodxu.data.music.metadata.MusicMetadataWriter
import com.yichao.evilgodxu.data.music.metadata.TagField
import com.yichao.evilgodxu.data.music.metadata.TrackTagFields
import com.yichao.evilgodxu.data.music.metadata.cachedTagFields
import com.yichao.evilgodxu.data.music.metadata.parseReplayGainDb
import com.yichao.evilgodxu.data.music.metadata.remapCoverCaches
import com.yichao.evilgodxu.data.music.metadata.TrackMetadataEditor
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.data.music.analysis.ContainerFormat
import com.yichao.evilgodxu.data.music.analysis.ContainerHeaderParser
import com.yichao.evilgodxu.data.music.analysis.computeAndWriteReplayGainTags
import com.yichao.evilgodxu.data.music.analysis.isLosslessFormatName
import com.yichao.evilgodxu.data.music.analysis.TrackAudioInfoReader
import com.yichao.evilgodxu.data.music.analysis.formatDisplayName
import com.yichao.evilgodxu.data.music.panel.resolvePlayUrlByQuality
import com.yichao.evilgodxu.data.music.playback.MusicPlaybackState
import com.yichao.evilgodxu.data.music.playback.TrackSwitchKind
import com.yichao.evilgodxu.data.music.playback.replaceLoadedTrackSource
import com.yichao.evilgodxu.data.music.playback.swapCurrentSourceToUri
import com.yichao.evilgodxu.data.music.proxy.ProxySourceEngine
import com.yichao.evilgodxu.data.music.proxy.ProxySourceStore
import com.yichao.evilgodxu.data.persistence.StoragePaths
import com.yichao.evilgodxu.log.CrashLogManager
import com.yichao.evilgodxu.utils.ignoreFailure
import java.io.File
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request

// 在线缓存下载：流式写入公共下载目录，完成后重定向播放源
// 封面与歌词任务入参，供同次内嵌
internal suspend fun cacheToDownloads(
    context: Context,
    result: NeteaseSongSearchResult,
    url: String,
    trackId: Long,
    playbackState: MusicPlaybackState,
    metadataEnricher: MetadataEnricher,
    playlistRefresher: PlaylistRefresher,
    coverDeferred: Deferred<ByteArray?>? = null,
    lyricDeferred: Deferred<String?>? = null,
) {
    // 切歌后缓存仍继续，完成后把索引指向本地文件
    try {
        if (!url.isHttpUrl()) return
        // 按 URL 后缀推断格式，避免误存为 mp3
        val extension = url.substringBefore('?')
            .substringAfterLast('.', "")
            .lowercase()
            .takeIf { it in AUDIO_EXTENSIONS } ?: "mp3"
        val fileName = audioFileName(result, extension)

        val existingUri = findExistingDownload(context, fileName)
        if (existingUri != null) {
            withContext(Dispatchers.Main) {
                // 复用缓存，仅指向本地文件，播放仍在线
                updateTrackAudioUri(playbackState, trackId, existingUri)
            }
            // 等封面就绪再内嵌，扫描时生成系统缩略图
            val coverEmbedded = embedCachedMetadata(
                context, playbackState, trackId, existingUri, result, coverDeferred.awaitCover(), lyricDeferred.awaitLyrics(),
            )
            // 补全歌词并回收无引用缓存
            metadataEnricher.enrichAndCleanup(context, playbackState)
            // 旧缓存也要入库刷新，避免从未入库
            val path = registerCachedFileAsLocal(context, playbackState, trackId, existingUri, playlistRefresher)
            if (coverEmbedded) notifyCachedCoverReady(playbackState, trackId, path)
            applyCachedReplayGain(
                context, playbackState, trackId, existingUri, path, result, recompute = false,
            )
            return
        }

        // 先落临时文件再写入 MediaStore，不驻留内存
        cleanupStaleTempFiles(context)
        val tempFile = File.createTempFile("download", ".$extension", context.cacheDir)
        var audioUri: String? = null
        try {
            val request = Request.Builder().url(url).build()
            MusicHttpClient.client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return
                resp.body.byteStream().use { input ->
                    tempFile.outputStream().use { output -> input.copyTo(output, STREAM_BUFFER_SIZE) }
                }
            }

            // ≤30s 试听片段不缓存，保持在线播放
            if (isTrialAudioFile(tempFile)) return

            // 写入期间标 pending，半截条目不会被命中
            val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val contentValues = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, audioMimeType(extension))
                put(MediaStore.Downloads.RELATIVE_PATH, audioCachedRelativePath())
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(collection, contentValues)
            if (uri != null) {
                try {
                    context.contentResolver.openOutputStream(uri)?.use { os ->
                        tempFile.inputStream().use { input -> input.copyTo(os, STREAM_BUFFER_SIZE) }
                    } ?: throw IllegalStateException("无法打开下载条目输出流: $uri")
                    // 完整写入后才发布，失败不留空缓存
                    context.contentResolver.update(
                        uri,
                        ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
                        null,
                        null,
                    )
                    audioUri = uri.toString()
                } catch (e: Exception) {
                    ignoreFailure { context.contentResolver.delete(uri, null, null) }
                    throw e
                }
            }
        } finally {
            tempFile.delete()
        }
        if (audioUri == null) return

        withContext(Dispatchers.Main) {
            updateTrackAudioUri(playbackState, trackId, audioUri)
        }
        // 等封面再内嵌；此时源仍在线，可整文件重写
        val coverEmbedded = embedCachedMetadata(
            context, playbackState, trackId, audioUri, result, coverDeferred.awaitCover(), lyricDeferred.awaitLyrics(),
        )
        metadataEnricher.enrichAndCleanup(context, playbackState)
        val path = registerCachedFileAsLocal(context, playbackState, trackId, audioUri, playlistRefresher)
        if (coverEmbedded) notifyCachedCoverReady(playbackState, trackId, path)
        applyCachedReplayGain(
            context, playbackState, trackId, audioUri, path, result, recompute = true,
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        CrashLogManager.logException("MusicDownloader", "缓存下载文件失败", e)
    }
}

// 同步播放缓存结果：本地播放地址、磁盘路径与媒体库 ID
internal data class SyncCachedAudio(
    val audioUri: String,
    val path: String?,
    val mediaId: Long?,
)

/**
 * 同步播放专用缓存：下载到与在线缓存相同的目录并内嵌元数据，但不触碰播放队列，
 * 准备阶段由调用方自行接管播放；失败返回 null。
 */
internal suspend fun cacheOnlineAudioForSync(
    context: Context,
    proxySourceStore: ProxySourceStore,
    result: NeteaseSongSearchResult,
    url: String,
): SyncCachedAudio? = withContext(Dispatchers.IO) {
    try {
        if (!url.isHttpUrl()) return@withContext null
        val extension = url.substringBefore('?')
            .substringAfterLast('.', "")
            .lowercase()
            .takeIf { it in AUDIO_EXTENSIONS } ?: "mp3"
        val fileName = audioFileName(result, extension)

        val existingUri = findExistingDownload(context, fileName)
        if (existingUri != null) {
            val path = queryMediaPath(context, existingUri.toUri())
            if (path != null) scanAndAwait(context, path)
            return@withContext SyncCachedAudio(
                audioUri = existingUri,
                path = path,
                mediaId = path?.let { findAudioMediaId(context, it) },
            )
        }

        cleanupStaleTempFiles(context)
        val tempFile = File.createTempFile("sync", ".$extension", context.cacheDir)
        var audioUri: String? = null
        try {
            val call = MusicHttpClient.client.newCall(Request.Builder().url(url).build())
            val cancelHandle = currentCoroutineContext().job.invokeOnCompletion { cause ->
                if (cause is CancellationException) call.cancel()
            }
            try {
                call.execute().use { resp ->
                    if (!resp.isSuccessful) return@withContext null
                    resp.body.byteStream().use { input ->
                        tempFile.outputStream().use { output -> input.copyTo(output, STREAM_BUFFER_SIZE) }
                    }
                }
            } finally {
                cancelHandle.dispose()
            }
            ensureActive()
            // ≤30s 试听片段不算完整缓存
            if (isTrialAudioFile(tempFile)) return@withContext null

            val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val contentValues = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, audioMimeType(extension))
                put(MediaStore.Downloads.RELATIVE_PATH, audioCachedRelativePath())
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(collection, contentValues)
                ?: return@withContext null
            try {
                context.contentResolver.openOutputStream(uri)?.use { os ->
                    tempFile.inputStream().use { input -> input.copyTo(os, STREAM_BUFFER_SIZE) }
                } ?: throw IllegalStateException("无法打开同步缓存输出流: $uri")
                context.contentResolver.update(
                    uri,
                    ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
                    null,
                    null,
                )
                audioUri = uri.toString()
            } catch (e: Exception) {
                ignoreFailure { context.contentResolver.delete(uri, null, null) }
                throw e
            }
        } finally {
            tempFile.delete()
        }
        val cachedUri = audioUri
        ensureActive()
        embedSyncCachedMetadata(context, proxySourceStore, cachedUri, result)
        ensureActive()
        val path = queryMediaPath(context, cachedUri.toUri())
        if (path != null) scanAndAwait(context, path)
        SyncCachedAudio(
            audioUri = cachedUri,
            path = path,
            mediaId = path?.let { findAudioMediaId(context, it) },
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        CrashLogManager.logException("MusicDownloader", "同步播放缓存失败: 歌曲=${result.title}", e)
        null
    }
}

// 同步缓存只落文件，不依赖播放状态里的当前曲目
private suspend fun embedSyncCachedMetadata(
    context: Context,
    proxySourceStore: ProxySourceStore,
    audioUri: String,
    result: NeteaseSongSearchResult,
) {
    try {
        val tempTrack = MusicTrack(
            id = 0L,
            path = "",
            audioUri = audioUri,
            title = result.title,
            artist = result.artist,
            duration = result.duration,
            albumId = 0L,
            isOnlinePlay = true,
        )
        val detailed = withTimeoutOrNull(DETAIL_WAIT_MS) {
            try {
                enrichTrackDetail(result)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                CrashLogManager.logException("MusicDownloader", "同步播放补全详情失败: ${result.title}", e)
                null
            }
        } ?: result
        val coverBytes = withTimeoutOrNull(COVER_EMBED_WAIT_MS) {
            try {
                ProxySourceEngine.coverBytes(proxySourceStore, result)
                    ?: result.coverUrl?.takeIf { it.isNotBlank() }?.let { NeteaseMusicApi.loadCoverBytes(it) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                CrashLogManager.logException("MusicDownloader", "同步播放补取封面失败: ${result.title}", e)
                null
            }
        }
        val fields = cachedTagFields(tempTrack, detailed, null)
        val coverUpdate = coverBytes?.let { CoverUpdate.Set(it) } ?: CoverUpdate.Keep
        MusicMetadataWriter.writeFields(context, tempTrack, fields, coverUpdate)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        CrashLogManager.logException("MusicDownloader", "同步播放内嵌元数据失败: 歌曲=${result.title}", e)
    }
}

/**
 * 缓存落定后自动计算并写入音量增益，不受均衡响度开关影响：新下载强制重算，复用旧缓存只在缺标签时补算。
 * 开关开启时作废引擎已落定的输出参数，让当前曲目立即按新增益输出；
 * 开关关闭时只落标签，不触碰播放参数，之后开启开关会全量作废并重读。
 */
private suspend fun applyCachedReplayGain(
    context: Context,
    playbackState: MusicPlaybackState,
    trackId: Long,
    audioUri: String,
    path: String?,
    result: NeteaseSongSearchResult,
    recompute: Boolean,
) {
    if (path.isNullOrBlank()) return
    val track = withContext(Dispatchers.Main) {
        playbackState.playlist.firstOrNull { it.path == path }
            ?: MusicTrack(
                id = trackId,
                path = path,
                audioUri = audioUri,
                title = result.title,
                artist = result.artist,
                duration = result.duration,
                albumId = 0L,
                isOnlinePlay = true,
            )
    }
    val existingFields = TrackMetadataEditor.read(context, track)?.fields
    val hasGain = parseReplayGainDb(existingFields?.get(TagField.REPLAY_GAIN_TRACK_GAIN)) != null
    val written = if (recompute || !hasGain) computeAndWriteReplayGainTags(context, track) else false
    // 写回失败且原本没有增益标签时，宁可留空也不作废播放参数
    if (!written && !hasGain) return
    if (playbackState.volumeGainSwitchOn) playbackState.invalidateReplayGainTags()
}

// 入库并刷新列表；按真实路径重新定位迁移条目，返回磁盘路径
private suspend fun registerCachedFileAsLocal(
    context: Context,
    playbackState: MusicPlaybackState,
    trackId: Long,
    audioUri: String,
    playlistRefresher: PlaylistRefresher,
): String? {
    val path = queryMediaPath(context, audioUri.toUri()) ?: return null
    scanAndAwait(context, path)
    playlistRefresher.refresh(context, playbackState, restoreCurrent = true)
    withContext(Dispatchers.Main) {
        val current = playbackState.currentTrack ?: return@withContext
        if (current.id != trackId) return@withContext
        val migratedIndex = playbackState.playlist.indexOfFirst { it.path == path }
        if (migratedIndex >= 0 && playbackState.playlist[migratedIndex].id != trackId) {
            val migrated = playbackState.playlist[migratedIndex]
            // 封面地址换到本地条目：先迁内存缩略图、取色、当前曲封面与大封面，再换 currentTrack，
            // 避免换键瞬间封面占位、背景帧与取色全部重来造成闪烁
            if (current.audioUri != migrated.audioUri) {
                withContext(Dispatchers.IO) { remapCoverCaches(context, current.audioUri, migrated.audioUri) }
                playbackState.backgroundColors.remapUri(current.audioUri, migrated.audioUri)
            }
            // 内容同源，直接替换不做横移，避免接缝
            playbackState.beginTrackSwitch(TrackSwitchKind.SameContent)
            playbackState.rememberMigratedTrack(trackId, migrated.id)
            playbackState.currentIndex = migratedIndex
            playbackState.currentTrack = migrated
        }
        // 用本地文件补齐信息条，避免空白
        playbackState.refreshTrackFormatInfoFromLocal(context)
    }
    // 曲库新增该曲，通知补扫副歌片段
    withContext(Dispatchers.Main) {
        playbackState.onLibraryChanged()
    }
    return path
}

/**
 * 缓存文件内嵌封面后通知封面链路：在线曲切歌时封面尚未就绪，
 * 取色与预渲染的窗口早已过去，这里推进版本号让背景与封面组件按当前条目重取重算。
 */
private suspend fun notifyCachedCoverReady(playbackState: MusicPlaybackState, trackId: Long, path: String?) {
    withContext(Dispatchers.Main) {
        val playlist = playbackState.playlist
        val cached = playlist.firstOrNull { it.id == trackId }
            ?: path?.let { p -> playlist.firstOrNull { it.path == p } }
        val current = playbackState.currentTrack
        val uris = listOfNotNull(cached?.audioUri, current?.audioUri).distinct()
        uris.forEach { playbackState.coverCache.notifyCoverReady(it) }
        if (current != null && (current.id == trackId || (path != null && current.path == path))) {
            playbackState.artworkCache.cacheCurrentCoverAndColor(current)
        }
    }
}

internal fun sanitizeFileName(name: String): String {
    return name.replace(Regex("[/\\\\:*?\"<>|]"), "_")
        .take(80)
        .trim()
}

// 仅按“歌曲标题 - 艺术家”命名，除扩展名外不附加其他内容
internal fun audioFileName(result: NeteaseSongSearchResult, extension: String): String =
    "${sanitizeFileName(result.title)} - ${sanitizeFileName(result.artist)}.$extension"

// 缓存相对路径，与统计端共用同一份事实
private fun audioCachedRelativePath(): String =
    "${Environment.DIRECTORY_DOWNLOADS}/${MusicMetadataCache.CACHE_DIR_NAME}/${StoragePaths.AUDIO_DIR_NAME}"

// 扫描后等完成，否则 IS_MUSIC 缺失会少歌
private suspend fun scanAndAwait(context: Context, path: String) {
    withTimeoutOrNull(SCAN_TIMEOUT_MS) {
        suspendCancellableCoroutine { cont ->
            MediaScannerConnection.scanFile(context, arrayOf(path), null) { _, _ ->
                cont.resume(Unit)
            }
        }
    }
}

// 查询媒体库条目的真实路径
private fun queryMediaPath(context: Context, uri: Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0).takeIf { it.isNotBlank() } else null
    }
}.getOrNull()

// 支持的扩展名，按 URL 推断格式
private val AUDIO_EXTENSIONS = setOf("mp3", "flac", "ogg", "m4a", "wav", "aif", "aiff", "aifc", "aac", "opus")

// 流式复制缓冲大小
private const val STREAM_BUFFER_SIZE = 64 * 1024
// 容器头读取窗口
private const val HEADER_WINDOW_BYTES = 16 * 1024

// 扫描等待上限，超时由后续刷新兜底
private const val SCAN_TIMEOUT_MS = 10_000L

// 临时文件前缀统一登记；冷启动按前缀回收
// 超 30 分钟未删即视为异常残留
private const val TEMP_STALE_MS = 30 * 60 * 1000L
// 清理节流 60s，避免频繁遍历目录
private const val TEMP_CLEANUP_INTERVAL_MS = 60 * 1000L

@Volatile
private var lastTempCleanupAt = 0L

// 避免缓存目录被半截文件长期占用
private fun cleanupStaleTempFiles(context: Context) {
    val now = System.currentTimeMillis()
    if (now - lastTempCleanupAt < TEMP_CLEANUP_INTERVAL_MS) return
    lastTempCleanupAt = now
    ignoreFailure {
        context.cacheDir.listFiles { f -> StoragePaths.TEMP_FILE_PREFIXES.any { f.name.startsWith(it) } }
            ?.forEach { f -> if (now - f.lastModified() > TEMP_STALE_MS) f.delete() }
    }
}

private fun isTrialAudioFile(file: File): Boolean {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(file.absolutePath)
        val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        durationMs in 1..30_000
    } catch (e: Exception) {
        false
    } finally {
        retriever.release()
    }
}

// 平台读不到 mime 时按扩展名判定，避免 AIFF 等无平台提取器的格式被误判；
// WAV/AIFF-C/OGG 里实际码流可能是压缩有损，容器头能认定时以容器头为准
private fun isLosslessAudioFile(file: File): Boolean {
    val container = readContainerFormatOfFile(file)
    if (container?.codecName != null) return isLosslessFormatName(container.codecName)
    val retriever = MediaMetadataRetriever()
    val mime = try {
        retriever.setDataSource(file.absolutePath)
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE)
    } catch (e: Exception) {
        null
    } finally {
        ignoreFailure { retriever.release() }
    }
    return formatDisplayName(file.absolutePath, mime)?.let(::isLosslessFormatName) == true
}

private fun readContainerFormatOfFile(file: File): ContainerFormat? = runCatching {
    val head = file.inputStream().use { input ->
        val buffer = ByteArray(HEADER_WINDOW_BYTES)
        var read = 0
        while (read < buffer.size) {
            val step = input.read(buffer, read, buffer.size - read)
            if (step <= 0) break
            read += step
        }
        buffer.copyOf(read)
    }
    val id3Size = ContainerHeaderParser.id3v2TagSize(head)
    val body = if (id3Size > 0) head.copyOfRange(id3Size, head.size) else head
    ContainerHeaderParser.parse(body, id3Size.toLong(), file.length())
}.getOrNull()

private fun audioMimeType(extension: String): String = when (extension) {
    "flac" -> "audio/flac"
    "ogg" -> "audio/ogg"
    "m4a" -> "audio/mp4"
    "wav" -> "audio/x-wav"
    "aif", "aiff", "aifc" -> "audio/x-aiff"
    "aac" -> "audio/aac"
    "opus" -> "audio/opus"
    else -> "audio/mpeg"
}

internal suspend fun findExistingDownload(
    context: Context,
    fileName: String,
): String? = withContext(Dispatchers.IO) {
    try {
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val projection = arrayOf(MediaStore.Downloads._ID)
        // 只认已发布条目，pending 内容不完整
        val selection = "${MediaStore.Downloads.DISPLAY_NAME} = ? AND " +
                "${MediaStore.Downloads.RELATIVE_PATH} = ? AND " +
                "${MediaStore.Downloads.IS_PENDING} = 0"
        val args = arrayOf(fileName, Environment.DIRECTORY_DOWNLOADS + "/YiChao/Audio/")
        context.contentResolver.query(collection, projection, selection, args, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val id = cursor.getLong(0)
                return@withContext Uri.withAppendedPath(collection, id.toString()).toString()
            }
        }
    } catch (e: Exception) {
        CrashLogManager.logException("MusicDownloader", "查询已下载文件失败", e)
    }
    null
}

internal suspend fun updateTrackAudioUri(
    playbackState: MusicPlaybackState,
    trackId: Long,
    audioUri: String,
) {
    val idx = playbackState.playlist.indexOfFirst { it.id == trackId }
    if (idx < 0) return
    val previousUri = playbackState.playlist[idx].audioUri
    // 在线直链转缓存地址（封面尚未内嵌）：先把已发布的封面与取色迁到新地址，再换 currentTrack，
    // 否则显示端按新键同步取不到图，封面占位与背景帧会闪一下
    if (previousUri != audioUri) {
        withContext(Dispatchers.IO) { remapCoverCaches(playbackState.appContext, previousUri, audioUri) }
        playbackState.backgroundColors.remapUri(previousUri, audioUri)
    }
    val updated = playbackState.playlist[idx].copy(audioUri = audioUri)
    val list = playbackState.playlist.toMutableList()
    list[idx] = updated
    playbackState.playlist = list
    if (playbackState.currentTrack?.id == trackId) {
        playbackState.currentTrack = updated
    }
    // 有过滤时回写默认队列，否则退回旧 URI
    if (playbackState.queueFilter != null) {
        playbackState.defaultPlaylist = playbackState.defaultPlaylist.map { item ->
            if (item.id == trackId) updated else item
        }
    }
    playbackState.persistPlaylist()
}

// 写入标题/艺术家与封面原图，扫描生成系统缩略图
// 歌词内嵌等待上限 8s，避免拖慢写入
private const val LYRIC_EMBED_WAIT_MS = 8_000L

// 详情补全等待上限，超时用搜索字段
private const val DETAIL_WAIT_MS = 5_000L

/** 等待歌词并取增强 LRC；超时或失败只放弃内嵌 */
private suspend fun Deferred<String?>?.awaitLyrics(): String? =
    this?.let { runCatching { withTimeoutOrNull(LYRIC_EMBED_WAIT_MS) { it.await() } }.getOrNull() }

// 封面内嵌等待上限，超时或任务失败改由补取兜底
private const val COVER_EMBED_WAIT_MS = 8_000L

/** 等待封面字节；任务失败或超时返回 null，调用方自身被取消则照常向上传播 */
private suspend fun Deferred<ByteArray?>?.awaitCover(): ByteArray? =
    this?.let { job ->
        try {
            withTimeoutOrNull(COVER_EMBED_WAIT_MS) { job.await() }
        } catch (e: Exception) {
            // 调用方仍活跃时，封面任务自身失败按未取到处理
            currentCoroutineContext().ensureActive()
            null
        }
    }

/** 未随任务带入的封面（如换档续试、首次取图失败）就地补取，保证缓存文件内嵌封面 */
private suspend fun fetchCachedCoverBytes(
    playbackState: MusicPlaybackState,
    result: NeteaseSongSearchResult,
): ByteArray? = withTimeoutOrNull(COVER_EMBED_WAIT_MS) {
    try {
        ProxySourceEngine.coverBytes(playbackState.proxySourceStore, result)
            ?: result.coverUrl?.takeIf { it.isNotBlank() }?.let { NeteaseMusicApi.loadCoverBytes(it) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        CrashLogManager.logException("MusicDownloader", "补取缓存封面失败: 歌曲=${result.title}", e)
        null
    }
}

private suspend fun embedCachedMetadata(
    context: Context,
    playbackState: MusicPlaybackState,
    trackId: Long,
    audioUri: String,
    result: NeteaseSongSearchResult,
    coverOriginal: ByteArray?,
    lyrics: String?,
): Boolean {
    // 队列条目可能已被刷新替换，按下载地址兜底构造，避免整段内嵌跳过
    val track = playbackState.playlist.firstOrNull { it.id == trackId }
        ?: playbackState.currentTrack?.takeIf { it.id == trackId }
        ?: MusicTrack(
            id = trackId,
            path = "",
            audioUri = audioUri,
            title = result.title,
            artist = result.artist,
            duration = result.duration,
            albumId = 0L,
            isOnlinePlay = true,
        )
    // 详情接口补全缺少字段，失败则按搜索字段写
    val detailed = withTimeoutOrNull(DETAIL_WAIT_MS) { enrichTrackDetail(result) } ?: result
    val fields = cachedTagFields(track, detailed, lyrics)
    val coverBytes = coverOriginal ?: fetchCachedCoverBytes(playbackState, result)
    val coverUpdate = coverBytes?.let { CoverUpdate.Set(it) } ?: CoverUpdate.Keep
    val ok = MusicMetadataWriter.writeFields(context, track, fields, coverUpdate)
    if (!ok) {
        CrashLogManager.logException(
            "MusicDownloader",
            "内嵌缓存元数据失败: 歌曲=${track.title} - ${track.artist}, uri=${track.audioUri}, 封面=${coverBytes?.size ?: 0}B",
        )
    }
    // 只有确实写入了新封面才需要通知封面链路重取
    return ok && coverBytes != null
}

// 升级无损：下载→改索引→写标签→续播→删旧文件
internal suspend fun upgradeTrackToLossless(
    context: Context,
    playbackState: MusicPlaybackState,
    track: MusicTrack,
    candidate: NeteaseSongSearchResult,
): Boolean {
    if (!track.isLocalAudioSource) return false
    // 先 Hi-Res 后普通无损，按下载验证结果回退
    var newUri: String? = null
    for (tier in LOSSLESS_TIERS) {
        val candidateUrl = resolvePlayUrlByQuality(playbackState.proxySourceStore, candidate, tier) ?: continue
        newUri = downloadLosslessToDownloads(context, candidate, candidateUrl)
        if (newUri != null) break
    }
    val downloadedUri = newUri ?: return false
    // 承接旧缩略图与背景色到新 URI，避免闪占位符
    remapCoverCaches(context, track.audioUri, downloadedUri)
    playbackState.backgroundColors.remapUri(track.audioUri, downloadedUri)
    val newPath = queryMediaPath(context, downloadedUri.toUri()).orEmpty()
    // 记录进度，新文件起播时还原
    val resumePosition = withContext(Dispatchers.Main) {
        playbackState.nativeEngine?.currentPositionMs()?.coerceAtLeast(0L) ?: 0L
    }
    // 索引指向新文件，同时更新本地路径
    val upgradedIndex = withContext(Dispatchers.Main) {
        val idx = playbackState.playlist.indexOfFirst { it.id == track.id }
        if (idx < 0) return@withContext -1
        val updated = playbackState.playlist[idx].copy(audioUri = downloadedUri, path = newPath)
        val list = playbackState.playlist.toMutableList()
        list[idx] = updated
        playbackState.playlist = list
        if (playbackState.currentTrack?.id == track.id) {
            playbackState.currentTrack = updated
        }
            // 有过滤时一并回写默认队列
        if (playbackState.queueFilter != null) {
            playbackState.defaultPlaylist = playbackState.defaultPlaylist.map { item ->
                if (item.id == track.id) updated else item
            }
        }
        playbackState.persistPlaylist()
        idx
    }
    // 先写元数据再起播，避免播放中被重写
    embedUpgradeMetadata(context, playbackState, track, candidate)
    // 换源续播；队列残留项也须换成新 URI
    val updatedTrack = withContext(Dispatchers.Main) {
        playbackState.playlist.firstOrNull { it.id == track.id }
    }
    val sourceReplaced = withContext(Dispatchers.Main) {
        val currentMediaId = playbackState.nativeEngine?.currentMediaId
        val target = updatedTrack ?: track.copy(audioUri = downloadedUri, path = newPath)
        when {
            upgradedIndex >= 0 && currentMediaId == track.id.toString() ->
                swapCurrentSourceToUri(playbackState, upgradedIndex, resumePosition)
            // 状态层无此曲时仍替换队列项，失败则保留旧文件
            else -> replaceLoadedTrackSource(playbackState, target)
        }
    }
    // 立即持久化新 URI，否则窗口内退出会落盘旧值
    playbackState.persistState()
    // 主动刷新格式信息条，换源不触发切歌回调
    withContext(Dispatchers.Main) {
        playbackState.refreshIdleTrackFormatInfo(context)
    }
    // 引用全换新后才删旧文件，失败则保留
    if (sourceReplaced) {
        deleteOldAudioFile(context, track, downloadedUri)
        // 扫描入库新文件，移除旧条目
        if (newPath.isNotBlank()) scanAndAwait(context, newPath)
        // 迁移收藏与歌单关联到新 ID，否则随旧 ID 丢失
        if (newPath.isNotBlank()) {
            findAudioMediaId(context, newPath)?.takeIf { it != track.id }?.let { newId ->
                playbackState.migrateTrackId(track.id, newId)
            }
        }
    } else {
        CrashLogManager.logException(
            "MusicDownloader",
            "无损升级未完成播放源替换，保留旧文件: 歌曲=${track.title}, 旧URI=${track.audioUri}",
        )
    }
    return true
}

// 按真实路径查音频条目 ID，扫描会另建记录
private fun findAudioMediaId(context: Context, path: String): Long? =
    runCatching {
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Audio.Media._ID),
            "${MediaStore.Audio.Media.DATA}=?",
            arrayOf(path),
            null,
        )?.use { cursor -> if (cursor.moveToFirst()) cursor.getLong(0) else null }
    }.getOrNull()

// 以旧标签为底，仅标题与艺术家用候选覆盖，其余只补空
private suspend fun embedUpgradeMetadata(
    context: Context,
    playbackState: MusicPlaybackState,
    track: MusicTrack,
    candidate: NeteaseSongSearchResult,
) {
    val updated = playbackState.playlist.firstOrNull { it.id == track.id } ?: track
    try {
        val oldTags = withContext(Dispatchers.IO) { MusicMetadataEditor.read(context, track) }
        val coverBytes = MusicMetadataEditor.readCover(context, track)
        val fields = TrackTagFields.overlay(oldTags.fields) {
            put(TagField.TITLE, candidate.title)
            put(TagField.ARTIST, candidate.artist)
            oldTags.lyrics?.takeIf { it.isNotBlank() }?.let { put(TagField.LYRICS, it) }
            // 只填空位，已有值优先
            fun fillAbsent(field: TagField, value: String?) {
                if (oldTags.fields[field].isNullOrBlank()) put(field, value)
            }
            fillAbsent(TagField.ALBUM, candidate.album)
            fillAbsent(TagField.DATE, candidate.releaseDate)
            fillAbsent(TagField.TRACK_NUMBER, candidate.trackNumber?.toString())
            fillAbsent(TagField.DISC_NUMBER, candidate.discNumber?.toString())
            fillAbsent(TagField.COPYRIGHT, candidate.copyright)
        }
        val coverUpdate = coverBytes?.let { CoverUpdate.Set(it) } ?: CoverUpdate.Keep
        MusicMetadataWriter.writeFields(context, updated, fields, coverUpdate)
    } catch (e: Exception) {
        CrashLogManager.logException("MusicDownloader", "内嵌无损升级元数据失败: 歌曲=${candidate.title}", e)
    }
}

// 下载无损到公共目录；试听或失败返回 null
private suspend fun downloadLosslessToDownloads(
    context: Context,
    result: NeteaseSongSearchResult,
    url: String,
): String? = withContext(Dispatchers.IO) {
    try {
        if (!url.isHttpUrl()) return@withContext null
        // 按 URL 后缀推断格式，默认 flac
        val extension = url.substringBefore('?')
            .substringAfterLast('.', "")
            .lowercase()
            .takeIf { it in AUDIO_EXTENSIONS } ?: "flac"
        val fileName = audioFileName(result, extension)
        cleanupStaleTempFiles(context)
        val tempFile = File.createTempFile("upgrade", ".$extension", context.cacheDir)
        try {
            val request = Request.Builder().url(url).build()
            MusicHttpClient.client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                resp.body.byteStream().use { input ->
                    tempFile.outputStream().use { output -> input.copyTo(output, STREAM_BUFFER_SIZE) }
                }
            }
            // 试听片段不入库不升级
            if (isTrialAudioFile(tempFile)) return@withContext null
            // 校验确为无损，避免有损顶替
            if (!isLosslessAudioFile(tempFile)) return@withContext null
            val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val contentValues = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, audioMimeType(extension))
                put(MediaStore.Downloads.RELATIVE_PATH, audioCachedRelativePath())
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(collection, contentValues)
                ?: return@withContext null
            try {
                context.contentResolver.openOutputStream(uri)?.use { os ->
                    tempFile.inputStream().use { input -> input.copyTo(os, STREAM_BUFFER_SIZE) }
                } ?: throw IllegalStateException("无法打开无损下载条目输出流: $uri")
                // 完整写入才发布，失败回收新条目
                context.contentResolver.update(
                    uri,
                    ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
                    null,
                    null,
                )
            } catch (e: Exception) {
                ignoreFailure { context.contentResolver.delete(uri, null, null) }
                throw e
            }
            uri.toString()
        } finally {
            tempFile.delete()
        }
    } catch (e: Exception) {
        CrashLogManager.logException("MusicDownloader", "无损升级下载失败: 歌曲=${result.title}", e)
        null
    }
}

// 删除旧文件并清理媒体条目；起播后再删
private suspend fun deleteOldAudioFile(context: Context, track: MusicTrack, newUri: String) {
    if (track.audioUri == newUri) return
    val scheme = runCatching { track.audioUri.toUri().scheme }.getOrNull()
    if (scheme != "content" && scheme != "file") return
    withContext(Dispatchers.IO) {
        ignoreFailure {
            track.audioUri.toUri().let { context.contentResolver.delete(it, null, null) }
        }
        track.path.takeIf { it.isNotBlank() }?.let { path ->
            ignoreFailure { File(path).delete() }
            MediaScannerConnection.scanFile(context, arrayOf(path), null, null)
        }
    }
}
