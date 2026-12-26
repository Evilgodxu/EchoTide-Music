package com.yichao.evilgodxu.feature.home.component.lyrics

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/** 歌词区的数据出口：生产实现桥接播放状态，测试可替换为 fake */
internal interface LyricsSource {
    fun snapshot(): LyricsUiState

    fun observe(): Flow<LyricsUiState>

    // 切曲起步位置取时间轴记录，避免回到 0
    fun seedLyricPosition(trackId: Long?): Long

    // 歌词跟随位置逐帧取样，必须是普通读而不是状态流，否则每帧都会重组
    fun displayLyricPositionMs(): Long

    // 长按菜单取整曲绝对位置
    fun lyricPositionMs(): Long

    // 每轮回写当前进度，供界面重建续推
    fun recordLyricPosition(trackId: Long?, positionMs: Long)

    // 歌词缺失时按需补全
    fun requestMetadata()

    // 浏览态点选歌词行，按绝对歌词时间起播
    fun seekToLyricTime(absoluteMs: Long)

    // 歌词微调偏移
    fun adjustLyricsOffset(stepMs: Long)
}

/** 歌词区状态持有者：只桥接展示快照与跟随位置，进度刻度由界面按帧取样 */
internal class LyricsViewModel(
    private val source: LyricsSource,
) : ViewModel() {

    val uiState: StateFlow<LyricsUiState> = source.observe()
        .stateIn(viewModelScope, SharingStarted.Eagerly, source.snapshot())

    fun seedLyricPosition(trackId: Long?): Long = source.seedLyricPosition(trackId)

    fun displayLyricPositionMs(): Long = source.displayLyricPositionMs()

    fun lyricPositionMs(): Long = source.lyricPositionMs()

    fun onLyricPositionSampled(trackId: Long?, positionMs: Long) {
        source.recordLyricPosition(trackId, positionMs)
    }

    fun onRequestMetadata() {
        source.requestMetadata()
    }

    fun onSeekToLyricTime(absoluteMs: Long) {
        source.seekToLyricTime(absoluteMs)
    }

    fun onAdjustLyricsOffset(stepMs: Long) {
        source.adjustLyricsOffset(stepMs)
    }
}
