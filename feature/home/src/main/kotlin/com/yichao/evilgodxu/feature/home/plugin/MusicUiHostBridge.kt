package com.yichao.evilgodxu.feature.home.plugin

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.yichao.evilgodxu.core.data.api.MusicQuality
import com.yichao.evilgodxu.core.data.metadata.MetadataEnricher
import com.yichao.evilgodxu.core.data.playback.queue.switchPlaylistSource
import com.yichao.evilgodxu.core.data.playback.queue.switchToPlaylistQueue
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.playback.state.playTrackAt
import com.yichao.evilgodxu.core.data.playback.state.seekToAndPlay
import com.yichao.evilgodxu.core.data.playback.state.togglePlayPause
import com.yichao.evilgodxu.core.data.playlist.AlbumOrderStore
import com.yichao.evilgodxu.core.data.playlist.ArtistOrderStore
import com.yichao.evilgodxu.core.data.playlist.FavoriteOrderStore
import com.yichao.evilgodxu.core.data.playlist.PlaylistSource
import com.yichao.evilgodxu.core.data.playlist.PlaylistStore
import com.yichao.evilgodxu.core.data.playlist.albumGroups
import com.yichao.evilgodxu.core.data.playlist.artistGroups
import com.yichao.evilgodxu.core.data.playlist.resolveSourceTracks
import com.yichao.evilgodxu.core.data.proxy.OnlinePlatformRegistry
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore
import com.yichao.evilgodxu.core.data.sharing.shareTrack
import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.core.model.OnlinePlatformOption
import com.yichao.evilgodxu.core.model.PlayMode
import com.yichao.evilgodxu.core.model.TrackSwitchKind
import com.yichao.evilgodxu.core.model.lyricIntroCountInStep
import com.yichao.evilgodxu.core.model.uiplugin.UiLyricsSnapshot
import com.yichao.evilgodxu.core.model.uiplugin.filterAndSortPaperTracks
import com.yichao.evilgodxu.core.model.uiplugin.paperQualityBadge
import com.yichao.evilgodxu.core.model.uiplugin.paperTrackSortLabel
import com.yichao.evilgodxu.core.model.uiplugin.formatDurationMs
import com.yichao.evilgodxu.core.ui.observeSnapshot
import com.yichao.evilgodxu.feature.home.R
import com.yichao.evilgodxu.core.ui.plugin.UiHostBridge
import com.yichao.evilgodxu.feature.home.component.search.OnlineSearchViewModel
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 生产宿主能力桥：只把宿主可观察快照映射为 Map，并把白名单动作转发给既有引擎/仓库。
 * 不包含任何官方可见 Composable，也不改变播放与歌单业务规则。
 */
internal class MusicUiHostBridge(
    private val appContext: Context,
    private val playbackState: MusicPlaybackState,
    private val playlistStore: PlaylistStore,
    private val artistOrderStore: ArtistOrderStore,
    private val albumOrderStore: AlbumOrderStore,
    private val favoriteOrderStore: FavoriteOrderStore,
    private val proxySourceStore: ProxySourceStore,
    private val metadataEnricher: MetadataEnricher,
    private val onlineSearch: OnlineSearchViewModel,
    private val scope: CoroutineScope,
    private val onRefreshLibrary: () -> Unit,
) : UiHostBridge {

    private val _lyricsState = MutableStateFlow(snapshotLyrics())
    private val _lyricsShowTranslation = MutableStateFlow(true)
    override val lyrics: StateFlow<UiLyricsSnapshot> = _lyricsState.asStateFlow()

    private val _pickerPlaylistId = MutableStateFlow<Long?>(null)
    private val _timerCustomMinutes = MutableStateFlow(45)
    private val _sourceSelection = MutableStateFlow(SourceSelection("smart:FAVORITE", "收藏"))
    private val _sourceTracksTab = MutableStateFlow("songs")
    private val _sourceTracksQuery = MutableStateFlow("")
    private val _sourceTracksSortKey = MutableStateFlow("default")
    private val _sourceTracksSortDesc = MutableStateFlow(false)
    private val themePrefs = appContext.getSharedPreferences(THEME_PREFS_NAME, Context.MODE_PRIVATE)
    private val _trueScreenEnabled = MutableStateFlow(themePrefs.getBoolean(KEY_TRUE_SCREEN_EFFECT, true))

    override val capabilities: Set<String> = setOf(
        "player", "search", "lyrics", "playlists", "library", "queue", "timer", "device", "fontPackage",
    )

    private val clockFormat = DateTimeFormatter.ofPattern("HH:mm")

    init {
        // 歌词跟随位置由现有时间轴维护，快照流只在行/曲目/播放态变化时替换快照
        scope.launch {
            observeSnapshot(playbackState.stateFlow) { snapshotLyrics() }.collect { next ->
                if (_lyricsState.value != next) _lyricsState.value = next
            }
        }
        // 官方播放页挂载时按需拉歌词；插件模式下同样保证缺歌词曲目自动补全
        scope.launch {
            playbackState.stateFlow
                .map { val t = playbackState.currentTrack; (t?.id ?: -1L) to (t?.lyricLines.isNullOrEmpty()) }
                .distinctUntilChanged()
                .collect { (trackId, needsLyrics) ->
                    if (trackId != -1L && needsLyrics) playbackState.requestMetadata(playbackState.currentTrack)
                }
        }
    }

    override val positionMsProvider: () -> Long = { playbackState.livePositionMs }
    override val lyricPositionMsProvider: () -> Long = { playbackState.lyricPositionMs }

    override fun findTrack(trackId: Long): MusicTrack? =
        playbackState.libraryTracks.firstOrNull { it.id == trackId }
            ?: playbackState.defaultPlaylist.firstOrNull { it.id == trackId }
            ?: playbackState.playlist.firstOrNull { it.id == trackId }
            ?: playbackState.playNext.tracks.firstOrNull { it.id == trackId }

    override suspend fun loadAssetImage(assetName: String): androidx.compose.ui.graphics.ImageBitmap? {
        return withContext(Dispatchers.IO) {
            val provider = packageImageLoader ?: return@withContext null
            provider(assetName)
        }
    }

    /** 插件包内图片读取回调，由 PluginHomeHost 绑定当前包目录。 */
    var packageImageLoader: (suspend (String) -> androidx.compose.ui.graphics.ImageBitmap?)? = null

    private data class SourceSelection(val sourceKey: String, val title: String)

    private data class LibraryInputs(
        val allTracks: List<MusicTrack>,
        val likedIds: Set<Long>,
        val recentIds: List<Long>,
        val playlists: List<com.yichao.evilgodxu.core.model.Playlist>,
        val albumOrders: Map<String, List<Long>>,
        val artistOrders: Map<String, List<Long>>,
        val favoriteOrder: List<Long>,
        val isScanning: Boolean,
    )

    private val libraryInputsFlow: Flow<LibraryInputs> by lazy {
        observeSnapshot(
            playbackState.stateFlow,
            playlistStore.state,
            playbackState.recentPlayedStore.state,
            albumOrderStore.state,
            artistOrderStore.state,
            favoriteOrderStore.state,
        ) {
            LibraryInputs(
                allTracks = playbackState.defaultPlaylist,
                likedIds = playbackState.likedIds,
                recentIds = playbackState.recentPlayedIds,
                playlists = playlistStore.playlists,
                albumOrders = albumOrderStore.orders,
                artistOrders = artistOrderStore.orders,
                favoriteOrder = favoriteOrderStore.order,
                isScanning = playbackState.isScanning,
            )
        }
    }

    private fun resolveTracksForInput(input: LibraryInputs, sourceKey: String): List<MusicTrack> =
        resolveSourceTracks(
            all = input.allTracks,
            playlists = input.playlists,
            likedIds = input.likedIds,
            recentPlayedIds = input.recentIds,
            source = PlaylistSource(sourceKey, sourceKey),
            albumOrders = input.albumOrders,
            artistOrders = input.artistOrders,
            favoriteOrder = input.favoriteOrder,
        )

    private suspend fun resolveTracksForSource(sourceKey: String): List<MusicTrack> =
        withContext(Dispatchers.Default) {
            if (sourceKey == "all") return@withContext playbackState.defaultPlaylist
            val input = LibraryInputs(
                allTracks = playbackState.defaultPlaylist,
                likedIds = playbackState.likedIds,
                recentIds = playbackState.recentPlayedIds,
                playlists = playlistStore.playlists,
                albumOrders = albumOrderStore.orders,
                artistOrders = artistOrderStore.orders,
                favoriteOrder = favoriteOrderStore.order,
                isScanning = playbackState.isScanning,
            )
            resolveTracksForInput(input, sourceKey)
        }

    override val scopes: Map<String, Flow<Map<String, Any?>>> by lazy {
        mapOf(
            "player" to playerScopeFlow(),
            "lyrics" to lyricsScopeFlow(),
            "library" to libraryScopeFlow(),
            "playlists" to playlistsScopeFlow(),
            "queue" to queueScopeFlow(),
            "picker" to pickerScopeFlow(),
            "search" to searchScopeFlow(),
            "sourceTracks" to sourceTracksScopeFlow(),
            "timer" to timerScopeFlow(),
            "device" to deviceScopeFlow(),
            "theme" to _trueScreenEnabled.map { enabled ->
                mapOf(
                    "trueScreenEnabled" to enabled,
                    "trueScreenStatus" to (if (enabled) "已开启" else "已关闭"),
                )
            }.distinctUntilChanged(),
            "capabilities" to kotlinx.coroutines.flow.flowOf(
                mapOf<String, Any?>(
                    "onlinePlaylistSquare" to false,
                    "onlineAccount" to false,
                    "localPlaylists" to true,
                    "engineVersion" to 1,
                ),
            ),
        )
    }

    private fun playerScopeFlow(): Flow<Map<String, Any?>> =
        combine(
            playbackState.stateFlow,
            playbackState.progressState.map { playbackState.duration }.distinctUntilChanged(),
            playbackState.audioSignalState.map { it.audioSignalPathFormat }.distinctUntilChanged(),
        ) { _, duration, format ->
            val track = playbackState.currentTrack
            val formatText = compactAudioSpecLabel(format?.format, format?.bitDepth, format?.sampleRate, format?.bitrate)
            val outputSpecText = playbackState.audioOutputSpec?.let { spec ->
                compactAudioSpecLabel(spec.codec, spec.bitWidth, spec.sampleRate, bitrate = null, isFloat = spec.isFloat)
            }.orEmpty()
            mapOf<String, Any?>(
                "currentTrackId" to track?.id,
                "trackId" to track?.id,
                "title" to (track?.title ?: ""),
                "artist" to (track?.artist ?: ""),
                "album" to (track?.albumName ?: ""),
                "subtitle" to (track?.let { t -> t.artist + if (t.albumName.isNotBlank()) " · ${t.albumName}" else "" } ?: "尚未选择曲目"),
                "sourceTitle" to (playbackState.queueFilter?.name ?: appContext.getString(R.string.playlist_switch_default)),
                "albumId" to track?.albumId,
                "durationMs" to duration,
                "durationText" to formatDurationMs(duration.toDouble()),
                "isPlaying" to playbackState.isPlaying,
                "isPrepared" to playbackState.isPrepared,
                "hasTrack" to (track != null),
                "playMode" to playbackState.playMode.name,
                "playModeLabel" to playModeLabel(playbackState.playMode),
                "isFavorite" to (track != null && track.id in playbackState.likedIds),
                "formatLabel" to formatText,
                "outputSpecLabel" to outputSpecText.ifBlank { "\u2014" },
                "qualityTag" to paperQualityBadge(format?.format ?: track?.path?.substringAfterLast('.', ""), format?.sampleRate, format?.bitDepth, format?.bitrate),
                "sampleRateLabel" to formatRateLabel(format?.sampleRate),
                "outputRateLabel" to formatRateLabel(format?.outputRate),
                "bitDepthLabel" to (format?.bitDepth?.takeIf { it > 0 }?.let { "$it bit" } ?: "\u2014"),
                "channelsLabel" to when (format?.channels) {
                    null -> "\u2014"
                    1 -> "单声道"
                    2 -> "立体声 (2.0)"
                    6 -> "5.1 声道"
                    else -> "${format.channels} 声道"
                },
                "bitrateLabel" to formatBitrateLabel(format?.bitrate),
                "sampleRouteLabel" to when {
                    format?.sampleRate == null || format.outputRate == null -> "跟随系统音频链路"
                    format.sampleRate == format.outputRate -> "原生采样率直通"
                    else -> "重采样输出"
                },
                "errorMsg" to playbackState.errorMsg,
            )
        }.distinctUntilChanged()

    private fun lyricsScopeFlow(): Flow<Map<String, Any?>> =
        combine(_lyricsState, _lyricsShowTranslation, tickerFlow(250L)) { lyrics, showTr, _ ->
            val pos = lyricPositionMsProvider()
            val idx = lyricIndexAt(lyrics.lines.map { it.timeMs }, pos)
            val line = lyrics.lines.getOrNull(idx)
            mapOf<String, Any?>(
                "trackId" to lyrics.trackId,
                "introStep" to lyricIntroCountInStep(lyrics.lines, pos),
                "currentIndex" to idx,
                "index" to idx,
                "count" to lyrics.lines.size,
                "currentText" to (line?.text ?: if (lyrics.lines.isEmpty()) "暂无歌词" else ""),
                "translation" to (if (showTr) line?.translation.orEmpty() else ""),
                "isPlaying" to lyrics.isPlaying,
                "loading" to lyrics.loading,
                "failed" to lyrics.failed,
                "hasTranslation" to lyrics.lines.any { !it.translation.isNullOrBlank() },
                "showTranslation" to showTr,
            )
        }.distinctUntilChanged()

    private fun libraryScopeFlow(): Flow<Map<String, Any?>> =
        libraryInputsFlow
            .map { input -> withContext(Dispatchers.Default) { buildLibraryMap(input) } }
            .distinctUntilChanged()

    private fun playlistsScopeFlow(): Flow<Map<String, Any?>> =
        libraryInputsFlow
            .map { input ->
                val custom = input.playlists.map { p ->
                    mapOf<String, Any?>(
                        "id" to p.id,
                        "playlistId" to p.id,
                        "key" to "custom:${p.id}",
                        "sourceKey" to "custom:${p.id}",
                        "name" to p.name,
                        "trackCount" to p.trackIds.size,
                        "trackIds" to p.trackIds,
                        "isCustom" to true,
                        "isSmart" to false,
                    )
                }
                mapOf<String, Any?>(
                    "customPlaylists" to custom,
                    "count" to custom.size,
                    "loaded" to playlistStore.isLoaded,
                )
            }
            .distinctUntilChanged()

    private fun queueScopeFlow(): Flow<Map<String, Any?>> =
        observeSnapshot(
            playbackState.stateFlow,
            playbackState.playNext.state,
        ) {
            val tracks = playbackState.playlist.map { trackToMap(it, playbackState.likedIds) }
            mapOf<String, Any?>(
                "tracks" to tracks,
                "count" to tracks.size,
                "currentIndex" to playbackState.currentIndex,
                "currentTrackId" to playbackState.currentTrack?.id,
                "sourceName" to (playbackState.queueFilter?.name ?: "播放队列"),
                "playNextTracks" to playbackState.playNext.tracks.map { trackToMap(it, playbackState.likedIds) },
                "hasPlayNext" to playbackState.playNext.tracks.isNotEmpty(),
            )
        }

    private fun pickerScopeFlow(): Flow<Map<String, Any?>> =
        combine(libraryInputsFlow, _pickerPlaylistId) { input, playlistId -> input to playlistId }
            .map { (input, playlistId) ->
                withContext(Dispatchers.Default) {
                    val target = input.playlists.firstOrNull { it.id == playlistId }
                    val existing = target?.trackIds?.toHashSet().orEmpty()
                    val items = input.allTracks.map { track ->
                        trackToMap(track, input.likedIds) + mapOf("inPlaylist" to (track.id in existing))
                    }
                    mapOf<String, Any?>(
                        "playlistId" to (playlistId ?: 0L),
                        "playlistName" to (target?.name ?: ""),
                        "tracks" to items,
                        "count" to items.size,
                    )
                }
            }
            .distinctUntilChanged()

    private fun searchScopeFlow(): Flow<Map<String, Any?>> =
        combine(onlineSearch.uiState, proxySourceStore.sources) { s, proxySources ->
            val resultMaps = s.results.mapIndexed { index, r -> searchResultMap(r, index) }
            val historyMaps = s.history.mapIndexed { index, q ->
                mapOf<String, Any?>("id" to index, "query" to q, "value" to q)
            }
            val options = MusicQuality.entries.filter { it.userSelectable }.map { q ->
                mapOf<String, Any?>(
                    "key" to q.name,
                    "value" to q.name,
                    "name" to qualityLabel(q),
                    "selected" to (s.pendingQuality == q),
                )
            }
            val platformOptions = OnlinePlatformRegistry.options(appContext, proxySources)
            val sourceNames = platformOptions.associate { it.source.key to it.name }
            mapOf<String, Any?>(
                "query" to s.query,
                "source" to s.source.key,
                "sourceKey" to s.source.key,
                "sourceLabel" to (sourceNames[s.source.key] ?: s.source.key),
                "results" to resultMaps,
                "resultCount" to resultMaps.size,
                "history" to historyMaps,
                "hasHistory" to historyMaps.isNotEmpty(),
                "isSearching" to s.isSearching,
                "isLoadingMore" to playbackState.isLoadingMore,
                "showResults" to s.showResults,
                "hasMoreResults" to s.hasMoreResults,
                "qualityOpen" to (s.qualityPickTrack != null),
                "qualityTitle" to (s.qualityPickTrack?.title ?: ""),
                "qualityArtist" to (s.qualityPickTrack?.artist ?: ""),
                "qualityBusy" to s.qualityBusy,
                "qualityError" to s.qualityError.orEmpty(),
                "pendingQuality" to (s.pendingQuality?.name ?: ""),
                "qualityOptions" to options,
                "sources" to searchPlatformRows(platformOptions),
            )
        }.distinctUntilChanged()

    private data class SourceTracksPack(
        val input: LibraryInputs,
        val selection: SourceSelection,
        val tab: String,
        val query: String,
        val sortKey: String,
        val sortDesc: Boolean,
    )

    private fun sourceTracksScopeFlow(): Flow<Map<String, Any?>> {
        val sortFlow = combine(_sourceTracksSortKey, _sourceTracksSortDesc) { key, desc -> key to desc }
        return combine(libraryInputsFlow, _sourceSelection, _sourceTracksTab, _sourceTracksQuery, sortFlow) { input, selection, tab, query, sortPair ->
            SourceTracksPack(input, selection, tab, query, sortPair.first, sortPair.second)
        }
            .map { pack ->
                withContext(Dispatchers.Default) {
                    val input = pack.input
                    val selection = pack.selection
                    val tracks = if (selection.sourceKey == "all") input.allTracks else resolveTracksForInput(input, selection.sourceKey)
                    val customId = selection.sourceKey.removePrefix("custom:").toLongOrNull()
                    val isCustom = selection.sourceKey.startsWith("custom:") &&
                        input.playlists.any { it.id == customId }
                    val visibleTracks = filterAndSortPaperTracks(tracks, pack.query, pack.sortKey, pack.sortDesc)
                    val q = pack.query.trim()
                    val groupComparator = Comparator<Map<String, Any?>> { a, b ->
                        val c = (a["name"] as? String).orEmpty().compareTo((b["name"] as? String).orEmpty(), ignoreCase = true)
                        if (c != 0) c else (a["trackCount"] as Int).compareTo(b["trackCount"] as Int)
                    }.let { cmp -> if (pack.sortDesc) cmp.reversed() else cmp }
                    val countGroupComparator = Comparator<Map<String, Any?>> { a, b ->
                        (a["trackCount"] as Int).compareTo(b["trackCount"] as Int)
                    }.let { cmp -> if (pack.sortDesc) cmp.reversed() else cmp }

                    fun groupsOf(raw: List<com.yichao.evilgodxu.core.model.PlaylistGroup>): List<Map<String, Any?>> =
                        raw.asSequence()
                            .filter { q.isEmpty() || it.name.contains(q, ignoreCase = true) }
                            .map { g ->
                                mapOf<String, Any?>(
                                    "id" to g.key, "key" to g.key, "sourceKey" to g.key,
                                    "name" to g.name, "title" to g.name,
                                    "trackCount" to g.trackIds.size,
                                    "coverTrackId" to g.trackIds.firstOrNull(),
                                )
                            }
                            .let { seq ->
                                when (pack.sortKey) {
                                    "title" -> seq.sortedWith(groupComparator)
                                    "duration", "artist", "album" -> seq.sortedWith(countGroupComparator)
                                    else -> seq.sortedWith(groupComparator)
                                }
                            }
                            .toList()

                    val groups = when (pack.tab) {
                        "artists" -> groupsOf(artistGroups(tracks, "未知歌手"))
                        else -> groupsOf(albumGroups(tracks, "未知专辑"))
                    }
                    mapOf<String, Any?>(
                        "sourceKey" to selection.sourceKey,
                        "title" to selection.title,
                        "coverTrackId" to tracks.firstOrNull()?.id,
                        "tracks" to tracks.map { trackToMap(it, input.likedIds) },
                        "trackCount" to tracks.size,
                        "count" to tracks.size,
                        "isCustom" to isCustom,
                        "playlistId" to (customId ?: 0L),
                        "tab" to pack.tab,
                        "query" to pack.query,
                        "sortKey" to pack.sortKey,
                        "sortDesc" to pack.sortDesc,
                        "sortLabel" to paperTrackSortLabel(pack.sortKey),
                        "sortDirectionText" to (if (pack.sortDesc) "↓" else "↑"),
                        "sortOptions" to SOURCE_TRACK_SORTS.map { (key, name) ->
                            mapOf("key" to key, "value" to key, "name" to name, "selected" to (key == pack.sortKey))
                        },
                        "visibleTracks" to visibleTracks.map { trackToMap(it, input.likedIds) },
                        "visibleTrackCount" to visibleTracks.size,
                        "visibleGroups" to groups,
                    )
                }
            }
            .distinctUntilChanged()
    }

    private fun timerScopeFlow(): Flow<Map<String, Any?>> =
        combine(playbackState.sleepTimerState, _timerCustomMinutes) { state, customMin ->
            val customClamped = customMin.coerceIn(5, 240)
            mapOf<String, Any?>(
                "active" to (state.remainingMinutes > 0),
                "minutes" to state.minutes,
                "remainingMinutes" to state.remainingMinutes,
                "statusText" to (if (state.remainingMinutes > 0) "定时关闭，剩余 ${state.remainingMinutes} 分钟" else "未开启"),
                "remainingText" to (if (state.remainingMinutes > 0) "剩余约 ${state.remainingMinutes} 分钟" else "未开启"),
                "customMinutes" to customClamped,
                "customMinutesLabel" to if (customClamped >= 60) "${customClamped / 60} 小时 ${customClamped % 60} 分" else "${customClamped} 分钟",
                "presets" to listOf(10, 20, 30, 60, 90).map { m ->
                    mapOf<String, Any?>("minutes" to m, "value" to m, "name" to "$m 分钟", "label" to "$m 分钟")
                },
            )
        }.distinctUntilChanged()

    private fun deviceScopeFlow(): Flow<Map<String, Any?>> = flow {
        while (currentCoroutineContext().isActive) {
            emit(currentDeviceMap())
            delay(10_000L)
        }
    }.distinctUntilChanged()

    private fun currentDeviceMap(): Map<String, Any?> {
        var charging = false
        var full = false
        val battery = runCatching {
            val intent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val plugged = (intent?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                (plugged && status == BatteryManager.BATTERY_STATUS_FULL)
            full = status == BatteryManager.BATTERY_STATUS_FULL && plugged
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            if (level >= 0 && scale > 0) level * 100 / scale else -1
        }.getOrDefault(-1)
        val low = battery in 0..15 && !charging
        val output = playbackState.outputDevice.name
        return mapOf<String, Any?>(
            "clock" to LocalTime.now().format(clockFormat),
            "batteryPercent" to battery,
            "batteryText" to (if (battery >= 0) "$battery%" else ""),
            "batteryCharging" to charging,
            "batteryFull" to full,
            "batteryLow" to low,
            "batteryStatusLabel" to when {
                full -> "已充满"
                charging -> "充电中"
                low -> "电量低"
                else -> ""
            },
            "outputDevice" to output,
            "isUsbExclusive" to (output == "UsbExclusive"),
            "outputModeLabel" to (if (output == "UsbExclusive") "USB 独占输出" else "系统音频输出"),
            "outputLabel" to when (output) {
                "UsbExclusive" -> "USB 独占"
                "Bluetooth" -> "蓝牙输出"
                else -> "扬声器/默认输出"
            },
            "isUsb" to (output == "UsbExclusive"),
        )
    }

    private suspend fun buildLibraryMap(input: LibraryInputs): Map<String, Any?> {
        val tracksById = input.allTracks.associateBy { it.id }
        val custom = input.playlists.map { p ->
            val resolvedCount = p.trackIds.count { it in tracksById }
            mapOf<String, Any?>(
                "id" to p.id,
                "playlistId" to p.id,
                "key" to "custom:${p.id}",
                "sourceKey" to "custom:${p.id}",
                "name" to p.name,
                "coverTrackId" to p.trackIds.firstOrNull { it in tracksById },
                "trackCount" to resolvedCount,
                "trackIds" to p.trackIds,
                "isCustom" to true,
                "isSmart" to false,
                "canRename" to true,
                "canDelete" to true,
            )
        }
        val smart = listOf(
            mapOf<String, Any?>(
                "key" to "smart:FAVORITE", "sourceKey" to "smart:FAVORITE", "name" to "收藏",
                "trackCount" to input.likedIds.count { liked -> input.allTracks.any { it.id == liked } },
                "id" to "smart:FAVORITE", "isCustom" to false, "isSmart" to true,
                "canRename" to false, "canDelete" to false,
            ),
            mapOf<String, Any?>(
                "key" to "smart:RECENT", "sourceKey" to "smart:RECENT", "name" to "最近播放",
                "trackCount" to input.recentIds.count { rid -> input.allTracks.any { it.id == rid } },
                "id" to "smart:RECENT", "isCustom" to false, "isSmart" to true,
                "canRename" to false, "canDelete" to false,
            ),
        )
        val albums = albumGroups(input.allTracks, "未知专辑").map { g ->
            mapOf<String, Any?>(
                "key" to g.key, "sourceKey" to g.key, "id" to g.key,
                "name" to g.name, "trackCount" to g.trackIds.size,
                "coverTrackId" to g.trackIds.firstOrNull(),
                "isCustom" to false, "isSmart" to false, "canRename" to false, "canDelete" to false,
            )
        }
        val artists = artistGroups(input.allTracks, "未知歌手").map { g ->
            mapOf<String, Any?>(
                "key" to g.key, "sourceKey" to g.key, "id" to g.key,
                "name" to g.name, "trackCount" to g.trackIds.size,
                "isCustom" to false, "isSmart" to false, "canRename" to false, "canDelete" to false,
            )
        }
        return mapOf<String, Any?>(
            "trackCount" to input.allTracks.size,
            "count" to input.allTracks.size,
            "favoriteCount" to smart[0]["trackCount"]!!,
            "recentCount" to smart[1]["trackCount"]!!,
            "playlistCount" to custom.size,
            "albumCount" to albums.size,
            "artistCount" to artists.size,
            "isScanning" to input.isScanning,
            "loaded" to playlistStore.isLoaded,
            "tracks" to input.allTracks.map { trackToMap(it, input.likedIds) },
            "customPlaylists" to custom,
            "smartPlaylists" to smart,
            "albums" to albums,
            "artists" to artists,
        )
    }

    private fun formatRateLabel(hz: Int?): String = hz?.takeIf { it > 0 }?.let {
        val khz10 = it * 10 / 1000
        "${khz10 / 10}.${khz10 % 10} kHz"
    } ?: "\u2014"

    private fun formatBitrateLabel(bitrate: Int?): String {
        if (bitrate == null || bitrate <= 0) return "\u2014"
        val kbps = if (bitrate < 10_000) bitrate else bitrate / 1000
        return "$kbps kbps"
    }

    private fun trackToMap(track: MusicTrack, likedIds: Set<Long>): Map<String, Any?> = mapOf(
        "id" to track.id,
        "trackId" to track.id,
        "key" to track.id,
        "title" to track.title,
        "artist" to track.artist,
        "album" to track.albumName,
        "durationMs" to track.duration,
        "duration" to formatDurationMs(track.duration.toDouble()),
        "durationText" to formatDurationMs(track.duration.toDouble()),
        "isFavorite" to (track.id in likedIds),
    )

    private fun searchResultMap(r: NeteaseSongSearchResult, index: Int): Map<String, Any?> = mapOf(
        "id" to r.id,
        "key" to "${r.source.key}:${r.sourceId ?: r.id}",
        "index" to index,
        "title" to r.title,
        "artist" to r.artist,
        "album" to r.album.orEmpty(),
        "durationMs" to r.duration,
        "duration" to formatDurationMs(r.duration.toDouble()),
        "durationText" to formatDurationMs(r.duration.toDouble()),
        "source" to r.source.key,
        "sourceId" to r.sourceId.orEmpty(),
        "coverUrl" to (r.coverUrl ?: r.coverThumbUrl).orEmpty(),
        "coverThumbUrl" to (r.coverThumbUrl ?: r.coverUrl).orEmpty(),
    )

    private fun snapshotLyrics(): UiLyricsSnapshot {
        val track = playbackState.currentTrack
        return UiLyricsSnapshot(
            trackId = track?.id,
            lines = track?.lyricLines.orEmpty(),
            isPlaying = playbackState.isPlaying,
            loading = playbackState.isEnrichingMetadata,
            failed = track?.lyricFailed ?: false,
        )
    }

        /** 插件会话返回拦截：搜索页有结果/关键词时先回搜索历史 */
    fun handleSearchBack(): Boolean = onlineSearch.onBackToHistory()

override suspend fun execute(action: String, params: Map<String, Any?>): String? {
        return when (action) {
            "player.toggle" -> { togglePlayPause(playbackState); null }
            "player.play" -> { if (!playbackState.isPlaying) togglePlayPause(playbackState); null }
            "player.pause" -> { if (playbackState.isPlaying) togglePlayPause(playbackState); null }
            "player.next" -> {
                val next = playbackState.nextIndex()
                if (next >= 0) playTrackAt(appContext, playbackState, next, switchKind = TrackSwitchKind.Next)
                null
            }
            "player.previous" -> {
                val prev = playbackState.previousIndex()
                if (prev >= 0) playTrackAt(appContext, playbackState, prev, switchKind = TrackSwitchKind.Previous)
                null
            }
            "player.seekFraction" -> {
                val fraction = params.num("fraction") ?: params.num("value") ?: return null
                val target = (fraction.coerceIn(0.0, 1.0) * playbackState.duration).toLong()
                seekToAndPlay(playbackState, target)
                playbackState.setCurrentPosition(target)
                null
            }
            "player.seekMs" -> {
                val target = params.num("positionMs") ?: params.num("timeMs") ?: return null
                seekToAndPlay(playbackState, target.toLong())
                playbackState.setCurrentPosition(target.toLong())
                null
            }
            "player.cycleMode" -> {
                val modes = PlayMode.entries
                val next = modes[(playbackState.playMode.ordinal + 1) % modes.size]
                playbackState.selectPlayMode(next)
                null
            }
            "player.setMode" -> {
                val raw = params.str("mode")?.lowercase() ?: return null
                val mode = when (raw) {
                    "repeatone", "repeat_one", "one" -> PlayMode.RepeatOne
                    "shuffle", "random" -> PlayMode.Shuffle
                    else -> PlayMode.RepeatAll
                }
                playbackState.selectPlayMode(mode)
                null
            }
            "track.toggleFavorite" -> {
                val id = params.longParam("trackId") ?: params.longParam("id") ?: playbackState.currentTrack?.id
                if (id != null) playbackState.toggleFavorite(id)
                null
            }
            "track.playFromSource" -> {
                val trackId = params.longParam("trackId") ?: params.longParam("id") ?: return null
                val sourceKey = params.str("sourceKey")
                val sourceTitle = params.str("sourceTitle") ?: sourceKey ?: "歌单"
                if (sourceKey.isNullOrBlank() || sourceKey == "all" || sourceKey == "queue") {
                    val all = playbackState.defaultPlaylist
                    switchToPlaylistQueue(
                        context = appContext, state = playbackState, tracks = all, source = null,
                        metadataEnricher = metadataEnricher, startTrackId = trackId, autoPlay = true,
                    )
                } else {
                    val tracks = resolveTracksForSource(sourceKey)
                    if (tracks.isEmpty()) return "该列表暂无曲目"
                    switchToPlaylistQueue(
                        context = appContext, state = playbackState, tracks = tracks,
                        source = PlaylistSource(sourceKey, sourceTitle), metadataEnricher = metadataEnricher,
                        startTrackId = trackId, autoPlay = true,
                    )
                }
                null
            }
            "track.togglePlayNext" -> {
                val id = params.longParam("trackId") ?: return null
                val track = findTrack(id) ?: return "未找到该曲目"
                playbackState.togglePlayNext(track)
                null
            }
            "track.removeFromQueue" -> {
                val id = params.longParam("trackId") ?: return null
                playbackState.playlistRemoval.remove(id, advanceToNext = true)
                null
            }
            "queue.playAt" -> {
                val index = params.num("index")?.toInt() ?: return null
                if (index in playbackState.playlist.indices) {
                    playTrackAt(appContext, playbackState, index)
                }
                null
            }
            "queue.switchToQueue" -> null
            "queue.clearPlayNext" -> { playbackState.clearPlayNextQueue(); null }
            "playlist.create" -> {
                val name = params.str("name")?.trim().orEmpty()
                val created = playlistStore.create(name) ?: return "歌单名称不能为空"
                "已创建歌单「${created.name}」"
            }
            "playlist.rename" -> {
                val id = params.longParam("playlistId") ?: params.longParam("id") ?: return null
                val name = params.str("name")?.trim().orEmpty()
                if (name.isEmpty()) return "名称不能为空"
                playlistStore.rename(id, name)
                null
            }
            "playlist.delete" -> {
                val id = params.longParam("playlistId") ?: params.longParam("id") ?: return null
                playlistStore.delete(id)
                null
            }
            "playlist.toggleTrack" -> {
                val pid = params.longParam("playlistId")?.takeIf { id -> playlistStore.playlists.any { it.id == id } }
                    ?: _pickerPlaylistId.value?.takeIf { id -> playlistStore.playlists.any { it.id == id } }
                    ?: return "歌单不存在"
                val tid = params.longParam("trackId") ?: return null
                val target = playlistStore.playlists.firstOrNull { it.id == pid } ?: return "歌单不存在"
                if (tid in target.trackIds) playlistStore.removeTracks(pid, listOf(tid))
                else playlistStore.addTracks(pid, listOf(tid))
                null
            }
            "playlist.removeTrack" -> {
                val pid = params.longParam("playlistId")?.takeIf { id -> playlistStore.playlists.any { it.id == id } }
                    ?: _pickerPlaylistId.value ?: return null
                val tid = params.longParam("trackId") ?: return null
                playlistStore.removeTracks(pid, listOf(tid))
                null
            }
            "playlist.moveTrack" -> {
                val pid = params.longParam("playlistId")?.takeIf { id -> playlistStore.playlists.any { it.id == id } }
                    ?: _pickerPlaylistId.value ?: return null
                val tid = params.longParam("trackId") ?: return null
                val delta = (params.num("direction") ?: 0.0).toInt()
                val target = playlistStore.playlists.firstOrNull { it.id == pid } ?: return null
                val ordered = target.trackIds.toMutableList()
                val from = ordered.indexOf(tid)
                val to = (from + delta).coerceIn(0, ordered.size - 1)
                if (from >= 0 && from != to) {
                    ordered.removeAt(from)
                    ordered.add(to, tid)
                    playlistStore.setTrackOrder(pid, ordered)
                }
                null
            }
            "playlist.openPicker" -> {
                val pid = params.longParam("playlistId") ?: return null
                _pickerPlaylistId.value = pid
                null
            }
            "search.setQuery" -> {
                val query = params.str("query") ?: params.str("value") ?: ""
                onlineSearch.onQueryChange(query)
                null
            }
            "search.submit" -> { onlineSearch.onSearch(); null }
            "search.clear" -> { onlineSearch.onClearQuery(); null }
            "search.setSource" -> {
                val key = params.str("source") ?: params.str("key") ?: return null
                val options = OnlinePlatformRegistry.options(appContext, proxySourceStore.sources.value)
                val source = options.firstOrNull { it.source.key == key }?.source ?: MusicSearchSource(key)
                onlineSearch.onSourceSelect(source)
                null
            }
            "search.historyClick" -> {
                val query = params.str("query") ?: return null
                onlineSearch.onHistoryClick(query)
                null
            }
            "search.historyRemove" -> {
                val query = params.str("query") ?: return null
                onlineSearch.onHistoryRemove(query)
                null
            }
            "search.historyClear" -> { onlineSearch.onHistoryClear(); null }
            "search.loadMore" -> { onlineSearch.onLoadMore(); null }
            "search.resultClick" -> {
                val currentResults = onlineSearch.uiState.value.results
                val index = params.num("index")?.toInt()
                val id = params.longParam("trackId") ?: params.longParam("id")
                val result: NeteaseSongSearchResult? = when {
                    index != null && index in currentResults.indices -> currentResults[index]
                    id != null -> currentResults.firstOrNull { it.id == id }
                    else -> null
                }
                if (result != null) onlineSearch.onResultClick(result)
                null
            }
            "search.qualitySelect" -> {
                val raw = params.str("quality") ?: "LOSSLESS"
                val quality = runCatching { MusicQuality.valueOf(raw.uppercase()) }.getOrDefault(MusicQuality.LOSSLESS)
                onlineSearch.onQualitySelect(quality)
                null
            }
            "search.qualityDismiss" -> { onlineSearch.onQualityDismiss(); null }
            "timer.setMinutes" -> {
                val minutes = params.num("minutes")?.toInt() ?: return null
                playbackState.startTimer(minutes.coerceIn(5, 999))
                null
            }
            "timer.adjustCustom" -> {
                val delta = params.num("delta")?.toInt() ?: 0
                _timerCustomMinutes.value = (_timerCustomMinutes.value + delta).coerceIn(5, 240)
                null
            }
            "timer.start" -> {
                val minutes = params.num("minutes")?.toInt() ?: playbackState.sleepTimerState.value.minutes
                playbackState.startTimer(minutes.coerceIn(5, 999))
                _timerCustomMinutes.value = minutes.coerceIn(5, 240)
                null
            }
            "timer.stop" -> { playbackState.stopTimer(); null }
            "theme.setTrueScreen" -> {
                val enabled = when (val raw = params["enabled"] ?: params["value"]) {
                    is Boolean -> raw
                    is String -> raw.toBooleanStrictOrNull() ?: true
                    else -> true
                }
                _trueScreenEnabled.value = enabled
                themePrefs.edit().putBoolean(KEY_TRUE_SCREEN_EFFECT, enabled).apply()
                null
            }
            "host.refreshLibrary" -> {
                onRefreshLibrary()
                null
            }
            "lyrics.seekLine" -> {
                val timeMs = params.longParam("timeMs") ?: return null
                seekToAndPlay(playbackState, playbackState.toPlayerPosition(timeMs))
                playbackState.recordLyricPosition(playbackState.currentTrack?.id, timeMs)
                null
            }
            "lyrics.requestMetadata" -> { playbackState.requestMetadata(playbackState.currentTrack); null }
            "lyrics.toggleTranslation" -> { _lyricsShowTranslation.value = !_lyricsShowTranslation.value; null }
            "lyrics.adjustOffset" -> {
                playbackState.adjustLyricsOffset((params.num("deltaMs") ?: 100.0).toLong())
                null
            }
            "sourceTracks.setTab" -> {
                val tab = params.str("tab") ?: return null
                if (tab in setOf("songs", "albums", "artists")) _sourceTracksTab.value = tab
                null
            }
            "sourceTracks.setQuery" -> {
                _sourceTracksQuery.value = params.str("query").orEmpty()
                null
            }
            "sourceTracks.setSort" -> {
                val key = params.str("sort") ?: params.str("key") ?: "default"
                if (key == _sourceTracksSortKey.value) {
                    if (key != "default") _sourceTracksSortDesc.value = !_sourceTracksSortDesc.value
                } else {
                    _sourceTracksSortKey.value = key
                    _sourceTracksSortDesc.value = false
                }
                null
            }
            "sourceTracks.playVisible" -> {
                val trackId = params.longParam("trackId") ?: params.longParam("id") ?: return null
                val input = libraryInputsFlow.first()
                val selection = _sourceSelection.value
                val baseTracks = if (selection.sourceKey == "all") input.allTracks else resolveTracksForInput(input, selection.sourceKey)
                val visible = filterAndSortPaperTracks(baseTracks, _sourceTracksQuery.value, _sourceTracksSortKey.value, _sourceTracksSortDesc.value)
                if (visible.isEmpty()) return "列表为空"
                switchToPlaylistQueue(
                    context = appContext, state = playbackState, tracks = visible,
                    source = if (selection.sourceKey == "all") null else PlaylistSource(selection.sourceKey, selection.title),
                    metadataEnricher = metadataEnricher, startTrackId = trackId, autoPlay = true,
                )
                null
            }
            "source.refresh" -> {
                onRefreshLibrary()
                null
            }
            "track.share" -> {
                val trackId = params.longParam("trackId") ?: playbackState.currentTrack?.id ?: return "暂无正在播放的曲目"
                val track = findTrack(trackId) ?: return "未找到该曲目"
                if (shareTrack(appContext, track, "分享歌曲")) {
                    null
                } else {
                    val textIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, track.title)
                        putExtra(Intent.EXTRA_TEXT, "${track.title} - ${track.artist}")
                    }
                    val chooser = Intent.createChooser(textIntent, "分享歌曲").apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                    val started = runCatching { appContext.startActivity(chooser) }.isSuccess
                    if (!started) return "无法打开分享"
                    null
                }
            }
            "playlist.switchSource" -> {
                val key = params.str("sourceKey") ?: params.str("key")
                val title = params.str("title") ?: params.str("name") ?: key.orEmpty()
                val source = if (key.isNullOrBlank() || key == "all") null else PlaylistSource(key, title)
                switchPlaylistSource(
                    context = appContext, state = playbackState, source = source,
                    playlists = playlistStore.playlists,
                    albumOrders = albumOrderStore.orders,
                    artistOrders = artistOrderStore.orders,
                    favoriteOrder = favoriteOrderStore.order,
                    metadataEnricher = metadataEnricher,
                )
                null
            }
            "source.load" -> {
                val key = params.str("sourceKey") ?: params.str("key") ?: return null
                val title = params.str("title") ?: params.str("name") ?: key
                _sourceSelection.value = SourceSelection(key, title)
                _sourceTracksTab.value = "songs"
                _sourceTracksQuery.value = ""
                null
            }
            "source.playAll" -> {
                val key = params.str("sourceKey") ?: _sourceSelection.value.sourceKey
                val tracks = resolveTracksForSource(key)
                if (tracks.isEmpty()) return "歌单暂无曲目"
                switchToPlaylistQueue(
                    context = appContext, state = playbackState, tracks = tracks,
                    source = if (key == "all") null else PlaylistSource(key, _sourceSelection.value.title),
                    metadataEnricher = metadataEnricher, startTrackId = null, autoPlay = true,
                )
                null
            }
            else -> null
        }
    }

    private fun qualityLabel(q: MusicQuality): String = when (q) {
        MusicQuality.LOSSLESS -> "无损音质"
        MusicQuality.HIGH -> "极高音质"
        MusicQuality.STANDARD -> "标准音质"
        MusicQuality.HI_RES -> "Hi-Res"
    }

    private fun playModeLabel(mode: PlayMode): String = when (mode) {
        PlayMode.RepeatAll -> "列表循环"
        PlayMode.RepeatOne -> "单曲循环"
        PlayMode.Shuffle -> "随机播放"
    }

    private fun tickerFlow(periodMs: Long): Flow<Long> = flow {
        var tick = 0L
        while (currentCoroutineContext().isActive) {
            emit(tick++)
            delay(periodMs)
        }
    }

    private fun Map<String, Any?>.num(key: String): Double? = (this[key] as? Number)?.toDouble() ?: (this[key] as? String)?.toDoubleOrNull()
    private fun Map<String, Any?>.longParam(key: String): Long? = uiParamLong(this, key)
    private fun Map<String, Any?>.str(key: String): String? = this[key]?.toString()

}

private const val THEME_PREFS_NAME = "ui_plugin_theme"
private const val KEY_TRUE_SCREEN_EFFECT = "true_screen_effect"

private val SOURCE_TRACK_SORTS = listOf(
    "default" to "默认顺序",
    "title" to "标题",
    "artist" to "歌手",
    "album" to "专辑",
    "duration" to "时长",
)

/** 搜索平台菜单项：内置平台与已启用音源自定义平台保持同一结构，顺序沿用 OnlinePlatformRegistry。 */
/** 播放链路弹窗的紧凑规格：编码 位深 采样率，例如 PCM 24bit 44.1kHz；与原始规格同一写法。 */
internal fun compactAudioSpecLabel(
    codec: String?,
    bitDepth: Int?,
    sampleRate: Int?,
    bitrate: Int? = null,
    isFloat: Boolean = false,
): String = buildString {
    codec?.takeIf { it.isNotBlank() }?.let { append(it.uppercase()) }
    bitDepth?.takeIf { it > 0 }?.let { depth ->
        if (isNotEmpty()) append(' ')
        append(if (isFloat) "float$depth" else "${depth}bit")
    }
    sampleRate?.takeIf { it > 0 }?.let { rate ->
        if (isNotEmpty()) append(' ')
        append(rate / 1000.0).append("kHz")
    }
}

internal fun searchPlatformRows(options: List<OnlinePlatformOption>): List<Map<String, Any?>> =
    options.map { option ->
        val custom = option.source.key !in MusicSearchSource.builtInKeys
        mapOf(
            "key" to option.source.key,
            "value" to option.source.key,
            "name" to option.name,
            "detail" to if (custom) "自定义音源" else "内置平台",
            "isCustom" to custom,
        )
    }

/** 大 64 位 ID（如 (毫秒时间戳 shl 20) or 序号）不能经 Double 中转，否则低位被舍入后反查歌单失败。 */
internal fun uiParamLong(params: Map<String, Any?>, key: String): Long? =
    when (val v = params[key]) {
        is Long -> v
        is Int -> v.toLong()
        is Short -> v.toLong()
        is Byte -> v.toLong()
        is String -> v.trim().toLongOrNull() ?: v.trim().toDoubleOrNull()?.toLong()
        is Number -> v.toLong()
        else -> null
    }

private fun lyricIndexAt(sortedTimes: List<Long>, positionMs: Long): Int {
    if (sortedTimes.isEmpty()) return -1
    var low = 0
    var high = sortedTimes.lastIndex
    var result = -1
    while (low <= high) {
        val mid = (low + high) ushr 1
        if (sortedTimes[mid] <= positionMs) {
            result = mid
            low = mid + 1
        } else {
            high = mid - 1
        }
    }
    return result
}
