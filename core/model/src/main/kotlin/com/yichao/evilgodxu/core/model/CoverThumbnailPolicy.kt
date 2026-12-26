package com.yichao.evilgodxu.core.model

import kotlin.math.ceil
import kotlin.math.roundToInt

// 列表行封面显示上限 28dp，全列表与迷你光碟共用这一档
const val LIST_COVER_MAX_DP = 28f

// 请求尺寸向上取整到 32px 步长，不低于显示尺寸
const val THUMBNAIL_SIZE_STEP_PX = 32

// 系统缩略图缓存上限边长，取图与尺寸换算共用
const val SYSTEM_THUMBNAIL_MAX_SIZE_PX = 512

/** 按显示尺寸向上分档到 32px 步长 */
fun thumbnailBucketSizePx(density: Float, displayDp: Float): Int {
    val displayPx = (displayDp * density).roundToInt().coerceAtLeast(0)
    val buckets = ceil(displayPx.toDouble() / THUMBNAIL_SIZE_STEP_PX).toInt().coerceAtLeast(1)
    return buckets * THUMBNAIL_SIZE_STEP_PX
}

/** 列表档请求边长：列表、迷你光碟与背景取样统一走这一档，尺寸即缓存键 */
fun listCoverThumbnailSizePx(density: Float): Int =
    thumbnailBucketSizePx(density, LIST_COVER_MAX_DP)

/**
 * 按控件显示尺寸换算请求边长。
 * 小于列表档的请求统一收敛到列表档，避免背景 64px、迷你光碟 96/128px 等近邻档各占一份缓存；
 * 大于列表档的按步长分档，保持预览等大图清晰度。
 */
fun coverThumbnailSizePx(density: Float, displayDp: Float): Int =
    maxOf(thumbnailBucketSizePx(density, displayDp), listCoverThumbnailSizePx(density))