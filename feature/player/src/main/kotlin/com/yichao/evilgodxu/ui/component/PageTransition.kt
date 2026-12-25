package com.yichao.evilgodxu.ui.component

import androidx.compose.animation.ContentTransform

/**
 * 页面切换：与切歌共用同一套原地叠化，不再整宽左右横移
 */
fun pageDissolveTransform(): ContentTransform = trackDissolveTransform()

/** 页面叠化总时长，与退场后需等待的收尾时间一致 */
const val PAGE_DISSOLVE_MS = TRACK_DISSOLVE_MS