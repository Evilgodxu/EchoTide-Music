package com.yichao.evilgodxu.core.ui.plugin

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.Typeface
import com.yichao.evilgodxu.core.model.LyricLine
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.model.uiplugin.EtuiArchive
import com.yichao.evilgodxu.core.model.uiplugin.UiLyricsSnapshot
import com.yichao.evilgodxu.core.model.uiplugin.UiPluginDocument
import com.yichao.evilgodxu.core.model.uiplugin.formatDurationMs
import com.yichao.evilgodxu.core.ui.CoverVisuals
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File

internal class UiSnapshotBridge(
    scopeValues: Map<String, Map<String, Any?>>,
    lyricSnapshot: UiLyricsSnapshot,
    private val tracks: List<MusicTrack>,
    private val positionMs: Long,
) : UiHostBridge {
    private val flows = scopeValues.mapValues { MutableStateFlow(it.value) }
    override val scopes: Map<String, Flow<Map<String, Any?>>> = flows
    override val capabilities: Set<String> = setOf(
        "player", "search", "lyrics", "playlists", "library", "queue", "timer", "device", "fontPackage",
    )
    override val lyrics = MutableStateFlow(lyricSnapshot)
    override val positionMsProvider: () -> Long = { positionMs }
    override val lyricPositionMsProvider: () -> Long = { positionMs }

    override fun findTrack(trackId: Long): MusicTrack? = tracks.firstOrNull { it.id == trackId }

    override suspend fun execute(action: String, params: Map<String, Any?>): String? = null
}

internal object UiSnapshotDefaults {
    const val DEFAULT_POSITION_MS = 75_000L

    private val trackSpecs = listOf(
        TrackTriple("月光边境", "陈初久", "夜行手记", 245_000L),
        TrackTriple("忘记时间", "林晚", "慢速降落", 192_000L),
        TrackTriple("山海来信", "北屿合唱团", "春日邮差", 268_000L),
        TrackTriple("城市的雾", "许青", "城市回声", 214_000L),
        TrackTriple("长街灯火", "苏野", "长街灯火 EP", 233_000L),
    )

    private data class TrackTriple(val title: String, val artist: String, val album: String, val duration: Long)

    fun tracks(): List<MusicTrack> = trackSpecs.mapIndexed { i, t ->
        MusicTrack(
            id = (i + 1).toLong(), path = "sample_${i + 1}.flac", audioUri = "file:///sample_${i + 1}.flac",
            title = t.title, artist = t.artist, duration = t.duration, albumId = (i % 3 + 1).toLong(), albumName = t.album,
        )
    }

    private fun trackMap(t: MusicTrack, index: Int): Map<String, Any?> = mapOf(
        "id" to t.id, "trackId" to t.id, "key" to t.id, "num" to (index + 1),
        "title" to t.title, "artist" to t.artist, "album" to t.albumName,
        "durationMs" to t.duration, "duration" to formatDurationMs(t.duration.toDouble()),
        "durationText" to formatDurationMs(t.duration.toDouble()), "isFavorite" to (index % 2 == 0),
        "coverTrackId" to t.id, "coverUrl" to "",
    )

    fun lyricLines(): List<LyricLine> {
        val texts = listOf(
            "城市的灯光落在车窗" to "City lights fall on the window",
            "风把未说完的话吹散" to "The wind scatters the unfinished words",
            "这一句是正在唱的歌词" to "This is the current lyric line",
            "下一行还没到来之前" to "Before the next line arrives",
            "时间像纸上的墨慢慢干" to "Time dries slowly like ink on paper",
            "我们沿着海堤一直走" to "We keep walking along the sea wall",
            "远处传来旧电台的歌" to "An old radio sings in the distance",
            "夜色把喧闹都收进盒里" to "Night folds all the noise away",
        )
        return texts.mapIndexed { i, (text, tr) -> LyricLine(timeMs = i * 30_000L, text = text, translation = tr) }
    }

    fun defaultScopes(positionMs: Long = DEFAULT_POSITION_MS): Map<String, Map<String, Any?>> {
        val ts = tracks()
        val trackMaps = ts.mapIndexed { i, t -> trackMap(t, i) }
        val current = trackMaps[1]
        val playlists = listOf(
            mapOf<String, Any?>("id" to 101L, "playlistId" to 101L, "key" to "custom:101", "sourceKey" to "custom:101", "name" to "夜行通勤", "coverTrackId" to ts.first().id, "trackCount" to 24, "trackIds" to ts.map { it.id }, "isCustom" to true, "isSmart" to false),
            mapOf<String, Any?>("id" to 102L, "playlistId" to 102L, "key" to "custom:102", "sourceKey" to "custom:102", "name" to "安静写字时听", "coverTrackId" to ts[1].id, "trackCount" to 13, "trackIds" to ts.map { it.id }, "isCustom" to true, "isSmart" to false),
            mapOf<String, Any?>("id" to 103L, "playlistId" to 103L, "key" to "custom:103", "sourceKey" to "custom:103", "name" to "出差路上的 FLAC", "coverTrackId" to ts[2].id, "trackCount" to 41, "trackIds" to ts.map { it.id }, "isCustom" to true, "isSmart" to false),
        )
        val albums = listOf(
            mapOf<String, Any?>("id" to 1L, "albumId" to 1L, "key" to "album:1", "sourceKey" to "local", "name" to "夜行手记", "artist" to "陈初久", "trackCount" to 10),
            mapOf<String, Any?>("id" to 2L, "albumId" to 2L, "key" to "album:2", "sourceKey" to "local", "name" to "慢速降落", "artist" to "林晚", "trackCount" to 8),
            mapOf<String, Any?>("id" to 3L, "albumId" to 3L, "key" to "album:3", "sourceKey" to "local", "name" to "春日邮差", "artist" to "北屿合唱团", "trackCount" to 12),
        )
        return mapOf<String, Map<String, Any?>>(
            "player" to mapOf<String, Any?>(
                "currentTrackId" to current["id"], "trackId" to current["id"], "title" to current["title"]!!,
                "artist" to current["artist"]!!, "album" to current["album"]!!,
                "subtitle" to "${current["artist"]} · ${current["album"]}", "sourceTitle" to "夜行通勤",
                "albumId" to current["album"], "durationMs" to 192_000L, "durationText" to "3:12",
                "isPlaying" to false, "isPrepared" to true, "hasTrack" to true, "playMode" to "RepeatAll",
                "playModeLabel" to "列表循环", "isFavorite" to true, "formatLabel" to "FLAC 16bit 44.1kHz",
                "outputSpecLabel" to "PCM 24bit 44.1kHz",
                "qualityTag" to "FLAC", "sampleRateLabel" to "44.1 kHz", "outputRateLabel" to "44.1 kHz",
                "bitDepthLabel" to "16 bit", "channelsLabel" to "立体声 (2.0)", "bitrateLabel" to "962 kbps",
                "sampleRouteLabel" to "原生采样率直通", "errorMsg" to "",
            ),
            "lyrics" to mapOf<String, Any?>(
                "trackId" to 2L, "currentIndex" to 2, "index" to 2, "count" to 8,
                "currentText" to "这一句是正在唱的歌词", "translation" to "",
                "isPlaying" to false, "loading" to false, "failed" to false,
                "hasTranslation" to true, "showTranslation" to true,
            ),
            "timer" to mapOf<String, Any?>(
                "active" to false, "minutes" to 30, "remainingMinutes" to 0, "statusText" to "未开启",
                "remainingText" to "未开启", "customMinutes" to 45, "customMinutesLabel" to "45 分钟",
                "presets" to listOf(10, 20, 30, 60, 90).map { m -> mapOf("minutes" to m, "value" to m, "name" to "$m 分钟", "label" to "$m 分钟") },
            ),
            "device" to mapOf<String, Any?>(
                "clock" to "12:00", "batteryText" to "92%", "batteryPercent" to 92,
                "batteryCharging" to true, "batteryFull" to false, "batteryLow" to false, "batteryStatusLabel" to "充电中",
                "outputLabel" to "本机扬声器", "outputModeLabel" to "标准模式", "outputName" to "本机扬声器",
            ),
            "theme" to mapOf<String, Any?>(
                "trueScreenEnabled" to true, "trueScreenStatus" to "已开启",
            ),
            "window" to mapOf<String, Any?>(
                "widthDp" to 393, "heightDp" to 873, "isLandscape" to false, "isWide" to false,
            ),
            "library" to mapOf<String, Any?>(
                "trackCount" to 1286, "albumCount" to 92, "artistCount" to 147, "favoriteCount" to 64,
                "recentCount" to 120, "playlistCount" to playlists.size, "albums" to albums, "customPlaylists" to playlists,
            ),
            "queue" to mapOf<String, Any?>(
                "tracks" to trackMaps, "count" to trackMaps.size, "currentIndex" to 1, "currentTrackId" to 2L,
                "sourceName" to "夜行通勤", "playNextTracks" to emptyList<Map<String, Any?>>(), "hasPlayNext" to false,
            ),
            "picker" to mapOf<String, Any?>(
                "playlistId" to 101L, "playlistName" to "夜行通勤",
                "tracks" to trackMaps.mapIndexed { i, m -> m + ("inPlaylist" to (i % 2 == 0)) }, "count" to trackMaps.size,
            ),
            "search" to mapOf<String, Any?>(
                "query" to "", "results" to emptyList<Map<String, Any?>>(), "resultCount" to 0, "showResults" to false,
                "hasHistory" to false, "history" to emptyList<Any?>(), "isSearching" to false, "hasMoreResults" to false,
                "qualityOpen" to false, "qualityBusy" to false, "qualityError" to "", "qualityTitle" to "音质",
                "qualityOptions" to emptyList<Map<String, Any?>>(), "source" to "wy", "sourceKey" to "wy", "sourceLabel" to "网易云",
                "sources" to listOf(
                    mapOf("key" to "wy", "value" to "wy", "name" to "网易云", "detail" to "内置平台", "isCustom" to false),
                    mapOf("key" to "qq", "value" to "qq", "name" to "QQ 音乐", "detail" to "内置平台", "isCustom" to false),
                    mapOf("key" to "kg", "value" to "kg", "name" to "酷狗", "detail" to "内置平台", "isCustom" to false),
                    mapOf("key" to "kw", "value" to "kw", "name" to "酷我", "detail" to "内置平台", "isCustom" to false),
                    mapOf("key" to "cc", "value" to "cc", "name" to "歌词猫", "detail" to "自定义音源", "isCustom" to true),
                ),
            ),
            "sourceTracks" to mapOf<String, Any?>(
                "playlistId" to 101L, "title" to "夜行通勤", "query" to "", "sortKey" to "default",
                "sortLabel" to "默认顺序", "sortDirectionText" to "↑", "sourceKey" to "custom:101", "tab" to "songs", "isCustom" to true,
                "coverTrackId" to 1L, "trackCount" to trackMaps.size, "visibleTrackCount" to trackMaps.size,
                "sortOptions" to listOf("default" to "默认顺序", "title" to "标题", "artist" to "歌手", "album" to "专辑", "duration" to "时长")
                    .map { (key, name) -> mapOf("key" to key, "value" to key, "name" to name, "selected" to (key == "default")) },
                "visibleGroups" to emptyList<Map<String, Any?>>(), "visibleTracks" to trackMaps,
            ),
            "capabilities" to mapOf<String, Any?>(
                "onlinePlaylistSquare" to false, "onlineAccount" to false, "localPlaylists" to true, "engineVersion" to 1,
            ),
        )
    }

    fun mergeScopes(
        base: Map<String, Map<String, Any?>>,
        overrides: Map<String, Map<String, Any?>>,
    ): Map<String, Map<String, Any?>> {
        val out = HashMap(base.mapValues { it.value.toMap() })
        overrides.forEach { (scope, values) -> out[scope] = out[scope].orEmpty() + values }
        return out
    }

    fun lyricSnapshot(): UiLyricsSnapshot = UiLyricsSnapshot(trackId = 2L, lines = lyricLines(), isPlaying = false)

    fun coverBitmap(seed: Int = 0): Bitmap {
        val bmp = Bitmap.createBitmap(600, 600, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val palettes = listOf(
            Triple(0xFF344452.toInt(), 0xFFE3C29A.toInt(), 0xFF1D2730.toInt()),
            Triple(0xFF5C4B3E.toInt(), 0xFFE8D7BC.toInt(), 0xFF2D2420.toInt()),
            Triple(0xFF3C5A56.toInt(), 0xFFD9E2D0.toInt(), 0xFF1F322F.toInt()),
        )
        val (bg, accent, deep) = palettes[seed.mod(palettes.size)]
        c.drawColor(bg)
        c.drawCircle(300f, 260f, 172f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent })
        c.drawRect(0f, 440f, 600f, 600f, Paint().apply { color = deep })
        return bmp
    }

    fun coverVisuals(bitmap: Bitmap): CoverVisuals = CoverVisuals(
        revisionProvider = { 0 },
        restoredColorProvider = { null },
        metadataRequester = {},
        cachedThumbnailProvider = { _, _ -> bitmap },
        currentCoverPeeker = { bitmap },
        currentCoverLoader = { bitmap },
        thumbnailLoader = { _, _ -> bitmap },
        largeCoverPeeker = { bitmap },
        largeCoverLoader = { bitmap },
        sharedColorProvider = { null },
        coverColorDeriver = { null },
        remoteCoverPeeker = { _, _ -> null },
        remoteCoverLoader = { _, _ -> null },
    )

    fun fontFamilies(document: UiPluginDocument, archive: EtuiArchive?, fontDir: File): Map<String, FontFamily> {
        val result = mutableMapOf<String, FontFamily>("serif" to FontFamily.Serif, "default" to FontFamily.Serif)
        if (archive != null) {
            val entryMap = archive.entryMap()
            document.fonts.forEach { (key, spec) ->
                val entry = spec.faces.firstOrNull()?.asset?.let { entryMap[it] }
                if (entry != null && entry.bytes.isNotEmpty()) {
                    val loadedFont = try {
                        fontDir.mkdirs()
                        val file = File(fontDir, "${key}-${entry.path.substringAfterLast('/')}").apply { writeBytes(entry.bytes) }
                        FontFamily(Typeface(android.graphics.Typeface.createFromFile(file)))
                    } catch (_: Exception) { null }
                    if (loadedFont != null) result[key] = loadedFont
                }
            }
        }
        return result
    }
}
