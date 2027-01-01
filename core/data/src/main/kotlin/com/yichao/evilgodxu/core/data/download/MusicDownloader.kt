package com.yichao.evilgodxu.core.data.download

import android.content.ContentValues
import android.content.Context
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.net.toUri
import com.yichao.evilgodxu.core.audio.analysis.isLosslessFormatName
import com.yichao.evilgodxu.core.audio.container.ContainerFormat
import com.yichao.evilgodxu.core.audio.container.ContainerHeaderParser
import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.common.ignoreFailure
import com.yichao.evilgodxu.core.common.sanitizeFileName
import com.yichao.evilgodxu.core.data.analysis.computeAndWriteReplayGainTags
import com.yichao.evilgodxu.core.data.api.LOSSLESS_TIERS
import com.yichao.evilgodxu.core.data.api.MusicHttpClient
import com.yichao.evilgodxu.core.data.api.NeteaseMusicApi
import com.yichao.evilgodxu.core.data.api.enrichTrackDetail
import com.yichao.evilgodxu.core.data.api.isHttpUrl
import com.yichao.evilgodxu.core.data.library.PlaylistRefresher
import com.yichao.evilgodxu.core.data.metadata.CoverUpdate
import com.yichao.evilgodxu.core.data.metadata.MetadataEnricher
import com.yichao.evilgodxu.core.data.metadata.MusicMetadataCache
import com.yichao.evilgodxu.core.data.metadata.MusicMetadataEditor
import com.yichao.evilgodxu.core.data.metadata.MusicMetadataWriter
import com.yichao.evilgodxu.core.data.metadata.TagField
import com.yichao.evilgodxu.core.data.metadata.TrackMetadataEditor
import com.yichao.evilgodxu.core.data.metadata.TrackTagFields
import com.yichao.evilgodxu.core.data.metadata.cachedTagFields
import com.yichao.evilgodxu.core.data.metadata.parseReplayGainDb
import com.yichao.evilgodxu.core.data.metadata.remapCoverCaches
import com.yichao.evilgodxu.core.data.panel.resolvePlayUrlByQuality
import com.yichao.evilgodxu.core.data.persistence.StoragePaths
import com.yichao.evilgodxu.core.data.playback.format.formatDisplayName
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.playback.state.replaceLoadedTrackSource
import com.yichao.evilgodxu.core.data.playback.state.swapCurrentSourceToUri
import com.yichao.evilgodxu.core.data.playback.state.swapUpgradedTrackSource
import com.yichao.evilgodxu.core.data.proxy.ProxySourceEngine
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.core.model.TrackSwitchKind
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request

// 在线缓存下载：流式写入公共下载目录，完成后重定向播放源
// 封面与歌词任务入参，供同次内嵌
suspend fun cacheToDownloads(
    context: Context,
    result: NeteaseSongSearchResult,
    url: String,
    trackId: Long,
    playbackState: MusicPlaybackState,
    metadataEnricher: MetadataEnricher,
    playlistRefresher: PlaylistRefresher,
    coverDeferred: Deferred<ByteArray?>? = null,
    lyricDeferred: Deferred<String?>? = null,
    onProgress: (Float?) -> Unit = {},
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
        var contentLength = -1L
        var totalWork = -1L
        val reportProgress = percentProgressReporter(onProgress)
        try {
            val request = Request.Builder().url(url).build()
            MusicHttpClient.client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return
                // 下载与落盘两段等量计权，服务器未给长度时进度为 null
                contentLength = resp.body.contentLength()
                totalWork = if (contentLength > 0L) contentLength * 2 else -1L
                resp.body.byteStream().use { input ->
                    tempFile.outputStream().use { output ->
                        copyWithProgress(input, output, offsetBytes = 0L, totalBytes = totalWork, onProgress = reportProgress)
                    }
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
                        tempFile.inputStream().use { input ->
                            copyWithProgress(
                                input,
                                os,
                                offsetBytes = if (totalWork > 0L) contentLength else 0L,
                                totalBytes = totalWork,
                                onProgress = reportProgress,
                            )
                        }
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
suspend fun registerCachedFileAsLocal(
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

// 仅按“歌曲标题 - 艺术家”命名，除扩展名外不附加其他内容
fun audioFileName(result: NeteaseSongSearchResult, extension: String): String =
    audioFileName(result.title, result.artist, extension)

fun audioFileName(title: String, artist: String, extension: String): String =
    "${sanitizeFileName(title)} - ${sanitizeFileName(artist)}.$extension"

// 外部打开音频的落盘结果；路径未知时为 null
data class CachedOpenedAudio(val audioUri: String, val path: String?)

/**
 * 应用外部打开的音频复制到在线缓存目录，命名沿用「标题 - 艺术家.扩展名」。
 * 同目录同名已发布文件直接复用，不重复复制；失败返回 null。
 * onProgress 在 IO 线程回调，进度按百分比取整去重，大小未知时回调 null。
 */
suspend fun cacheOpenedAudioToDownloads(
    context: Context,
    sourceUri: Uri,
    title: String,
    artist: String,
    extension: String,
    onProgress: (Float?) -> Unit = {},
): CachedOpenedAudio? = withContext(Dispatchers.IO) {
    try {
        val fileName = audioFileName(title, artist, extension)
        val existingUri = findExistingDownload(context, fileName)
        if (existingUri != null) {
            return@withContext CachedOpenedAudio(existingUri, queryMediaPath(context, existingUri.toUri()))
        }
        cleanupStaleTempFiles(context)
        val tempFile = File.createTempFile("download", ".$extension", context.cacheDir)
        // 源与落盘两段复制等量计权，大小已知时整段进度可算
        val sourceBytes = resolveAudioSize(context, sourceUri).takeIf { it > 0L }
        val totalWork = sourceBytes?.times(2) ?: -1L
        val reportProgress = percentProgressReporter(onProgress)
        val audioUri = try {
            val copied = context.contentResolver.openInputStream(sourceUri)?.use { input ->
                tempFile.outputStream().use { output ->
                    copyWithProgress(
                        input,
                        output,
                        offsetBytes = 0L,
                        totalBytes = totalWork,
                        onProgress = reportProgress,
                    )
                }
                tempFile.length() > 0L
            } ?: false
            if (!copied) return@withContext null
            // 写入期间标 pending，半截条目不会被复用命中
            val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val uri = context.contentResolver.insert(
                collection,
                ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                    put(MediaStore.Downloads.MIME_TYPE, audioMimeType(extension))
                    put(MediaStore.Downloads.RELATIVE_PATH, audioCachedRelativePath())
                    put(MediaStore.Downloads.IS_PENDING, 1)
                },
            ) ?: return@withContext null
            try {
                context.contentResolver.openOutputStream(uri)?.use { os ->
                    tempFile.inputStream().use { input ->
                        copyWithProgress(
                            input,
                            os,
                            offsetBytes = sourceBytes ?: 0L,
                            totalBytes = totalWork,
                            onProgress = reportProgress,
                        )
                    }
                } ?: throw IllegalStateException("无法打开下载条目输出流: $uri")
                context.contentResolver.update(
                    uri,
                    ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
                    null,
                    null,
                )
                uri.toString()
            } catch (e: Exception) {
                ignoreFailure { context.contentResolver.delete(uri, null, null) }
                throw e
            }
        } finally {
            tempFile.delete()
        }
        val path = queryMediaPath(context, audioUri.toUri())
        path?.let { scanAndAwait(context, it) }
        CachedOpenedAudio(audioUri, path)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        CrashLogManager.logException("MusicDownloader", "外部打开音频复制缓存失败: $sourceUri", e)
        null
    }
}

// 按整数百分比去重回调，null 映射为独立档位，避免按块读取时高频刷新界面
internal fun percentProgressReporter(onProgress: (Float?) -> Unit): (Float?) -> Unit {
    var lastPercent = Int.MIN_VALUE
    return { progress ->
        val percent = progress?.let { (it * 100).toInt() } ?: -1
        if (percent != lastPercent) {
            lastPercent = percent
            onProgress(progress)
        }
    }
}

/**
 * 复制流并按累计字节上报整体进度；totalBytes ≤ 0 表示总量未知，回调传入 null。
 * offsetBytes 供分阶段复制把本段字节接到整体进度上。
 */
fun copyWithProgress(
    input: InputStream,
    output: OutputStream,
    offsetBytes: Long,
    totalBytes: Long,
    onProgress: (Float?) -> Unit,
): Long {
    val buffer = ByteArray(STREAM_BUFFER_SIZE)
    var copied = 0L
    while (true) {
        val read = input.read(buffer)
        if (read <= 0) break
        output.write(buffer, 0, read)
        copied += read
        val progress = if (totalBytes > 0L) {
            ((offsetBytes + copied).toFloat() / totalBytes).coerceIn(0f, 1f)
        } else {
            null
        }
        onProgress(progress)
    }
    return copied
}

// 源音频大小，供复制进度换算；读取不到时返回 -1
fun resolveAudioSize(context: Context, uri: Uri): Long {
    val queried = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val index = cursor.getColumnIndex(OpenableColumns.SIZE)
            if (index < 0 || cursor.isNull(index)) null else cursor.getLong(index)
        }
    }.getOrNull()
    if (queried != null && queried > 0L) return queried
    // file 协议不经 ContentProvider，退回文件长度
    if (uri.scheme == "file") {
        val length = runCatching { File(uri.path.orEmpty()).length() }.getOrNull()
        if (length != null && length > 0L) return length
    }
    return -1L
}

private val MIME_TO_AUDIO_EXTENSION = mapOf(
    "audio/mpeg" to "mp3",
    "audio/mp3" to "mp3",
    "audio/flac" to "flac",
    "audio/x-flac" to "flac",
    "audio/ogg" to "ogg",
    "audio/vorbis" to "ogg",
    "audio/mp4" to "m4a",
    "audio/x-m4a" to "m4a",
    "audio/wav" to "wav",
    "audio/x-wav" to "wav",
    "audio/wave" to "wav",
    "audio/aiff" to "aiff",
    "audio/x-aiff" to "aiff",
    "audio/aac" to "aac",
    "audio/opus" to "opus",
)

// 扩展名优先取显示名与路径段，其次按 MIME 推断；都识别不了按在线缓存口径记 mp3
fun audioExtensionOf(displayName: String?, mimeType: String?, pathSegment: String?): String {
    listOfNotNull(displayName, pathSegment).forEach { name ->
        val extension = name.substringAfterLast('/').substringAfterLast('.', "").lowercase()
        if (extension in AUDIO_EXTENSIONS) return extension
    }
    mimeType?.lowercase()?.let { type -> MIME_TO_AUDIO_EXTENSION[type]?.let { return it } }
    return "mp3"
}

fun resolveAudioExtension(context: Context, uri: Uri): String {
    val displayName = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull()
    val mimeType = runCatching { context.contentResolver.getType(uri) }.getOrNull()
    return audioExtensionOf(displayName, mimeType, uri.lastPathSegment)
}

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
    val codecName = container?.codecName
    if (codecName != null) return isLosslessFormatName(codecName)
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

suspend fun findExistingDownload(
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

suspend fun updateTrackAudioUri(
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
    this?.let { job ->
        try {
            withTimeoutOrNull(LYRIC_EMBED_WAIT_MS) { job.await() }
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            null
        }
    }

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

// 后台无损升级：立即占用升级位并返回，进度写入 playbackState.downloadProgress，失败累加 failureSeq 供播放页提示。
// 协程挂在播放状态作用域，弹窗关闭或页面销毁不中断下载与换源。
fun startLosslessUpgrade(
    playbackState: MusicPlaybackState,
    track: MusicTrack,
    candidate: NeteaseSongSearchResult,
): Boolean {
    if (!track.isLocalAudioSource) return false
    if (!playbackState.downloadProgress.tryStartLosslessUpgrade(track.id)) return false
    playbackState.playbackScope.launch(Dispatchers.IO) {
        var reportFailure = false
        try {
            val success = upgradeTrackToLossless(playbackState.appContext, playbackState, track, candidate) { progress ->
                playbackState.downloadProgress.updateLosslessUpgradeProgress(track.id, progress)
            }
            if (success) {
                withContext(Dispatchers.Main) {
                    playbackState.losslessUpgradeCandidates = emptyList()
                }
            } else {
                reportFailure = true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            CrashLogManager.logException("MusicDownloader", "无损升级异常: 歌曲=${track.title}", e)
            reportFailure = true
        } finally {
            playbackState.downloadProgress.finishLosslessUpgrade(track.id, reportFailure)
        }
    }
    return true
}

// 升级无损：下载→改索引→写标签→续播→删旧文件
suspend fun upgradeTrackToLossless(
    context: Context,
    playbackState: MusicPlaybackState,
    track: MusicTrack,
    candidate: NeteaseSongSearchResult,
    onProgress: (Float?) -> Unit = {},
): Boolean {
    if (!track.isLocalAudioSource) return false
    // 先 Hi-Res 后普通无损，按下载验证结果回退
    var newUri: String? = null
    for (tier in LOSSLESS_TIERS) {
        val candidateUrl = resolvePlayUrlByQuality(playbackState.proxySourceStore, candidate, tier) ?: continue
        newUri = downloadLosslessToDownloads(context, candidate, candidateUrl, onProgress)
        if (newUri != null) break
    }
    val downloadedUri = newUri ?: return false
    // 承接旧缩略图与背景色到新 URI，避免闪占位符
    remapCoverCaches(context, track.audioUri, downloadedUri)
    playbackState.backgroundColors.remapUri(track.audioUri, downloadedUri)
    val newPath = queryMediaPath(context, downloadedUri.toUri()).orEmpty()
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
        val target = updatedTrack ?: track.copy(audioUri = downloadedUri, path = newPath)
        // 换源前作废旧源格式缓存；当前曲旧链路读数一并清掉，待新源打开后重填
        playbackState.onTrackSourceReplaced(target)
        // 续播进度在换源当下读取，避免写标签或切歌期间位置过期；切歌/换源途中切歌只替换非当前预加载项
        swapUpgradedTrackSource(
            playlistIndex = upgradedIndex,
            trackId = track.id,
            currentTrackId = playbackState.nativeEngine?.currentMediaId
                ?.let { playbackState.trackForMediaId(it)?.id },
            currentPositionMs = { playbackState.nativeEngine?.currentPositionMs() ?: 0L },
            swapCurrent = { index, positionMs -> swapCurrentSourceToUri(playbackState, index, positionMs) },
            replaceQueued = { replaceLoadedTrackSource(playbackState, target) },
        )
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
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (e: Exception) {
        CrashLogManager.logException("MusicDownloader", "内嵌无损升级元数据失败: 歌曲=${candidate.title}", e)
    }
}

// 下载无损到公共目录；试听或失败返回 null
private suspend fun downloadLosslessToDownloads(
    context: Context,
    result: NeteaseSongSearchResult,
    url: String,
    onProgress: (Float?) -> Unit = {},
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
        var contentLength = -1L
        var totalWork = -1L
        val reportProgress = percentProgressReporter(onProgress)
        try {
            val request = Request.Builder().url(url).build()
            MusicHttpClient.client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                // 下载与落盘两段等量计权，服务器未给长度时进度为 null
                contentLength = resp.body.contentLength()
                totalWork = if (contentLength > 0L) contentLength * 2 else -1L
                resp.body.byteStream().use { input ->
                    tempFile.outputStream().use { output ->
                        copyWithProgress(input, output, offsetBytes = 0L, totalBytes = totalWork, onProgress = reportProgress)
                    }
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
                    tempFile.inputStream().use { input ->
                        copyWithProgress(
                            input,
                            os,
                            offsetBytes = if (totalWork > 0L) contentLength else 0L,
                            totalBytes = totalWork,
                            onProgress = reportProgress,
                        )
                    }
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
