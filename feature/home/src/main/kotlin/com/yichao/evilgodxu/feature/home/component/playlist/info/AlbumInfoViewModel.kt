package com.yichao.evilgodxu.feature.home.component.playlist.info

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.core.data.metadata.TagField
import com.yichao.evilgodxu.core.data.panel.MetadataFillOutcome
import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 专辑信息栏数据出口：读标签与规格、补全候选检索与写入，生产实现桥接播放状态与文件读写 */
internal interface AlbumInfoSource {
    fun snapshot(): AlbumInfoUiState

    fun observe(): Flow<AlbumInfoUiState>

    suspend fun loadInfo(track: MusicTrack): AlbumTrackInfo

    suspend fun searchCandidates(track: MusicTrack, source: MusicSearchSource)

    // 记住所选来源，下次进入仍用同一平台
    fun selectSource(source: MusicSearchSource)

    fun clearCandidates()

    suspend fun applyFill(
        track: MusicTrack,
        fields: Map<TagField, String>,
        candidate: NeteaseSongSearchResult,
        overwrite: Boolean,
    ): MetadataFillOutcome

    // 结果提示文案随资源变化，由源侧按结果生成
    fun fillResultMessage(outcome: MetadataFillOutcome): String
}

/** 专辑信息栏状态持有者：文件读取与补全流程整体上收，组件只渲染快照 */
internal class AlbumInfoViewModel(
    private val source: AlbumInfoSource,
    private val track: MusicTrack?,
) : ViewModel() {

    private data class LocalState(
        val info: AlbumTrackInfo? = null,
        val fillVisible: Boolean = false,
        val fillModeVisible: Boolean = false,
        val fillApplying: Boolean = false,
        val fillOverwrite: Boolean = false,
        val fillSelectedId: Long? = null,
        val fillMessage: String? = null,
    )

    private val local = MutableStateFlow(LocalState())

    val uiState: StateFlow<AlbumInfoUiState> = combine(source.observe(), local) { state, local ->
        state.copy(
            trackId = track?.id,
            fallbackTitle = track?.title.orEmpty(),
            info = local.info,
            fillVisible = local.fillVisible,
            fillModeVisible = local.fillModeVisible,
            fillApplying = local.fillApplying,
            fillOverwrite = local.fillOverwrite,
            fillSelectedId = local.fillSelectedId,
            fillMessage = local.fillMessage,
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.Eagerly,
        source.snapshot().copy(trackId = track?.id, fallbackTitle = track?.title.orEmpty()),
    )

    // 信息页可见时重读；不可见时不读文件（两页常驻合成树）
    fun onVisible() {
        val target = track ?: return
        viewModelScope.launch {
            val loaded = source.loadInfo(target)
            local.update { it.copy(info = loaded) }
        }
    }

    fun onOpenFill() {
        val target = track ?: return
        val state = local.value
        // 信息未就绪不补全，避免按空字段猜
        if (state.info == null || state.fillApplying) return
        // 每次进入都回到「仅补全」，全覆盖须显式选
        local.update {
            it.copy(fillSelectedId = null, fillModeVisible = false, fillOverwrite = false, fillVisible = true)
        }
        viewModelScope.launch { source.searchCandidates(target, source.snapshot().fillSource) }
    }

    fun onFillSourceSelected(selected: MusicSearchSource) {
        val target = track ?: return
        if (selected == source.snapshot().fillSource) return
        source.selectSource(selected)
        local.update { it.copy(fillSelectedId = null) }
        viewModelScope.launch { source.searchCandidates(target, selected) }
    }

    fun onFillReload() {
        val target = track ?: return
        local.update { it.copy(fillSelectedId = null) }
        viewModelScope.launch { source.searchCandidates(target, source.snapshot().fillSource) }
    }

    fun onFillCandidateSelected(candidateId: Long) {
        local.update { it.copy(fillSelectedId = candidateId) }
    }

    // 选中候选后进入方式选择；取消候选项不继续
    fun onFillConfirm() {
        if (local.value.fillSelectedId == null) return
        local.update { it.copy(fillVisible = false, fillModeVisible = true) }
    }

    fun onFillCancel() {
        local.update { it.copy(fillVisible = false, fillModeVisible = false, fillSelectedId = null) }
        source.clearCandidates()
    }

    fun onFillOverwriteChange(overwrite: Boolean) {
        local.update { it.copy(fillOverwrite = overwrite) }
    }

    // 取消回到候选项，不退出整个流程
    fun onFillModeDismiss() {
        local.update { it.copy(fillModeVisible = false, fillVisible = true) }
    }

    fun onFillApply() {
        val target = track ?: return
        val state = local.value
        val info = state.info ?: return
        if (state.fillApplying) return
        val candidate = source.snapshot().fillCandidates.firstOrNull { it.id == state.fillSelectedId } ?: return
        local.update { it.copy(fillApplying = true) }
        viewModelScope.launch {
            val outcome = try {
                source.applyFill(target, info.fields, candidate, state.fillOverwrite)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                MetadataFillOutcome.Failed
            }
            source.clearCandidates()
            val message = source.fillResultMessage(outcome)
            local.update {
                it.copy(fillApplying = false, fillModeVisible = false, fillSelectedId = null, fillMessage = message)
            }
            // 写回后重读，才与文件一致
            if (outcome is MetadataFillOutcome.Filled) {
                val reloaded = source.loadInfo(target)
                local.update { it.copy(info = reloaded) }
            }
        }
    }

    fun onFillMessageShown() {
        local.update { it.copy(fillMessage = null) }
    }
}
