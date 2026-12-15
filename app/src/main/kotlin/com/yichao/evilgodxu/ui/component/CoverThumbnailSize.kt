package com.yichao.evilgodxu.ui.component

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import com.yichao.evilgodxu.data.music.metadata.MusicCoverLoader
import com.yichao.evilgodxu.data.music.metadata.coverThumbnailSizePx
import com.yichao.evilgodxu.data.music.metadata.listCoverThumbnailSizePx

// 封面请求尺寸按场景分级：尺寸即缓存键，决定内存与解码次数
// 列表、迷你光碟与背景取样统一收敛到列表档
// 3D 轮播固定取系统上限档，首页大封面另走高清档

/** 3D 轮播固定取系统上限档 */
internal const val CAROUSEL_COVER_THUMBNAIL_SIZE = MusicCoverLoader.SYSTEM_THUMBNAIL_MAX_SIZE_PX

/** 列表行封面请求边长 */
internal fun listCoverThumbnailSize(density: Density): Int =
    listCoverThumbnailSizePx(density.density)

/** 按控件显示尺寸换算请求边长，小于列表档的收敛到列表档 */
internal fun coverThumbnailSize(density: Density, displaySize: Dp): Int =
    coverThumbnailSizePx(density.density, displaySize.value)