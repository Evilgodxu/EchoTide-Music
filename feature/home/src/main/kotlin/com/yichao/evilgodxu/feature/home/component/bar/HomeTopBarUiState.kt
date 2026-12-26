package com.yichao.evilgodxu.feature.home.component.bar

import androidx.compose.runtime.Immutable

/** 首页标题栏的界面快照：居中曲目信息与收藏态 */
@Immutable
internal data class HomeTopBarUiState(
    // 当前曲目的标题与艺术家，无曲目时标题为空
    val title: String? = null,
    val artist: String = "",
    val isLiked: Boolean = false,
    // 无曲目时收藏按钮禁用
    val favoriteEnabled: Boolean = false,
)
