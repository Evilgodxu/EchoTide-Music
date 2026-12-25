package com.yichao.evilgodxu.data.music.playback.search
import com.yichao.evilgodxu.data.music.api.MusicQuality
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.data.music.model.RecentCover
import com.yichao.evilgodxu.data.music.panel.LyricsCandidateFeatures
import com.yichao.evilgodxu.data.music.playback.state.ObservedVar
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** 试播逐档上下文：目标曲目与尚未尝试的档位 */
internal data class OnlineQualityAttempt(
    val target: NeteaseSongSearchResult,
    val remaining: List<MusicQuality>,
)

/** 首页搜索与在线匹配的界面状态，含协程句柄 */
internal class SearchPanelState {

    private val mutableRevision = MutableStateFlow(0L)

    /** 任一会触发界面刷新的字段变化时推进，适配器据此重算快照 */
    val state: StateFlow<Long> = mutableRevision.asStateFlow()

    private fun notifyStateChanged() {
        mutableRevision.update { it + 1 }
    }

    private fun <T> observed(initial: T) = ObservedVar(initial, ::notifyStateChanged)

    private val searchQueryValue = observed("")
    var searchQuery: String by searchQueryValue
    private val searchSourceValue = observed(MusicSearchSource.NETEASE)
    var searchSource: MusicSearchSource by searchSourceValue
    private val searchResultsValue = observed<List<NeteaseSongSearchResult>>(emptyList())
    var searchResults: List<NeteaseSongSearchResult> by searchResultsValue
    private val isSearchingValue = observed(false)
    var isSearching: Boolean by isSearchingValue
    // 搜索协程句柄，新搜索取消旧任务
    var searchJob: Job? = null
    // 分页：已加载页数、加载中、是否还有更多
    private val searchPageValue = observed(0)
    var searchPage: Int by searchPageValue
    private val isLoadingMoreValue = observed(false)
    var isLoadingMore: Boolean by isLoadingMoreValue
    private val hasMoreSearchResultsValue = observed(true)
    var hasMoreSearchResults: Boolean by hasMoreSearchResultsValue
    // 代理音源全量缓冲，本地按页切分
    private val searchPendingValue = observed<List<NeteaseSongSearchResult>>(emptyList())
    var searchPending: List<NeteaseSongSearchResult> by searchPendingValue
    // 首次请求是否拉满，缓冲耗尽后继续请求
    private val searchPendingFullValue = observed(false)
    var searchPendingFull: Boolean by searchPendingFullValue
    // 加载更多句柄，新搜索取消
    var searchLoadJob: Job? = null
    private val showSearchResultsValue = observed(false)
    var showSearchResults: Boolean by showSearchResultsValue
    private val pendingSearchResultsValue = observed<List<NeteaseSongSearchResult>>(emptyList())
    var pendingSearchResults: List<NeteaseSongSearchResult> by pendingSearchResultsValue
    private val closeSearchResultsOnReadyValue = observed(false)
    var closeSearchResultsOnReady: Boolean by closeSearchResultsOnReadyValue
    // 起播成功后回到播放页的一次性请求，首页消费后复位
    private val returnToPlayerRequestedValue = observed(false)
    var returnToPlayerRequested: Boolean by returnToPlayerRequestedValue
    // 音质选择对话框状态，非空即显示
    private val qualityPickTrackValue = observed<NeteaseSongSearchResult?>(null)
    var qualityPickTrack: NeteaseSongSearchResult? by qualityPickTrackValue
    // 音质尝试中，阻止重复点击
    private val qualityBusyValue = observed(false)
    var qualityBusy: Boolean by qualityBusyValue
    // 最近一次音质失败提示，保留对话框
    private val qualityErrorValue = observed<String?>(null)
    var qualityError: String? by qualityErrorValue
    // 试播曲目 ID，READY 后清空
    private val pendingQualityPlayTrackIdValue = observed<Long?>(null)
    var pendingQualityPlayTrackId: Long? by pendingQualityPlayTrackIdValue
    // 试播逐档：目标曲目与尚未尝试的档位，播放失败后据此换档续试
    var qualityAttempt: OnlineQualityAttempt? = null
    // 首次试播发起的封面字节/增强歌词任务，换档续试沿用同一份内嵌进新档文件
    var qualityCoverJob: Deferred<ByteArray?>? = null
    var qualityLyricsJob: Deferred<String?>? = null
    // 续档协程句柄，重复的失败回调不再触发换档
    var qualityRetryJob: Job? = null
    // 无损升级进行中，阻止重复触发
    private val losslessUpgradeBusyValue = observed(false)
    var losslessUpgradeBusy: Boolean by losslessUpgradeBusyValue
    // 最近一次无损升级失败提示
    private val losslessUpgradeErrorValue = observed<String?>(null)
    var losslessUpgradeError: String? by losslessUpgradeErrorValue
    // 无损升级候选（在线原曲）
    private val losslessUpgradeCandidatesValue = observed<List<NeteaseSongSearchResult>>(emptyList())
    var losslessUpgradeCandidates: List<NeteaseSongSearchResult> by losslessUpgradeCandidatesValue
    private val isLosslessUpgradeSearchingValue = observed(false)
    var isLosslessUpgradeSearching: Boolean by isLosslessUpgradeSearchingValue
    private val losslessUpgradeSourceValue = observed(MusicSearchSource.NETEASE)
    var losslessUpgradeSource: MusicSearchSource by losslessUpgradeSourceValue
    private val coverCandidatesValue = observed<List<NeteaseSongSearchResult>>(emptyList())
    var coverCandidates: List<NeteaseSongSearchResult> by coverCandidatesValue
    private val isCoverSearchingValue = observed(false)
    var isCoverSearching: Boolean by isCoverSearchingValue
    private val localCoverCandidatesValue = observed<List<RecentCover>>(emptyList())
    var localCoverCandidates: List<RecentCover> by localCoverCandidatesValue
    private val lyricsCandidatesValue = observed<List<NeteaseSongSearchResult>>(emptyList())
    var lyricsCandidates: List<NeteaseSongSearchResult> by lyricsCandidatesValue
    // 候选歌词能力标签，按「来源:id」索引；探测完成一项写入一项
    private val lyricsCandidateFeaturesValue = observed<Map<String, LyricsCandidateFeatures>>(emptyMap())
    var lyricsCandidateFeatures: Map<String, LyricsCandidateFeatures> by lyricsCandidateFeaturesValue
    // 探测令牌：新的搜索或清空候选都会递增，过期探测结果直接丢弃
    private val lyricsCandidateProbeTokenValue = observed(0)
    var lyricsCandidateProbeToken: Int by lyricsCandidateProbeTokenValue
    private val isLyricsSearchingValue = observed(false)
    var isLyricsSearching: Boolean by isLyricsSearchingValue
    private val isLyricsRefreshingValue = observed(false)
    var isLyricsRefreshing: Boolean by isLyricsRefreshingValue
    private val lyricsRefreshErrorValue = observed<String?>(null)
    var lyricsRefreshError: String? by lyricsRefreshErrorValue
    // 歌词/封面刷新来源，切换即重搜
    private val lyricsRefreshSourceValue = observed(MusicSearchSource.NETEASE)
    var lyricsRefreshSource: MusicSearchSource by lyricsRefreshSourceValue
    private val coverRefreshSourceValue = observed(MusicSearchSource.NETEASE)
    var coverRefreshSource: MusicSearchSource by coverRefreshSourceValue
    // 元数据补全候选与来源，须与封面刷新分开
    private val metadataFillCandidatesValue = observed<List<NeteaseSongSearchResult>>(emptyList())
    var metadataFillCandidates: List<NeteaseSongSearchResult> by metadataFillCandidatesValue
    private val isMetadataFillSearchingValue = observed(false)
    var isMetadataFillSearching: Boolean by isMetadataFillSearchingValue
    private val metadataFillSourceValue = observed(MusicSearchSource.NETEASE)
    var metadataFillSource: MusicSearchSource by metadataFillSourceValue

    // 搜索上下文复位，各收尾入口共用
    fun clearSearchResults() {
        searchQuery = ""
        searchResults = emptyList()
        searchPending = emptyList()
        searchPendingFull = false
        showSearchResults = false
    }

    // 播放就绪：按需收起结果、请求回播放页并关闭音质框
    fun onPlaybackReady() {
        if (closeSearchResultsOnReady) {
            closeSearchResultsOnReady = false
            clearSearchResults()
            pendingSearchResults = emptyList()
            // 就绪未必伴随 isPlaying 变化，回页须由这次请求驱动
            returnToPlayerRequested = true
        }
        if (pendingQualityPlayTrackId != null) {
            pendingQualityPlayTrackId = null
            clearQualityAttempt()
            qualityBusy = false
            qualityPickTrack = null
            qualityError = null
        }
    }

    /** 试播失败：移除试播曲目并保留对话框，返回曲目 ID */
    fun onPlaybackFailed(qualityFailureMessage: String?): Long? {
        val pendingId = pendingQualityPlayTrackId
        if (pendingId == null || qualityPickTrack == null) return null
        pendingQualityPlayTrackId = null
        clearQualityAttempt()
        qualityBusy = false
        qualityError = qualityFailureMessage
        return pendingId
    }

    // 播放中断：清掉待生效结果，避免误收
    fun onPlaybackAborted() {
        closeSearchResultsOnReady = false
        pendingSearchResults = emptyList()
        returnToPlayerRequested = false
        clearQualityAttempt()
    }

    // 清空逐档上下文与首次尝试的封面/歌词任务
    private fun clearQualityAttempt() {
        qualityAttempt = null
        qualityCoverJob = null
        qualityLyricsJob = null
    }
}