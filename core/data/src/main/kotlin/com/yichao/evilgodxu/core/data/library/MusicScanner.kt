package com.yichao.evilgodxu.core.data.library

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.core.net.toUri
import com.yichao.evilgodxu.core.audio.container.ContainerFormat
import com.yichao.evilgodxu.core.audio.container.ContainerHeaderParser
import com.yichao.evilgodxu.core.audio.pipeline.hasPlayableAudioTrack
import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.common.R as CommonR
import com.yichao.evilgodxu.core.data.R
import com.yichao.evilgodxu.core.data.api.stableIdFromString
import com.yichao.evilgodxu.core.data.metadata.EmbeddedTagBackfill
import com.yichao.evilgodxu.core.data.metadata.MusicEmbeddedTagReader
import com.yichao.evilgodxu.core.data.settings.isScanVideosEnabled
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.permission.mediaAudioPermission
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// 本地音乐扫描器，无共享状态；封面按需取，不在扫描期产出
object MusicScanner {

    suspend fun fromUri(context: Context, uri: Uri): MusicTrack? = withContext(Dispatchers.IO) {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val unknownArtist = context.getString(CommonR.string.music_scanner_unknown_artist)
            val segment = uri.lastPathSegment.orEmpty()
            var title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.takeIf { it.isNotBlank() } ?: segment.ifBlank { context.getString(R.string.music_scanner_external_music) }
            var artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?.takeIf { it.isNotBlank() } ?: unknownArtist
            // 平台读不到标签时改读文件内嵌标签
            if (EmbeddedTagBackfill.isPlatformTagMissing(title, artist, segment.substringBeforeLast('.'), unknownArtist)) {
                MusicEmbeddedTagReader.read(context, "", uri.toString())?.let { embedded ->
                    title = embedded.title?.takeIf { it.isNotBlank() } ?: title
                    artist = embedded.artist?.takeIf { it.isNotBlank() } ?: artist
                }
            }
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            MusicTrack(
                id = stableFileTrackId(uri.toString()),
                path = "",
                audioUri = uri.toString(),
                title = title,
                artist = artist,
                duration = duration,
                albumId = 0L,
            )
        } catch (e: Exception) {
            CrashLogManager.logException("MusicScanner", "读取外部音频元数据失败", e)
            null
        } finally {
            try {
                retriever.release()
            } catch (e: Exception) {
                CrashLogManager.logException("MusicScanner", "释放元数据读取器失败", e)
            }
        }
    }

    // 系统音频直查 MediaStore.Audio；AIFF/APE 等平台不支持的格式走 Files 扩展名快路径；
    // 视频仅在开关开启时从 MediaStore.Video 读取，三条路径都只依赖媒体库元数据
    suspend fun scan(context: Context): List<MusicTrack> = withContext(Dispatchers.IO) {
        val contentResolver = context.contentResolver
        val unknownArtist = context.getString(CommonR.string.music_scanner_unknown_artist)
        val unknownSong = context.getString(R.string.music_scanner_unknown_song)
        val tracks = ArrayList<MusicTrack>()
        val seenPaths = HashSet<String>()
        var rawRows = 0
        var droppedByPath = 0
        var droppedByExtension = 0
        var unsupportedCount = 0
        var videoCount = 0
        var queryFailed = false
        try {
            val projection = arrayOf(
                MediaStore.Audio.Media._ID,
                MediaStore.Audio.Media.TITLE,
                MediaStore.Audio.Media.ARTIST,
                MediaStore.Audio.Media.DATA,
                MediaStore.Audio.Media.DURATION,
                MediaStore.Audio.Media.ALBUM_ID,
                MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.DATE_MODIFIED,
                MediaStore.Audio.Media.IS_MUSIC,
                MediaStore.MediaColumns.MIME_TYPE,
            )
            contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                SYSTEM_AUDIO_SELECTION,
                null,
                "${MediaStore.Audio.Media.TITLE} ASC"
            )?.use { cursor ->
                rawRows = cursor.count
                val idIdx = cursor.getColumnIndex(MediaStore.Audio.Media._ID)
                val titleIdx = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE)
                val artistIdx = cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                val dataIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                val durationIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
                val albumIdIdx = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
                val albumNameIdx = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM)
                val modifiedIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
                val mimeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                if (idIdx < 0 || titleIdx < 0) return@use
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idIdx)
                    val path = if (dataIdx >= 0) cursor.getString(dataIdx).orEmpty() else ""
                    if (isNonMusicPath(path)) {
                        droppedByPath++
                        continue
                    }
                    // 视频容器只接受明确的音频 MIME，避免把视频音轨当系统音频
                    val mimeType = if (mimeIdx >= 0) cursor.getString(mimeIdx) else null
                    if (!isSystemAudioFile(path, mimeType)) {
                        droppedByExtension++
                        continue
                    }
                    val audioUri = ContentUris.withAppendedId(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                        id
                    )
                    val fileName = path.substringAfterLast('/').substringBeforeLast('.')
                    val title = cursor.getString(titleIdx)?.takeIf { it.isNotBlank() }
                        ?: fileName.ifBlank { unknownSong }
                    val artist = if (artistIdx >= 0) {
                        cursor.getString(artistIdx)?.takeIf { it.isNotBlank() } ?: unknownArtist
                    } else unknownArtist
                    val duration = if (durationIdx >= 0) cursor.getLong(durationIdx) else 0L
                    val albumId = if (albumIdIdx >= 0) cursor.getLong(albumIdIdx) else 0L
                    val albumName = if (albumNameIdx >= 0) cursor.getString(albumNameIdx).orEmpty() else ""
                    // DATE_MODIFIED 为秒，转毫秒供排序
                    val modifiedMs = if (modifiedIdx >= 0) cursor.getLong(modifiedIdx) * 1000L else 0L
                    if (seenPaths.add(path)) {
                        tracks.add(
                            MusicTrack(
                                id = id,
                                path = path,
                                audioUri = audioUri.toString(),
                                title = title,
                                artist = artist,
                                duration = duration,
                                albumId = albumId,
                                albumName = albumName,
                                fileModifiedMs = modifiedMs,
                            )
                        )
                    }
                }
            }
        } catch (e: Exception) {
            queryFailed = true
            CrashLogManager.logException("MusicScanner", "扫描本地音乐失败", e)
        }
        if (!queryFailed) {
            val unsupportedRows = queryUnsupportedRows(contentResolver)
            val unsupportedTracks = buildUnsupportedTracks(unsupportedRows, unknownArtist, unknownSong)
            unsupportedTracks.forEach { track ->
                if (seenPaths.add(track.path)) {
                    tracks.add(track)
                    unsupportedCount++
                }
            }
            if (context.isScanVideosEnabled()) {
                val videoTracks = queryVideoTracks(context, unknownArtist, unknownSong)
                videoTracks.forEach { track ->
                    if (seenPaths.add(track.path)) {
                        tracks.add(track)
                        videoCount++
                    }
                }
            }
        }
        // 仅查询未失败时记录，避免重复
        if (!queryFailed && tracks.isEmpty()) {
            CrashLogManager.logException(
                "MusicScanner",
                "本地曲库扫描结果为空：设备 ${Build.MANUFACTURER} ${Build.MODEL}（API ${Build.VERSION.SDK_INT}）" +
                    "，音乐访问${if (isAudioReadGranted(context)) "已授予" else "未授予"}" +
                    "，库内音频 ${countAudioRows(context)} 首，符合口径 $rawRows 首" +
                    "，路径剔除 $droppedByPath 首，扩展名剔除 $droppedByExtension 首" +
                    "，未支持格式 $unsupportedCount 首，视频 $videoCount 首",
            )
        }
        tracks
    }

    /**
     * 曲库签名：系统音频计数 + MediaStore 代次 + 视频扫描开关
     * 未支持格式增删会推动 MediaStore 代次变化；计数须与 scan 系统音频口径一致
     */
    suspend fun signature(context: Context): String? = withContext(Dispatchers.IO) {
        runCatching {
            val count = context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DATA, MediaStore.MediaColumns.MIME_TYPE),
                SYSTEM_AUDIO_SELECTION,
                null,
                null,
            )?.use { cursor ->
                val dataIdx = cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                val mimeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)
                var accepted = 0
                while (cursor.moveToNext()) {
                    val path = if (dataIdx >= 0) cursor.getString(dataIdx).orEmpty() else ""
                    val mimeType = if (mimeIdx >= 0) cursor.getString(mimeIdx) else null
                    if (isSystemAudioFile(path, mimeType)) accepted++
                }
                accepted
            } ?: return@runCatching null
            // 所有外部卷代次之和，含 SD 卡
            val generation = MediaStore.getExternalVolumeNames(context)
                .sumOf { volume -> MediaStore.getGeneration(context, volume) }
            val scanVideos = context.isScanVideosEnabled()
            // 末尾口径版本随扫描筛选规则调整递增，促使旧缓存补扫清理
            "$count:$generation:${if (scanVideos) 1 else 0}:2"
        }.getOrNull()
    }
}

// Android 系统媒体能索引的音频格式；视频容器须结合 MIME 再判定
private val SYSTEM_AUDIO_EXTENSIONS = setOf(
    "mp3", "mpeg", "flac", "wav", "wave",
    "m4a", "m4b", "mp4", "aac", "3gp",
    "ogg", "oga", "opus", "mka", "webm", "amr",
)

// 平台不支持的格式改走 MediaStore.Files 快路径，避免递归遍历共享存储
private val UNSUPPORTED_AUDIO_EXTENSIONS = setOf("aif", "aiff", "aifc", "alac", "ape")

// 应用容器层能解出音轨的视频容器；开关开启时才纳入
private val SUPPORTED_VIDEO_EXTENSIONS = setOf("mp4", "m4v", "mov", "3gp", "3g2", "webm", "mkv")

// 与原扫描口径一致；平台不支持的格式不再混入 Audio 查询
private val SYSTEM_AUDIO_SELECTION =
    "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} >= 30000"

private val UNSUPPORTED_AUDIO_SELECTION = UNSUPPORTED_AUDIO_EXTENSIONS.sorted()
    .joinToString(" OR ", "(", ")") { extension ->
        "${MediaStore.MediaColumns.DATA} LIKE '%.$extension'"
    }

fun isSystemAudioFile(path: String, mimeType: String?): Boolean {
    if (isNonMusicPath(path)) return false
    val extension = extensionOf(path)
    if (extension !in SYSTEM_AUDIO_EXTENSIONS) return false
    if (extension in SUPPORTED_VIDEO_EXTENSIONS) {
        return mimeType?.startsWith("audio/", ignoreCase = true) == true
    }
    return true
}

fun isUnsupportedAudioFile(path: String): Boolean =
    !isNonMusicPath(path) && extensionOf(path) in UNSUPPORTED_AUDIO_EXTENSIONS

fun isSupportedVideoFile(path: String): Boolean =
    !isNonMusicPath(path) && extensionOf(path) in SUPPORTED_VIDEO_EXTENSIONS

// 先取路径末段再取扩展名，避免目录名误判
private fun extensionOf(path: String): String =
    path.substringAfterLast('/').substringAfterLast('.', "").lowercase()

private data class ScanFileRow(
    val path: String,
    val displayName: String,
    val size: Long,
    val modifiedMs: Long,
)

// Files 表只按扩展名取待补时长的行，不触发全盘目录遍历
private fun queryUnsupportedRows(contentResolver: ContentResolver): List<ScanFileRow> {
    val rows = ArrayList<ScanFileRow>()
    val projection = arrayOf(
        MediaStore.MediaColumns.DATA,
        MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.SIZE,
        MediaStore.MediaColumns.DATE_MODIFIED,
        MediaStore.MediaColumns.IS_PENDING,
    )
    runCatching {
        contentResolver.query(
            MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL),
            projection,
            UNSUPPORTED_AUDIO_SELECTION,
            null,
            null,
        )
    }.onFailure {
        CrashLogManager.logException("MusicScanner", "查询未支持音频失败", it)
    }.getOrNull()?.use { cursor ->
        val dataIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
        if (dataIdx < 0) return@use
        val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
        val sizeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
        val modifiedIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
        val pendingIdx = cursor.getColumnIndex(MediaStore.MediaColumns.IS_PENDING)
        while (cursor.moveToNext()) {
            if (pendingIdx >= 0 && cursor.getInt(pendingIdx) != 0) continue
            val path = cursor.getString(dataIdx).orEmpty()
            if (path.isBlank() || !isUnsupportedAudioFile(path)) continue
            val size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L
            if (size <= 0L) continue
            val displayName = (if (nameIdx >= 0) cursor.getString(nameIdx) else null)
                ?.takeIf { it.isNotBlank() } ?: path.substringAfterLast('/')
            val modifiedMs = if (modifiedIdx >= 0) cursor.getLong(modifiedIdx) * 1000L else 0L
            rows.add(ScanFileRow(path, displayName, size, modifiedMs))
        }
    }
    return rows
}

// 仅按定长文件头补时长，按固定线程池并发读，避免逐首启动 MediaMetadataRetriever
private fun buildUnsupportedTracks(
    rows: List<ScanFileRow>,
    unknownArtist: String,
    unknownSong: String,
): List<MusicTrack> {
    if (rows.isEmpty()) return emptyList()
    val workers = minOf(HEADER_READ_THREADS, Runtime.getRuntime().availableProcessors().coerceAtLeast(1), rows.size)
    if (workers <= 1) {
        return rows.mapNotNull { buildUnsupportedTrack(it, unknownArtist, unknownSong) }
    }
    val results = arrayOfNulls<MusicTrack>(rows.size)
    val nextIndex = AtomicInteger(0)
    val executor = Executors.newFixedThreadPool(workers) { task ->
        Thread(task, "music-scan-header").apply { isDaemon = true }
    }
    try {
        val tasks = List(workers) {
            Callable {
                while (true) {
                    val index = nextIndex.getAndIncrement()
                    if (index >= rows.size) break
                    results[index] = buildUnsupportedTrack(rows[index], unknownArtist, unknownSong)
                }
            }
        }
        executor.invokeAll(tasks)
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
    } finally {
        executor.shutdownNow()
    }
    return results.filterNotNull()
}

private fun buildUnsupportedTrack(
    row: ScanFileRow,
    unknownArtist: String,
    unknownSong: String,
): MusicTrack? = runCatching {
    val file = File(row.path)
    val uri = Uri.fromFile(file).toString()
    val title = row.displayName.substringBeforeLast('.', "").ifBlank { unknownSong }
    MusicTrack(
        id = stableFileTrackId(uri),
        path = row.path,
        audioUri = uri,
        title = title,
        artist = unknownArtist,
        duration = readHeaderDurationMs(row.path, row.size),
        albumId = 0L,
        fileModifiedMs = row.modifiedMs,
    )
}.getOrNull()

// 只读文件头，读不到就保持未知时长
fun readHeaderDurationMs(path: String, fileSize: Long = 0L): Long = runCatching {
    val size = fileSize.takeIf { it > 0L } ?: File(path).length()
    if (size < 12L) return@runCatching 0L
    RandomAccessFile(path, "r").use { file ->
        val headSize = minOf(size, HEADER_PEEK_BYTES.toLong()).toInt()
        val head = ByteArray(headSize)
        val read = readFully(file, head)
        if (read < 12) return@use 0L
        val headBytes = if (read == headSize) head else head.copyOf(read)
        // ID3v2 标签可能把 APE 魔数顶出首窗，按标签长度直接跳到正文
        val id3Size = ContainerHeaderParser.id3v2TagSize(headBytes)
        val format = if (id3Size > 0) {
            readTaggedHeader(file, size, id3Size.toLong())
        } else {
            ContainerHeaderParser.parse(headBytes, 0L, size)
        }
        (format?.durationUs ?: 0L) / 1000L
    }
}.getOrDefault(0L)

private fun readTaggedHeader(file: RandomAccessFile, size: Long, offset: Long): ContainerFormat? {
    if (offset >= size) return null
    val bodySize = (size - offset).coerceAtMost(HEADER_PEEK_BYTES.toLong()).toInt()
    if (bodySize < 12) return null
    val body = ByteArray(bodySize)
    file.seek(offset)
    val read = readFully(file, body)
    if (read < 12) return null
    val bytes = if (read == bodySize) body else body.copyOf(read)
    return ContainerHeaderParser.parse(bytes, offset, size)
}

private fun readFully(file: RandomAccessFile, buffer: ByteArray): Int {
    var read = 0
    while (read < buffer.size) {
        val step = file.read(buffer, read, buffer.size - read)
        if (step <= 0) break
        read += step
    }
    return read
}

// 视频读 MediaStore.Video 元数据，入库前探测容器确认存在可播音轨，避免无音轨视频混入曲库
private fun queryVideoTracks(
    context: Context,
    unknownArtist: String,
    unknownSong: String,
): List<MusicTrack> {
    val contentResolver = context.contentResolver
    val tracks = ArrayList<MusicTrack>()
    val projection = arrayOf(
        MediaStore.Video.Media._ID,
        MediaStore.MediaColumns.TITLE,
        MediaStore.MediaColumns.DATA,
        MediaStore.MediaColumns.DURATION,
        MediaStore.MediaColumns.DATE_MODIFIED,
        MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.SIZE,
        MediaStore.MediaColumns.IS_PENDING,
    )
    runCatching {
        contentResolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            null,
        )
    }.onFailure {
        CrashLogManager.logException("MusicScanner", "查询视频音轨失败", it)
    }.getOrNull()?.use { cursor ->
        val idIdx = cursor.getColumnIndex(MediaStore.Video.Media._ID)
        val dataIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATA)
        if (idIdx < 0 || dataIdx < 0) return@use
        val titleIdx = cursor.getColumnIndex(MediaStore.MediaColumns.TITLE)
        val durationIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DURATION)
        val modifiedIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
        val nameIdx = cursor.getColumnIndex(MediaStore.MediaColumns.DISPLAY_NAME)
        val sizeIdx = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
        val pendingIdx = cursor.getColumnIndex(MediaStore.MediaColumns.IS_PENDING)
        while (cursor.moveToNext()) {
            if (pendingIdx >= 0 && cursor.getInt(pendingIdx) != 0) continue
            val path = cursor.getString(dataIdx).orEmpty()
            if (path.isBlank() || !isSupportedVideoFile(path)) continue
            val size = if (sizeIdx >= 0) cursor.getLong(sizeIdx) else 0L
            if (size <= 0L) continue
            val id = cursor.getLong(idIdx)
            val displayName = (if (nameIdx >= 0) cursor.getString(nameIdx) else null)
                ?.takeIf { it.isNotBlank() } ?: path.substringAfterLast('/')
            val mediaStoreTitle = (if (titleIdx >= 0) cursor.getString(titleIdx) else null)
                ?.takeIf { it.isNotBlank() }
                ?: displayName.substringBeforeLast('.', "").ifBlank { unknownSong }
            val duration = if (durationIdx >= 0) cursor.getLong(durationIdx) else 0L
            val modifiedMs = if (modifiedIdx >= 0) cursor.getLong(modifiedIdx) * 1000L else 0L
            val audioUri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
            val uriString = audioUri.toString()
            if (!hasPlayableAudioTrack(context, uriString)) continue
            // 视频优先用文件内嵌 MP4 标签，元数据编辑器写入后可稳定回读
            val embedded = MusicEmbeddedTagReader.read(context, path, uriString)
            val title = embedded?.title?.takeIf { it.isNotBlank() } ?: mediaStoreTitle
            val artist = embedded?.artist?.takeIf { it.isNotBlank() } ?: unknownArtist
            tracks.add(
                MusicTrack(
                    id = id,
                    path = path,
                    audioUri = uriString,
                    title = title,
                    artist = artist,
                    duration = duration,
                    albumId = 0L,
                    albumName = embedded?.album.orEmpty(),
                    fileModifiedMs = modifiedMs,
                )
            )
        }
    }
    return tracks
}

private fun stableFileTrackId(uri: String): Long {
    val hash = stableIdFromString(uri)
    val id = if (hash == Long.MIN_VALUE) Long.MAX_VALUE else -kotlin.math.abs(hash)
    return if (id == 0L) -1L else id
}

private const val HEADER_PEEK_BYTES = 4096
private const val HEADER_READ_THREADS = 8

// 命中即视为应用资源或解压包音频
private val NON_MUSIC_PATH_MARKERS = listOf(
    "/resource_packs/", // 游戏资源包
    "/apks/",           // APK 解压目录
)

private fun isNonMusicPath(path: String): Boolean =
    path.isNotBlank() && NON_MUSIC_PATH_MARKERS.any { marker -> path.contains(marker, ignoreCase = true) }

// 缺授权时返回空游标，需据此区分成因
private fun isAudioReadGranted(context: Context): Boolean =
    context.checkSelfPermission(mediaAudioPermission()) == PackageManager.PERMISSION_GRANTED

// 不带口径的条目数，用于区分空库成因
private fun countAudioRows(context: Context): Int = runCatching {
    context.contentResolver.query(
        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
        arrayOf(MediaStore.Audio.Media._ID),
        null,
        null,
        null,
    )?.use { it.count } ?: 0
}.getOrDefault(0)

// 解析真实文件路径，跨 URI 形态识别同一文件
fun resolveLocalPath(context: Context, audioUri: String): String? {
    if (audioUri.isBlank()) return null
    val uri = audioUri.toUri()
    if (uri.scheme == ContentResolver.SCHEME_FILE) return uri.path
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) return null
    if (uri.authority == "com.android.externalstorage.documents") {
        val documentId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull() ?: return null
        val separator = documentId.indexOf(':')
        if (separator < 0) return null
        val volume = documentId.substring(0, separator)
        val relPath = documentId.substring(separator + 1)
        if (relPath.isBlank()) return null
        val root = if (volume == "primary") {
            context.getExternalFilesDir(null)?.absolutePath?.substringBefore("/Android/data")
        } else {
            "/storage/$volume"
        } ?: return null
        return File(root, relPath).absolutePath
    }
    return runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(MediaStore.Audio.Media.DATA),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0).takeIf { it.isNotBlank() } else null
        }
    }.getOrNull()
}

// 归一化 URI 作兜底去重键
fun normalizedAudioUri(audioUri: String): String =
    audioUri.toUri()
        .normalizeScheme()
        .buildUpon()
        .clearQuery()
        .fragment(null)
        .build()
        .toString()

// 去重键：优先真实路径，无路径回退归一化 URI
fun trackIdentityKey(context: Context, track: MusicTrack): String {
    val realPath = track.path.takeIf { it.isNotBlank() }
        ?: resolveLocalPath(context, track.audioUri)
    return realPath?.let { File(it).absolutePath } ?: normalizedAudioUri(track.audioUri)
}
