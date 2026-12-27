package com.yichao.evilgodxu.feature.home.component.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.core.data.api.MusicQuality
import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** 在线搜索面板的数据出口：状态读取与动作转发，生产实现桥接播放状态，测试可替换为 fake */
internal interface OnlineSearchSource {
    // 同步取当前快照，用于动作前校验，不等 StateFlow 传播
    fun snapshot(): OnlineSearchUiState

    fun observe(): Flow<OnlineSearchUiState>

    fun setQuery(query: String)

    // 立即切到结果视图（发起搜索前先摆出加载指示器）
    fun setSearchResultsVisible(visible: Boolean)

    fun setSource(source: MusicSearchSource)

    fun removeHistory(query: String)

    fun clearHistory()

    // 弹出音质选择框，同时复位忙碌与错误
    fun showQualityDialog(track: NeteaseSongSearchResult)

    fun clearQualityDialog()

    fun setQualityBusy(busy: Boolean)

    fun setQualityError(message: String?)

    suspend fun search()

    suspend fun loadMore()

    suspend fun tryPlayLocal(result: NeteaseSongSearchResult): Boolean

    suspend fun playWithQuality(result: NeteaseSongSearchResult, quality: MusicQuality): Boolean

    // 音质尝试失败的提示文案
    val qualityFailedMessage: String
}

/** 在线搜索面板状态持有者：界面只拿 uiState 与回调，数据读写与搜索流程都在这里 */
internal class OnlineSearchViewModel(
    private val source: OnlineSearchSource,
) : ViewModel() {

    // 正在尝试的档位只属于本次交互，不来自源状态
    private val pendingQuality = MutableStateFlow<MusicQuality?>(null)

    val uiState: StateFlow<OnlineSearchUiState> = combine(
        source.observe(),
        pendingQuality,
    ) { state, pending ->
        // 对话框已收起（播放就绪或关闭）时不再显示尝试档位
        state.copy(pendingQuality = pending.takeIf { state.qualityPickTrack != null })
    }.stateIn(viewModelScope, SharingStarted.Eagerly, source.snapshot())

    fun onQueryChange(query: String) {
        source.setQuery(query)
    }

    fun onClearQuery() {
        source.setQuery("")
    }

    /** 搜索页系统返回：结果视图或关键词存在时先收起结果回到搜索历史并消费返回 */
    fun onBackToHistory(): Boolean {
        val snapshot = source.snapshot()
        val hasContent = snapshot.showResults || snapshot.query.isNotBlank() || snapshot.results.isNotEmpty()
        source.setSearchResultsVisible(false)
        if (snapshot.query.isNotBlank()) source.setQuery("")
        return hasContent
    }

    // 由曲目信息发起在线搜索：写入关键词、切到结果视图并直接搜索
    fun onSearchFor(query: String) {
        source.setQuery(query)
        source.setSearchResultsVisible(true)
        viewModelScope.launch { source.search() }
    }

    // 回车与刷新共用：刚写入的关键词可能还没进 StateFlow，校验读源快照
    fun onSearch() {
        if (source.snapshot().query.isBlank()) return
        viewModelScope.launch { source.search() }
    }

    fun onSourceSelect(selected: MusicSearchSource) {
        source.setSource(selected)
        if (source.snapshot().query.isNotBlank()) {
            viewModelScope.launch { source.search() }
        }
    }

    fun onHistoryClick(query: String) {
        source.setQuery(query)
        if (source.snapshot().query.isBlank()) return
        viewModelScope.launch { source.search() }
    }

    fun onHistoryRemove(query: String) {
        source.removeHistory(query)
    }

    fun onHistoryClear() {
        source.clearHistory()
    }

    // 列表上拉加载要让调用方等完，最短展开时长据此计时
    suspend fun onLoadMore() {
        source.loadMore()
    }

    fun onResultClick(result: NeteaseSongSearchResult) {
        viewModelScope.launch {
            // 本地命中直接播放，否则弹音质选择
            if (source.tryPlayLocal(result)) return@launch
            pendingQuality.value = null
            source.showQualityDialog(result)
        }
    }

    fun onQualitySelect(quality: MusicQuality) {
        val current = source.snapshot()
        val track = current.qualityPickTrack ?: return
        if (current.qualityBusy) return
        pendingQuality.value = quality
        source.setQualityBusy(true)
        source.setQualityError(null)
        viewModelScope.launch {
            val started = source.playWithQuality(track, quality)
            // 解析失败即提示；成功则等播放器回调结算
            if (!started) {
                pendingQuality.value = null
                source.setQualityBusy(false)
                source.setQualityError(source.qualityFailedMessage)
            }
        }
    }

    fun onQualityDismiss() {
        // 尝试中不响应收起，避免丢失宿主
        if (source.snapshot().qualityBusy) return
        pendingQuality.value = null
        source.clearQualityDialog()
    }
}
