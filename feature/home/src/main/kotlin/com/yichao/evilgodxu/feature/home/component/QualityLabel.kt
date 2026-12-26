package com.yichao.evilgodxu.feature.home.component

import com.yichao.evilgodxu.core.data.api.MusicQuality
import com.yichao.evilgodxu.feature.home.R

// Hi-Res 与无损合并显示为「无损」
internal fun qualityLabelRes(quality: MusicQuality): Int = when (quality) {
    MusicQuality.HI_RES,
    MusicQuality.LOSSLESS -> R.string.music_quality_lossless
    MusicQuality.HIGH -> R.string.music_quality_high
    MusicQuality.STANDARD -> R.string.music_quality_standard
}
