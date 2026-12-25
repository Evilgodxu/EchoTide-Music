package com.yichao.evilgodxu.data.music.playback.state
import android.content.Context
import android.content.Intent
import com.yichao.evilgodxu.data.music.library.PlaylistRefresher
import com.yichao.evilgodxu.data.music.playback.AudioOutputDevice
import com.yichao.evilgodxu.data.playlist.PlaylistSource
import com.yichao.evilgodxu.data.music.playback.TrackSwitchKind
import com.yichao.evilgodxu.data.music.playback.artwork.ArtworkCacheController
import com.yichao.evilgodxu.data.music.playback.artwork.BackgroundColorMemory
import com.yichao.evilgodxu.data.music.playback.artwork.CoverCacheInvalidator
import com.yichao.evilgodxu.data.music.playback.audio.AudioSignalPathState
import com.yichao.evilgodxu.data.music.playback.audio.AudioSignalState
import com.yichao.evilgodxu.data.music.playback.audio.AudioStreamSpec
import com.yichao.evilgodxu.data.music.playback.audio.bitDepth
import com.yichao.evilgodxu.data.music.playback.core.EntryChangeReason
import com.yichao.evilgodxu.data.music.playback.core.TimelineRepeatMode
import com.yichao.evilgodxu.data.music.playback.engine.EngineListener
import com.yichao.evilgodxu.data.music.playback.engine.EnginePlaybackState
import com.yichao.evilgodxu.data.music.playback.engine.NativePlaybackEngine
import com.yichao.evilgodxu.data.music.playback.engine.PlayWhenReadyChangeReason
import com.yichao.evilgodxu.data.music.playback.queue.PlayNextQueue
import com.yichao.evilgodxu.data.music.playback.queue.PlaybackQueueItem
import com.yichao.evilgodxu.data.music.playback.queue.PlaylistEditor
import com.yichao.evilgodxu.data.music.playback.queue.PlaylistRemovalController
import com.yichao.evilgodxu.data.music.playback.queue.PlaylistSortField
import com.yichao.evilgodxu.data.music.playback.search.SearchHistoryStore
import com.yichao.evilgodxu.data.music.playback.search.SearchPanelState
import com.yichao.evilgodxu.data.music.playback.search.SearchSourceStore
import com.yichao.evilgodxu.data.music.playback.search.clearSearchHistory
import com.yichao.evilgodxu.data.music.playback.store.BootMirrorStore
import com.yichao.evilgodxu.data.music.playback.store.PlaybackRestorer
import com.yichao.evilgodxu.data.music.playback.store.PlaybackStateStore
import com.yichao.evilgodxu.data.music.playback.store.PlaylistPersistence
import com.yichao.evilgodxu.data.music.playback.store.RecentPlayedStore
import com.yichao.evilgodxu.data.music.playback.store.StartupStateLoader
import com.yichao.evilgodxu.data.music.playback.usb.BitPerfectStatus
import com.yichao.evilgodxu.data.music.metadata.CurrentCoverCache
import com.yichao.evilgodxu.data.music.metadata.MetadataEnricher
import com.yichao.evilgodxu.data.music.metadata.MusicMetadataCache
import com.yichao.evilgodxu.data.music.model.LyricLine
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.data.music.model.PlayMode
import com.yichao.evilgodxu.data.music.model.RecentCover
import com.yichao.evilgodxu.data.music.proxy.ProxySourceStore
import com.yichao.evilgodxu.data.playlist.PlaylistStore
import com.yichao.evilgodxu.data.playlist.albumIdentity
import kotlin.jvm.JvmName
import kotlinx.coroutines.async
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class MusicPlaybackState(
    val appContext: Context,
    private val persistenceScope: CoroutineScope,
    internal val metadataEnricher: MetadataEnricher,
    internal val playlistStore: PlaylistStore,
    internal val proxySourceStore: ProxySourceStore,
    internal val playlistRefresher: PlaylistRefresher,
) {

    companion object {
        // 定时关闭步长与上下限（分钟）
        const val TIMER_STEP_MINUTES = 5
        const val TIMER_MIN_MINUTES = 5
        const val TIMER_MAX_MINUTES = 999
    }

    private val mutableState = MutableStateFlow(0L)

    /** 播放状态任一可观察字段变化时推进，适配器据此重算快照 */
    internal val stateFlow: StateFlow<Long> = mutableState.asStateFlow()

    private fun notifyStateChanged() {
        mutableState.update { it + 1 }
    }

    private fun <T> observed(initial: T) = ObservedVar(initial, ::notifyStateChanged)

    // 冷启动恢复任务去重，多个调用方共享同一任务
    private val restoreMutex = Mutex()
    private var restoreJob: Deferred<Unit>? = null
    internal var shuffleOrderIds: List<Long> = emptyList()
    // 自研播放引擎由服务装配并托管，这里只持有引用
    private val nativeEngineValue = observed<NativePlaybackEngine?>(null)
    internal var nativeEngine: NativePlaybackEngine? by nativeEngineValue
    internal var engineReadyDeferred: CompletableDeferred<NativePlaybackEngine>? = null
    internal var suppressAutoNext = false
    // 引擎事件在主线程分发
    private val engineListener = object : EngineListener {
        override fun onPlaybackStateChanged(state: EnginePlaybackState) {
            handlePlaybackStateChanged(this@MusicPlaybackState, state)
        }

        override fun onPlayWhenReadyChanged(
            playWhenReady: Boolean,
            reason: PlayWhenReadyChangeReason,
        ) {
            syncPlaybackState()
        }

        override fun onCurrentEntryChanged(mediaId: String?, reason: EntryChangeReason) {
            handleCurrentEntryChanged(this@MusicPlaybackState, mediaId, reason)
        }

        // 解码/打开条目/输出失败统一落到失败收尾，界面据此显示错误并停表
        override fun onError(errorCodeName: String, message: String?, cause: Throwable?) {
            val error = cause ?: IllegalStateException("$errorCodeName：${message.orEmpty()}")
            handlePlayerError(this@MusicPlaybackState, error)
        }
    }

    /** 服务建好引擎后接入：挂事件监听、落定播放模式并唤醒等待方 */
    internal fun onEngineReady(engine: NativePlaybackEngine) {
        nativeEngine = engine
        engine.addListener(engineListener)
        val deferred = engineReadyDeferred
            ?: CompletableDeferred<NativePlaybackEngine>().also { engineReadyDeferred = it }
        deferred.complete(engine)
    }

    /** 服务销毁：摘掉引擎引用，下次起播重新拉起服务；仅当仍是同一实例 */
    internal fun onEngineReleased(engine: NativePlaybackEngine? = nativeEngine) {
        if (engine != null && nativeEngine !== engine) return
        nativeEngine = null
        engineReadyDeferred = null
        isPlaying = false
        isPrepared = false
        isAutoMixing = false
        autoMixOverlapActive = false
        autoMixHintLead = false
        autoMixTrackPreview.show(null)
    }

    private val isPlayingValue = observed(false)
    var isPlaying: Boolean by isPlayingValue
    /** 双路重叠中或播放头临近切点的提前提示，供音频信息条提前显示“混音” */
    private val isAutoMixingValue = observed(false)
    var isAutoMixing: Boolean by isAutoMixingValue
        private set
    private var autoMixOverlapActive = false
    private var autoMixHintLead = false

    internal fun setAutoMixingActive(active: Boolean) {
        autoMixOverlapActive = active
        if (!active) autoMixHintLead = false
        isAutoMixing = autoMixOverlapActive || autoMixHintLead
    }

    internal fun setAutoMixHintLead(active: Boolean) {
        autoMixHintLead = active
        isAutoMixing = autoMixOverlapActive || autoMixHintLead
    }
    private val isPreparedValue = observed(false)
    var isPrepared: Boolean by isPreparedValue
    val isPlayerActive: Boolean
        get() = nativeEngine?.let { engine ->
            engine.playWhenReady || engine.isPlaying || engine.playbackState == EnginePlaybackState.BUFFERING
        } ?: false
    var duration: Long
        get() = progress.duration
        set(value) { progress.duration = value }
    var currentPosition: Long
        get() = progress.currentPosition
        set(value) { progress.currentPosition = value }

    // 进度换算由进度跟踪器持有
    val livePositionMs: Long get() = progress.livePositionMs
    val lyricPositionMs: Long get() = progress.lyricPositionMs

    fun toPlayerPosition(absoluteMs: Long): Long = progress.toPlayerPosition(absoluteMs)

    private val persistablePositionMs: Long get() = progress.persistablePositionMs

    private val playlistValue = observed<List<MusicTrack>>(emptyList())
    // 列表版本号，后台排序据此丢弃过期快照
    internal var playlistRevision = 0
    var playlist: List<MusicTrack>
        get() = playlistValue.value
        set(value) {
            playlistValue.value = value
            playlistRevision++
            cachedQueueItems = null
            // 无过滤时默认队列与播放队列同源
            if (queueFilter == null) defaultPlaylist = value
        }
    /** 缓存的播放队列项列表，避免重复构建 */
    private val cachedQueueItemsValue = observed<List<PlaybackQueueItem>?>(null)
    internal var cachedQueueItems: List<PlaybackQueueItem>? by cachedQueueItemsValue
    private val currentIndexValue = observed(-1)
    var currentIndex: Int by currentIndexValue
    internal val autoMixTrackPreview = AutoMixTrackPreview()
    private val currentTrackValue = observed<MusicTrack?>(null)
    var currentTrack: MusicTrack?
        get() = currentTrackValue.value
        set(value) {
            val previous = currentTrackValue.value
            currentTrackValue.value = value
            autoMixTrackPreview.onCurrentTrackChanged(previous, value)
        }

    /** 首页视觉展示曲目：混音预览优先于真实当前曲，不反写播放状态 */
    val displayTrack: MusicTrack?
        get() = autoMixTrackPreview.track?.let { preview ->
            playlist.firstOrNull { it.id == preview.id } ?: preview
        } ?: currentTrack
    val displayTrackSwitchKind: TrackSwitchKind
        get() = autoMixTrackPreview.switchKind(lastSwitchKind)

    /** 歌词跟随展示曲目的源位置：预览期读 B 的混音位置，交接后自动落回引擎当前位置 */
    val displayLyricPositionMs: Long
        get() = if (autoMixTrackPreview.track != null) {
            nativeEngine?.autoMixPreviewPositionMs() ?: lyricPositionMs
        } else {
            lyricPositionMs
        }

    /** 进度条展示位置：预览期取 B 混音位置，交接后立即读引擎实时位置，避开 currentPosition 轮询延迟 */
    val displayPositionMs: Long
        get() = (if (autoMixTrackPreview.track != null) nativeEngine?.autoMixPreviewPositionMs() else null)
            ?: lyricPositionMs

    val displayDurationMs: Long
        get() = displayTrack?.duration?.takeIf { it > 0L } ?: duration

    internal fun setAutoMixPreviewTrack(track: MusicTrack?) = autoMixTrackPreview.show(track)

    // 最近一次切换类型，须与曲目状态同帧写入
    private val lastSwitchKindValue = observed(TrackSwitchKind.Select)
    var lastSwitchKind: TrackSwitchKind by lastSwitchKindValue
        private set
    private val playModeValue = observed(PlayMode.RepeatAll)
    var playMode: PlayMode by playModeValue
    private val errorMsgValue = observed<String?>(null)
    var errorMsg: String? by errorMsgValue
    private val isScanningValue = observed(false)
    var isScanning: Boolean by isScanningValue
    // 元数据补全进行中，曲库分析据此让路
    private val isEnrichingMetadataValue = observed(false)
    var isEnrichingMetadata: Boolean by isEnrichingMetadataValue
    // 外部打开/分享音频的导入进度，界面据此弹出进度对话框
    private val externalImportValue = observed<ExternalImportState>(ExternalImportState.Idle)
    var externalImportState: ExternalImportState by externalImportValue
        internal set

    /** 外部导入进度变化流，供界面收集 */
    val externalImportStateFlow: StateFlow<ExternalImportState> get() = externalImportValue.state

    // 搜索态转发 SearchPanelState
    internal val searchPanel = SearchPanelState()

    /** 搜索面板状态变化流，供观察方订阅 */
    internal val searchPanelState: StateFlow<Long> get() = searchPanel.state

    var returnToPlayerRequested by searchPanel::returnToPlayerRequested
    var searchQuery by searchPanel::searchQuery
    var searchSource by searchPanel::searchSource
    var searchResults by searchPanel::searchResults
    val searchHistory: List<String> get() = searchHistoryStore.entries
    var isSearching by searchPanel::isSearching
    var searchJob by searchPanel::searchJob
    var searchPage by searchPanel::searchPage
    var isLoadingMore by searchPanel::isLoadingMore
    var hasMoreSearchResults by searchPanel::hasMoreSearchResults
    var searchPending by searchPanel::searchPending
    var searchPendingFull by searchPanel::searchPendingFull
    var searchLoadJob by searchPanel::searchLoadJob
    var showSearchResults by searchPanel::showSearchResults
    var pendingSearchResults by searchPanel::pendingSearchResults
    var closeSearchResultsOnReady by searchPanel::closeSearchResultsOnReady
    var qualityPickTrack by searchPanel::qualityPickTrack
    var qualityBusy by searchPanel::qualityBusy
    var qualityError by searchPanel::qualityError
    var pendingQualityPlayTrackId by searchPanel::pendingQualityPlayTrackId
    var losslessUpgradeBusy by searchPanel::losslessUpgradeBusy
    var losslessUpgradeError by searchPanel::losslessUpgradeError
    var losslessUpgradeCandidates by searchPanel::losslessUpgradeCandidates
    var isLosslessUpgradeSearching by searchPanel::isLosslessUpgradeSearching
    var losslessUpgradeSource by searchPanel::losslessUpgradeSource
    var coverCandidates by searchPanel::coverCandidates
    var isCoverSearching by searchPanel::isCoverSearching
    var localCoverCandidates by searchPanel::localCoverCandidates
    var lyricsCandidates by searchPanel::lyricsCandidates
    var lyricsCandidateFeatures by searchPanel::lyricsCandidateFeatures
    var lyricsCandidateProbeToken by searchPanel::lyricsCandidateProbeToken
    var isLyricsSearching by searchPanel::isLyricsSearching
    var isLyricsRefreshing by searchPanel::isLyricsRefreshing
    var lyricsRefreshError by searchPanel::lyricsRefreshError
    var lyricsRefreshSource by searchPanel::lyricsRefreshSource
    var coverRefreshSource by searchPanel::coverRefreshSource
    var metadataFillCandidates by searchPanel::metadataFillCandidates
    var isMetadataFillSearching by searchPanel::isMetadataFillSearching
    var metadataFillSource by searchPanel::metadataFillSource

    suspend fun removeUnavailableExternalTracks(context: Context) {
        playlistRemoval.removeUnavailableExternalTracks(context)
    }

    // 缓存下载中的曲目，切歌清理时保留
    val cacheInProgressIds: MutableSet<Long> =
        java.util.Collections.synchronizedSet(mutableSetOf())

    // 在线缓存入库会把当前曲目迁到新的本地条目，引擎时间线仍持旧 mediaId，
    // 留旧→新映射供增益参数读取时仍能定位到已写标签的本地文件
    private val migratedTrackIds = java.util.concurrent.ConcurrentHashMap<Long, Long>()

    /** 记下在线缓存完成后当前曲目由旧 id 迁到本地条目 id */
    internal fun rememberMigratedTrack(oldId: Long, newId: Long) {
        if (oldId != newId) migratedTrackIds[oldId] = newId
    }

    /** 按引擎 mediaId 找曲目；缓存迁移后的旧 id 经映射落到本地条目 */
    internal fun trackForMediaId(mediaId: String): MusicTrack? {
        val id = mediaId.toLongOrNull() ?: return null
        migratedTrackIds[id]?.let { migratedId ->
            playlist.firstOrNull { it.id == migratedId }?.let { return it }
            currentTrack?.takeIf { it.id == migratedId }?.let { return it }
        }
        return playlist.firstOrNull { it.id == id } ?: currentTrack?.takeIf { it.id == id }
    }

    fun removeTrack(trackId: Long, advanceToNext: Boolean = false) {
        playlistRemoval.remove(trackId, advanceToNext)
    }

    suspend fun deleteSongPermanently(context: Context, track: MusicTrack) {
        playlistRemoval.deleteSongPermanently(context, track)
    }

    // 音频链路状态归 audioSignal
    private val audioSignal = AudioSignalPathState(
        scope = { playbackScope },
        context = { appContext },
        currentTrack = { currentTrack },
    )

    var audioSignalPathFormat by audioSignal::audioSignalPathFormat
    var audioSignalPathTrackId by audioSignal::audioSignalPathTrackId
    var audioSignalPathSourceUri by audioSignal::audioSignalPathSourceUri

    var usbExclusiveRoute by audioSignal::usbExclusiveRoute

    var usbExclusiveClaimed by audioSignal::usbExclusiveClaimed

    var audioDecoderName by audioSignal::audioDecoderName

    var audioDecodedSpec by audioSignal::audioDecodedSpec

    /** 输出规格，采样率已校正为设备真实输出速率，供面板展示 */
    val audioOutputSpec: AudioStreamSpec?
        get() = audioSignal.outputStreamSpec

    /** 转交输出侧上报的原始规格，校正留给读取侧 */
    fun recordOutputSpec(spec: AudioStreamSpec) = audioSignal.recordOutputSpec(spec)

    /** 位完美核验结论与证据：原因、时钟核验、负载审计、传输丢失统计 */
    val bitPerfectStatus: BitPerfectStatus
        get() = audioSignal.bitPerfectStatus

    fun recordBitPerfectStatus(status: BitPerfectStatus) =
        audioSignal.recordBitPerfectStatus(status)

    var audioFault by audioSignal::audioFault

    /** 链路读数变化流，供观察方订阅 */
    internal val audioSignalState: StateFlow<AudioSignalState> get() = audioSignal.state

    /** 拆流后清空链路读数 */
    internal fun clearChainReadings() = audioSignal.clearChainReadings()

    /** 当前输出设备，供信息条标注 */
    val outputDevice: AudioOutputDevice
        get() = audioSignal.outputDevice

    var exclusiveVolumeStep by audioSignal::exclusiveVolumeStep
    var setExclusiveVolumeStep by audioSignal::setExclusiveVolumeStep
    var exclusiveVolumeMinStep by audioSignal::exclusiveVolumeMinStep
    var exclusiveVolumeMaxStep by audioSignal::exclusiveVolumeMaxStep
    internal var exclusiveVolumeScale by audioSignal::exclusiveVolumeScale

    private val likedIdsValue = observed<Set<Long>>(emptySet())
    var likedIds: Set<Long> by likedIdsValue

    internal val recentPlayedStore = RecentPlayedStore(
        context = appContext,
        scope = persistenceScope,
    )
    internal val searchHistoryStore = SearchHistoryStore(
        context = appContext,
        scope = persistenceScope,
    )
    // 写协程在主线程，待写值只由界面改，无需加锁
    internal val searchSourceStore = SearchSourceStore(
        scope = { playbackScope },
        context = { appContext },
    )
    private val playlistPersistence = PlaylistPersistence(
        context = appContext,
        scope = persistenceScope,
    )
    internal val startupStateLoader = StartupStateLoader(
        searchHistoryStore = searchHistoryStore,
        recentPlayedStore = recentPlayedStore,
        playlistPersistence = playlistPersistence,
        proxySourceStore = proxySourceStore,
    )
    // 冷启动恢复由 PlaybackRestorer 编排
    private val restorer by lazy { PlaybackRestorer(this) }
    internal val backgroundColors = BackgroundColorMemory(
        scope = { playbackScope },
        context = { appContext },
        currentTrackUri = { currentTrack?.audioUri },
        onCurrentTrackColorsChanged = { persistBootMirror() },
    )
    internal val artworkCache = ArtworkCacheController(
        scope = { playbackScope },
        context = { appContext },
        currentTrack = { currentTrack },
        nextTrack = { adjacentPlaybackTrack(forward = true) },
        previousTrack = { adjacentPlaybackTrack(forward = false) },
        libraryTracks = { libraryTracks },
        colorMemory = backgroundColors,
    )

    /** 相邻曲目：随机按 next/previous，插队优先 */
    private fun adjacentPlaybackTrack(forward: Boolean): MusicTrack? {
        if (nativeEngine == null) return null
        if (forward) {
            playNext.tracks.firstOrNull()?.let { return it }
        }
        val index = if (forward) nextIndex() else previousIndex()
        return playlist.getOrNull(index)
    }
    // 封面缓存作废归 coverCache
    internal val coverCache = CoverCacheInvalidator(
        context = { appContext },
        colorMemory = backgroundColors,
    )
    // 封面写入后自增，触发强制重载
    val coverRevision: Int get() = coverCache.coverRevision
    val coverRevisionFlow: StateFlow<Int> get() = coverCache.revision
    // 音量增益开关设置值，引擎线程按条目读标签时据此折算
    @Volatile
    internal var volumeGainSwitchOn = false

    /** 自动过渡内存开关：由服务从 DataStore 同步，播放泵在引擎线程直读，关闭即停止新的重叠 */
    @Volatile
    internal var autoTransitionSwitchOn = false

    internal fun setAutoTransitionEnabled(enabled: Boolean) {
        autoTransitionSwitchOn = enabled
        nativeEngine?.wake()
    }

    /** 把音量增益开关落到引擎：全量作废已落定参数，当前条目立即按新开关重读标签 */
    internal fun setVolumeGainEnabled(enabled: Boolean) {
        if (volumeGainSwitchOn == enabled) return
        volumeGainSwitchOn = enabled
        nativeEngine?.invalidateGains()
    }

    /** 增益标签被批量改写后作废缓存，当前曲目按新值生效 */
    internal fun invalidateReplayGainTags() {
        nativeEngine?.invalidateGains()
    }

    internal val progress = PlaybackProgressTracker(
        scope = { playbackScope },
        engine = { nativeEngine },
        currentTrack = { currentTrack },
        isPrepared = { isPrepared },
        isPlaying = { isPlaying },
        onPeriodicPersist = { persistState() },
        recentPlayedStore = recentPlayedStore,
    )

    /** 进度读数变化流，供观察方订阅 */
    internal val progressState: StateFlow<PlaybackProgressState> get() = progress.state

    // 回卷检测与进度持久化由进度跟踪器持有

    val recentPlayedIds: List<Long> get() = recentPlayedStore.ids

    /** 搜索历史变化流，供观察方订阅 */
    val searchHistoryState: StateFlow<List<String>> get() = searchHistoryStore.state

    // 默认队列过滤来源，null 为不过滤
    private val queueFilterValue = observed<PlaylistSource?>(null)
    var queueFilter: PlaylistSource? by queueFilterValue
    // 面板浏览态：true 显示队列，false 显示来源
    private val viewedFollowsQueueValue = observed(true)
    var viewedFollowsQueue: Boolean by viewedFollowsQueueValue
        private set
    // 面板浏览的歌单来源，null 为默认列表
    private val viewedSourceValue = observed<PlaylistSource?>(null)
    var viewedSource: PlaylistSource? by viewedSourceValue
        private set
    // 排序规则，仅作用于默认全量列表
    private val playlistSortFieldValue = observed(PlaylistSortField.DEFAULT)
    var playlistSortField: PlaylistSortField by playlistSortFieldValue
    private val playlistSortDescendingValue = observed(false)
    var playlistSortDescending: Boolean by playlistSortDescendingValue
    // 默认播放队列本体，过滤只作用于播放结果
    private val defaultPlaylistValue = observed<List<MusicTrack>>(emptyList())
    var defaultPlaylist: List<MusicTrack> by defaultPlaylistValue
    // 全量库，过滤期间仍保持完整
    val libraryTracks: List<MusicTrack>
        get() = defaultPlaylist

    // 浏览歌单只改面板展示，不动播放队列
    fun viewPlaylist(source: PlaylistSource?) {
        if (source == null && queueFilter == null) {
            followPlaybackQueue()
            return
        }
        viewedFollowsQueue = false
        viewedSource = source
        persistPlaylist()
    }

    // 恢复面板浏览态：无过滤时浏览默认等价于跟随队列
    internal fun applyRestoredViewedState(followsQueue: Boolean, source: PlaylistSource?) {
        viewedFollowsQueue = followsQueue || (source == null && queueFilter == null)
        viewedSource = if (viewedFollowsQueue) null else source
    }

    fun followPlaybackQueue() {
        if (viewedFollowsQueue) return
        viewedFollowsQueue = true
        viewedSource = null
        persistPlaylist()
    }

    // 记录完整播放，并清理超出窗口的旧记录
    fun recordPlayed(trackId: Long) {
        recentPlayedStore.record(trackId)
    }

    // 手动移除常听记录，期间不再自动收录
    fun removeFromRecentPlayed(trackId: Long) {
        recentPlayedStore.remove(trackId)
    }

    // 插队队列由 PlayNextQueue 持有
    internal val playNext = PlayNextQueue()

    // 曲末暂停开关的下发口，队列非空即停在曲末等接管
    internal var playNextHoldChanged: ((Boolean) -> Unit)? = null

    internal fun syncPlayNextHold() {
        playNextHoldChanged?.invoke(playNext.tracks.isNotEmpty())
    }
    // 队列编辑由 PlaylistEditor 承担
    internal val playlistEditor by lazy { PlaylistEditor(this) }
    // 曲目移除交给移除控制器
    internal val playlistRemoval by lazy { PlaylistRemovalController(this) }
    // 待接入队列起播位置，null 为无；等当前曲播完再接
    @Volatile
    internal var pendingQueueStartIndex: Int? = null

    // 曲目是否已在下一首播放队列
    fun isInPlayNext(trackId: Long): Boolean = playNext.isIn(trackId)

    // 切换下一首播放：在队列则取消，否则加入
    fun togglePlayNext(track: MusicTrack) {
        playNext.toggle(track)
        syncPlayNextHold()
    }

    // 手动切歌时清空插队队列
    fun clearPlayNextQueue() {
        playNext.clear()
        syncPlayNextHold()
    }

    /** 记下本次曲目切换类型，须与曲目状态同帧写入 */
    internal fun beginTrackSwitch(kind: TrackSwitchKind) {
        lastSwitchKind = kind
    }

    // 定时关闭归 sleepTimer
    internal val sleepTimer = SleepTimerController(
        isPlaying = { isPlaying },
        disableLoopForStop = {
            nativeEngine?.let { engine ->
                engine.setCycleMode(TimelineRepeatMode.OFF)
            }
        },
        restorePlaybackMode = { nativeEngine?.let { applyPlaybackMode(it, playMode) } },
        onCountdownFinished = ::onSleepTimerCountdownFinished,
    )
    var timerMinutes by sleepTimer::timerMinutes
    var timerRemaining by sleepTimer::timerRemaining

    /** 定时读数变化流，供观察方订阅 */
    internal val sleepTimerState: StateFlow<SleepTimerState> get() = sleepTimer.state
    var onSleepTimerFinished by sleepTimer::onSleepTimerFinished

    // 播放控制作用域，用于自动下一首
    private val playbackJob = SupervisorJob()
    val playbackScope = CoroutineScope(playbackJob + Dispatchers.Main)

    // 歌词时间轴由 LyricTimeline 持有
    internal val lyricTimeline = LyricTimeline()

    fun seedLyricPosition(trackId: Long?): Long {
        return lyricTimeline.seed(trackId, displayLyricPositionMs)
    }

    // 每轮回写当前进度，供界面重建续推
    fun recordLyricPosition(trackId: Long?, positionMs: Long) {
        lyricTimeline.record(trackId, positionMs)
    }
    // 防止手动与自动切歌并发
    val playTrackMutex = Mutex()

    suspend fun restoreSavedState(context: Context) {
        // 首个调用方恢复，其余共享同一任务
        val job = restoreMutex.withLock {
            restoreJob ?: playbackScope.async { doRestoreSavedState(context.applicationContext) }
                .also { restoreJob = it }
        }
        job.await()
    }

    private suspend fun doRestoreSavedState(context: Context) {
        // 读取与应用由 PlaybackRestorer 承担
        restorer.restore(context)
    }

    // 源格式预读归 audioSignal
    fun recordSourceBitDepthBeforePlayback(track: MusicTrack) =
        audioSignal.recordSourceBitDepthBeforePlayback(track)

    /** 按 id 取已知源位深；换曲重配时当前曲目尚未推进 */
    fun bitDepthOfTrack(trackId: Long): Int? = audioSignal.bitDepthOfTrack(trackId)

    // 预读源格式入档，供配置期定档
    fun preloadSourceFormat(track: MusicTrack) = audioSignal.preloadSourceFormat(track)

    // 未播放时预读当前曲目格式，供信息条展示
    fun refreshIdleTrackFormatInfo(context: Context) =
        audioSignal.refreshIdleTrackFormatInfo(context)

    // 缓存完成后以本地文件补齐格式信息
    fun refreshTrackFormatInfoFromLocal(context: Context) =
        audioSignal.refreshTrackFormatInfoFromLocal(context)

    // 回前台校正音频信息，错配则重读
    fun reconcileTrackFormatInfo(context: Context) =
        audioSignal.reconcileTrackFormatInfo(context)

    // 格式信息是否对应当前曲目与音源
    val isAudioSignalPathCurrent: Boolean
        get() = audioSignal.isCurrentForCurrentTrack

    /** 当前曲目源位深，归属不符视为未读到 */
    val currentSourceBitDepth: Int?
        get() = audioSignalPathFormat?.takeIf { isAudioSignalPathCurrent }?.bitDepth

    fun persistPlaylist() {
        // 偏好合并后一次落盘
        playlistPersistence.persist(
            PlaylistPersistence.Snapshot(
                tracks = playlist,
                source = queueFilter,
                defaultPlaylist = defaultPlaylist,
                followsQueue = viewedFollowsQueue,
                viewedSource = viewedSource,
                sortField = playlistSortField,
                sortDescending = playlistSortDescending,
            )
        )
    }

    fun addSearchHistory(query: String) {
        searchHistoryStore.add(query)
    }

    fun removeSearchHistory(query: String) {
        searchHistoryStore.remove(query)
    }

    fun clearSearchHistory() {
        searchHistoryStore.clear()
    }

    var pendingSavedUri: String? = null
    var pendingResumePosition: Long = 0L
    // 背景取色归 backgroundColors，界面经其 state 流读取

    // 续播锚点：-1 表示真实切歌，过渡回调复位进度
    internal var resumeAnchorPosition: Long = -1L

    // 锚点归属曲目；无损升级换源时防旧回调提前消费
    internal var resumeAnchorTrackId: Long = -1L

    fun persistState() {
        val track = currentTrack ?: return
        playbackStateStore.persist(track.audioUri, persistablePositionMs, playMode.ordinal)
        persistBootMirror()
    }

    // 播放状态快照归 playbackStateStore
    internal val playbackStateStore = PlaybackStateStore(
        scope = { playbackScope },
        context = { appContext },
    )
    // 启动镜像：轻量副本只服务首帧
    private val bootMirrorStore = BootMirrorStore(
        scope = { playbackScope },
        context = { appContext },
    )

    /** 是否有可预置的启动镜像；首启动没有 */
    fun hasBootMirror(context: Context): Boolean = bootMirrorStore.has(context)

    /** 落盘本轮扫描的曲库签名 */
    suspend fun writeLibrarySignature(signature: String) {
        playlistPersistence.writeLibrarySignature(signature)
    }

    /** 上次扫描的曲库签名，空表示从未扫完 */
    suspend fun readLibrarySignature(): String? = playlistPersistence.readLibrarySignature()

    /** 同步读取启动镜像并预置首帧状态，只可在冷启动主线程调用一次 */
    fun seedFromBootMirror(context: Context) {
        val snapshot = bootMirrorStore.read(context) ?: return
        val track = snapshot.track
        // 首帧列表未恢复，下标先置 -1
        currentIndex = -1
        currentTrack = track
        currentPosition = snapshot.position
        duration = track.duration
        playMode = PlayMode.entries.getOrElse(snapshot.modeOrdinal) { PlayMode.RepeatAll }
        snapshot.colorUri?.let { backgroundColors.adopt(it, snapshot.colors) }
        pendingSavedUri = track.audioUri
        pendingResumePosition = currentPosition
        // 歌词与封面要读盘解码，交给播放作用域；首帧先用镜像取色铺底
        playbackScope.launch {
            CurrentCoverCache.load(context, track.audioUri)
            val lines = withContext(Dispatchers.IO) { readSeedLyrics(context, track) }
            if (lines.isEmpty()) return@launch
            // 期间可能已被恢复流程换掉曲目，只在同曲且仍无歌词时回填
            currentTrack?.takeIf { it.audioUri == track.audioUri && it.lyricLines.isEmpty() }
                ?.let { currentTrack = it.copy(lyricLines = lines) }
        }
    }

    // 镜像里的歌词随首帧读出，须与补全路径一致应用手动偏移
    private fun readSeedLyrics(context: Context, track: MusicTrack): List<LyricLine> =
        track.lyricCachePath
            .takeIf { MusicMetadataCache.isValid(context, it) }
            ?.let { MusicMetadataCache.loadLyrics(context, it) }
            ?.let { if (track.lyricOffsetMs != 0L) MusicMetadataCache.shiftLyrics(it, track.lyricOffsetMs) else it }
            .orEmpty()

    // 同步落盘启动镜像，供下次首帧取用
    private fun persistBootMirror() {
        val track = currentTrack ?: return
        bootMirrorStore.write(
            track = track,
            position = persistablePositionMs,
            modeOrdinal = playMode.ordinal,
            colorUri = backgroundColors.uri.orEmpty(),
            colors = backgroundColors.colors,
        )
    }

    // 播放器空闲时才真正释放
    fun releaseIfIdle() {
        if (!isPlayerActive) softRelease()
    }

    fun softRelease() {
        progress.stopTicker()
        persistState()
        currentTrack?.let { track ->
            pendingSavedUri = track.audioUri
            pendingResumePosition = persistablePositionMs
        }
        // 清掉未消费的续播锚点
        resumeAnchorPosition = -1L
        resumeAnchorTrackId = -1L
        nativeEngine?.let { engine ->
            engine.pause()
            engine.stop()
        }
        nativeEngine = null
        engineReadyDeferred = null
        // 释放后停掉服务，下次起播重新拉起
        appContext.stopService(Intent(appContext, com.yichao.evilgodxu.service.MusicPlaybackService::class.java))
        isPlaying = false
        isPrepared = false
        // 释放后复位单调基准
        progress.resetMonotonicBaseline()
    }

    fun release() {
        progress.stopTicker()
        persistState()
        currentTrack?.let { track ->
            pendingSavedUri = track.audioUri
            pendingResumePosition = persistablePositionMs
        }
        // 清掉未消费的续播锚点
        resumeAnchorPosition = -1L
        resumeAnchorTrackId = -1L
        val engine = nativeEngine
        engine?.pause()
        engine?.stop()
        nativeEngine = null
        engineReadyDeferred = null
        appContext.stopService(Intent(appContext, com.yichao.evilgodxu.service.MusicPlaybackService::class.java))
        // 进度归零并作废歌词时间轴
        progress.reset()
        lyricTimeline.invalidate()
        isPlaying = false
        isPrepared = false
        errorMsg = null
        stopTimer()
    }

    // 定时关闭收尾：播完落到下一首，退出前先落盘
    private fun onSleepTimerCountdownFinished(songFinished: Boolean) {
        if (songFinished) adoptNextTrackAfterFinish()
        release()
        playbackScope.launch {
            // 退出会终止进程，先把续播目标落盘
            playbackStateStore.inFlightWrite?.join()
            bootMirrorStore.inFlightWrite?.join()
            onSleepTimerFinished?.invoke()
        }
    }

    // 当前曲目落到下一首，列表仅一首时不动
    private fun adoptNextTrackAfterFinish() {
        val next = nextIndex()
        val track = playlist.getOrNull(next) ?: return
        if (track.id == currentTrack?.id) return
        currentIndex = next
        currentTrack = track
        currentPosition = 0L
        duration = track.duration
        isPlaying = false
        isPrepared = false
    }

    // 启动定时关闭（分钟）：播完当前整曲即停并退出
    fun startTimer(minutes: Int) {
        sleepTimer.start(minutes)
    }

    fun stopTimer() {
        sleepTimer.stop()
    }

    // 编辑操作由 PlaylistEditor 承担
    fun sortPlaylistForDefaultOrder(tracks: List<MusicTrack>): List<MusicTrack> =
        playlistEditor.sortForDefaultOrder(tracks)

    fun sortByActiveRule(tracks: List<MusicTrack>): List<MusicTrack> =
        playlistEditor.sortByActiveRule(tracks)

    fun applyDefaultPlaylist(sorted: List<MusicTrack>) {
        playlistEditor.applyDefaultPlaylist(sorted)
    }

    fun setPlaylistSort(field: PlaylistSortField, descending: Boolean) {
        playlistEditor.setSort(field, descending)
    }

    fun toggleFavorite(trackId: Long) {
        playlistEditor.toggleFavorite(trackId)
    }

    fun reorderPlaylist(ordered: List<MusicTrack>) {
        playlistEditor.reorder(ordered)
    }

    /** 替换曲目元数据并重绑专辑身份，避免曲目留在旧专辑 */
    fun updateTrack(updated: MusicTrack) {
        playlistEditor.updateTrack(withAlbumIdentity(updated))
    }

    // 专辑名变过才重绑，改前名字取自库内当前值
    private fun withAlbumIdentity(updated: MusicTrack): MusicTrack {
        val current = libraryTracks.firstOrNull { it.id == updated.id } ?: return updated
        if (current.albumName.trim() == updated.albumName.trim()) return updated
        return updated.copy(albumId = albumIdentity(libraryTracks, updated.albumName))
    }

    suspend fun migrateTrackId(oldId: Long, newId: Long) {
        playlistEditor.migrateTrackId(oldId, newId)
    }

    fun batchUpdateTracks(updates: List<MusicTrack>, persist: Boolean = true) {
        playlistEditor.batchUpdate(updates, persist)
    }

    // 按需补全单曲封面/歌词，幂等且可见项触发
    fun requestMetadata(track: MusicTrack?) {
        if (track == null) return
        playbackScope.launch {
            metadataEnricher.ensureMetadata(appContext, this@MusicPlaybackState, track)
        }
    }

    fun renameTrackMetadata(renamed: MusicTrack) {
        updateTrack(renamed)
    }

    // 微调歌词时间，正值延后
    fun adjustLyricsOffset(stepMs: Long) {
        val track = currentTrack ?: return
        if (track.lyricLines.isEmpty()) return
        val shifted = MusicMetadataCache.shiftLyrics(track.lyricLines, stepMs)
        updateTrack(track.copy(lyricLines = shifted, lyricOffsetMs = track.lyricOffsetMs + stepMs))
    }

    fun syncPlaybackState() {
        val engine = nativeEngine ?: return
        val playbackState = engine.playbackState
        val isActive = playbackState == EnginePlaybackState.READY ||
            playbackState == EnginePlaybackState.BUFFERING
        val mediaId = engine.currentMediaId?.toLongOrNull()
        val index = mediaId?.let { id -> playlist.indexOfFirst { it.id == id } } ?: -1
        if (index >= 0) {
            currentIndex = index
            currentTrack = playlist[index]
        }
        progress.syncFromEngine(isActive)
        // 播放意图只由引擎事件维护，轮询不回写
        isPlaying = engine.isPlaying
    }

    internal fun calculateIndex(direction: Int, repeatOne: Boolean, from: Int = currentIndex): Int {
        if (playlist.isEmpty()) return -1
        // 当前曲目不在队列内时，下一首取首曲、上一首取末曲
        if (from !in playlist.indices) {
            return if (direction < 0) playlist.lastIndex else 0
        }
        return when {
            playMode == PlayMode.RepeatOne && repeatOne -> from
            playMode == PlayMode.Shuffle -> {
                if (playlist.size == 1) 0
                else {
                    // 已展开随机环时沿环走，保证与时间线里的自然接续一致；否则随机取另一首
                    val fromId = playlist.getOrNull(from)?.id
                    val order = shuffleOrderIds
                    val pos = if (fromId != null) order.indexOf(fromId) else -1
                    val nextId = if (pos >= 0 && order.size == playlist.size) {
                        order[(pos + direction + order.size) % order.size]
                    } else {
                        null
                    }
                    nextId?.let { id -> playlist.indexOfFirst { it.id == id } }?.takeIf { it >= 0 }
                        ?: playlist.indices.filter { it != from }.random()
                }
            }
            direction < 0 -> (from - 1 + playlist.size) % playlist.size
            else -> (from + 1) % playlist.size
        }
    }

    internal fun autoNextIndex(): Int = calculateIndex(direction = 1, repeatOne = true)

    fun nextIndex(): Int = calculateIndex(direction = 1, repeatOne = false)

    fun previousIndex(): Int = calculateIndex(direction = -1, repeatOne = false)

    // UI 状态写入口，@JvmName 避开 setter
    @JvmName("updatePlayMode")
    fun setPlayMode(mode: PlayMode) {
        if (playMode == mode) return
        val previous = playMode
        playMode = mode
        // 进出随机：时间线要按随机环重排（随机顺序由队列层在进入时间线前展开）
        if ((previous == PlayMode.Shuffle) != (mode == PlayMode.Shuffle)) {
            val engine = nativeEngine
            val track = currentTrack
            if (engine != null && track != null) {
                if (mode == PlayMode.Shuffle) shuffleOrderIds = emptyList()
                val autoPlay = engine.playWhenReady
                val index = currentIndex
                playbackScope.launch {
                    playTrackAt(
                        appContext,
                        this@MusicPlaybackState,
                        index,
                        autoPlay = autoPlay,
                        clearQueue = false,
                        switchKind = TrackSwitchKind.Select,
                    )
                }
            }
        }
    }
    // 切换播放模式：同步 native 引擎并落盘
    fun selectPlayMode(mode: PlayMode) {
        setPlayMode(mode)
        nativeEngine?.let { engine ->
            applyPlaybackMode(engine, playMode)
        }
        persistState()
    }
    @JvmName("updateSearchResultsVisible")
    fun setSearchResultsVisible(visible: Boolean) { showSearchResults = visible }
    @JvmName("updateSearchQuery")
    fun setSearchQuery(query: String) { searchQuery = query }
    @JvmName("updateSearchSource")
    fun setSearchSource(source: MusicSearchSource) {
        if (searchSource == source) return
        searchSource = source
        // 选择跨进程留存
        searchSourceStore.persist(source)
    }
    @JvmName("updateLocalCoverCandidates")
    fun setLocalCoverCandidates(candidates: List<RecentCover>) { localCoverCandidates = candidates }
    @JvmName("updateCoverCandidates")
    fun setCoverCandidates(candidates: List<NeteaseSongSearchResult>) { coverCandidates = candidates }
    @JvmName("updateLyricsCandidates")
    fun setLyricsCandidates(candidates: List<NeteaseSongSearchResult>) {
        lyricsCandidates = candidates
        if (candidates.isEmpty()) {
            lyricsCandidateFeatures = emptyMap()
            lyricsCandidateProbeToken++
        }
    }
    @JvmName("updateLyricsRefreshError")
    fun setLyricsRefreshError(error: String?) { lyricsRefreshError = error }
    @JvmName("updateLyricsRefreshSource")
    fun setLyricsRefreshSource(source: MusicSearchSource) { lyricsRefreshSource = source }
    @JvmName("updateCoverRefreshSource")
    fun setCoverRefreshSource(source: MusicSearchSource) { coverRefreshSource = source }
    @JvmName("updateErrorMsg")
    fun setErrorMsg(message: String?) { errorMsg = message }
    @JvmName("updateTimerMinutes")
    fun setTimerMinutes(minutes: Int) {
        sleepTimer.setMinutes(minutes)
    }
    @JvmName("updateCurrentPosition")
    fun setCurrentPosition(position: Long) {
        // 拖动是真实跳变，复位基准并作废歌词时间轴
        progress.seekTo(position)
        lyricTimeline.invalidate()
    }
}
