package com.yichao.evilgodxu.feature.home.component.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 竖屏播放页的数据出口：当前曲目判定与本地歌词导入结果，生产实现桥接播放状态，测试可替换为 fake。
 * F 为所选歌词文件的句柄类型：生产用 Uri，JVM 单测里 Uri 的构造器不可见，用可构造的等价类型替代
 */
internal interface PortraitPlayerSource<F : Any> {
    fun snapshot(): PortraitPlayerUiState

    fun observe(): Flow<PortraitPlayerUiState>

    // 为指定曲目应用本地歌词文件；返回是否成功
    suspend fun applyLocalLyrics(trackId: Long, file: F): Boolean
}

/** 竖屏播放页状态持有者：歌词长按菜单与本地歌词导入 */
internal class PortraitPlayerViewModel<F : Any>(
    private val source: PortraitPlayerSource<F>,
) : ViewModel() {

    // 仅属于界面交互的状态，不来自播放状态
    private data class LocalState(
        val lyricsMenuVisible: Boolean = false,
        val lyricsImportFailed: Boolean = false,
    )

    private val local = MutableStateFlow(LocalState())

    val uiState: StateFlow<PortraitPlayerUiState> = combine(source.observe(), local) { state, ui ->
        state.copy(
            lyricsMenuVisible = ui.lyricsMenuVisible,
            lyricsImportFailed = ui.lyricsImportFailed,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, source.snapshot())

    // 长按歌词：写文件的权限已由界面先行校验；无当前曲目不展开
    fun onOpenLyricsMenu() {
        if (source.snapshot().currentTrackId == null) return
        local.update { it.copy(lyricsMenuVisible = true) }
    }

    fun onDismissLyricsMenu() {
        local.update { it.copy(lyricsMenuVisible = false) }
    }

    // 菜单「本地歌词」选好文件后应用；结果决定失败横幅，成功也清掉旧横幅
    fun onLocalLyricsPicked(file: F) {
        val trackId = source.snapshot().currentTrackId ?: return
        viewModelScope.launch {
            val success = source.applyLocalLyrics(trackId, file)
            local.update { it.copy(lyricsImportFailed = !success) }
        }
    }

    fun onImportFailedDismissed() {
        local.update { it.copy(lyricsImportFailed = false) }
    }
}
