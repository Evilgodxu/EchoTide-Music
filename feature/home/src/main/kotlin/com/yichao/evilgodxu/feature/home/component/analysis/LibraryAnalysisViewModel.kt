package com.yichao.evilgodxu.feature.home.component.analysis

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn

/** 曲库分析面板的数据出口：生产实现桥接播放状态与曲库，测试可替换为 fake */
internal interface LibraryAnalysisSource {
    fun snapshot(): LibraryAnalysisUiState

    fun observe(): Flow<LibraryAnalysisUiState>

    // 把该格式设为队列过滤；实现方在全局作用域执行，面板关闭不取消
    fun selectFormat(stat: FormatStat)
}

/** 曲库分析面板状态持有者：快照桥接与格式切换转发 */
internal class LibraryAnalysisViewModel(
    private val source: LibraryAnalysisSource,
) : ViewModel() {

    val uiState: StateFlow<LibraryAnalysisUiState> = source.observe()
        .stateIn(viewModelScope, SharingStarted.Eagerly, source.snapshot())

    fun onFormatSelected(stat: FormatStat) {
        source.selectFormat(stat)
    }
}
