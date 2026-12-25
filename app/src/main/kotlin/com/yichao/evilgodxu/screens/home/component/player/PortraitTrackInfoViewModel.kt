package com.yichao.evilgodxu.screens.home.component.player

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.data.music.model.MusicTrack
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 竖屏歌曲信息区的数据出口：菜单与重命名的写入，生产实现桥接播放状态，测试可替换为 fake */
internal interface PortraitTrackInfoSource {
    fun snapshot(): PortraitTrackInfoUiState

    fun observe(): Flow<PortraitTrackInfoUiState>

    // 更新内存中的曲目元数据，随后再写入音频文件
    fun renameTrack(updated: MusicTrack)

    suspend fun writeTitleArtist(original: MusicTrack, title: String, artist: String)
}

/** 竖屏歌曲信息区状态持有者：标题/艺术家长按菜单与重命名闭环 */
internal class PortraitTrackInfoViewModel(
    private val source: PortraitTrackInfoSource,
) : ViewModel() {

    // 仅属于界面交互的状态，不来自播放状态
    private data class LocalState(
        val menuVisible: Boolean = false,
        val menuText: String = "",
        val menuIsTitle: Boolean = true,
        val renameVisible: Boolean = false,
        val renameIsTitle: Boolean = true,
        val renameInitialValue: String = "",
    )

    private val local = MutableStateFlow(LocalState())

    // 重命名的目标曲目，确认时曲目已切换则作废
    private var renameTargetId: Long? = null

    val uiState: StateFlow<PortraitTrackInfoUiState> = combine(source.observe(), local) { state, ui ->
        state.copy(
            menuVisible = ui.menuVisible,
            menuText = ui.menuText,
            menuIsTitle = ui.menuIsTitle,
            renameVisible = ui.renameVisible,
            renameIsTitle = ui.renameIsTitle,
            renameInitialValue = ui.renameInitialValue,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, source.snapshot())

    // 长按标题：权限已由界面先行校验
    fun onTitleLongPress() {
        val track = source.snapshot().currentTrack ?: return
        local.update {
            it.copy(menuText = track.title, menuIsTitle = true, menuVisible = true)
        }
    }

    // 长按艺术家：无艺术家信息不弹菜单
    fun onArtistLongPress() {
        val track = source.snapshot().currentTrack ?: return
        val artist = track.artist
        if (artist.isNullOrBlank()) return
        local.update {
            it.copy(menuText = artist, menuIsTitle = false, menuVisible = true)
        }
    }

    fun onDismissMenu() {
        local.update { it.copy(menuVisible = false) }
    }

    fun onRenameRequest() {
        val track = source.snapshot().currentTrack
        val menu = local.value
        local.update { it.copy(menuVisible = false) }
        if (track == null) return
        renameTargetId = track.id
        local.update {
            it.copy(
                renameIsTitle = menu.menuIsTitle,
                renameInitialValue = menu.menuText,
                renameVisible = true,
            )
        }
    }

    fun onRenameConfirm(newValue: String) {
        local.update { it.copy(renameVisible = false) }
        val track = source.snapshot().currentTrack ?: return
        if (track.id != renameTargetId) return
        val isTitle = local.value.renameIsTitle
        val updated = if (isTitle) track.copy(title = newValue) else track.copy(artist = newValue)
        source.renameTrack(updated)
        // 重命名后写入音频文件元数据
        viewModelScope.launch {
            source.writeTitleArtist(track, updated.title, updated.artist)
        }
    }

    fun onRenameCancel() {
        local.update { it.copy(renameVisible = false) }
    }
}