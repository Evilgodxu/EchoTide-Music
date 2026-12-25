package com.yichao.evilgodxu.data.music.model

/** 数据层的中立颜色值：只存 ARGB，不依赖 Compose 的 Color，界面层自行转换 */
@JvmInline
value class ArgbColor(val argb: Int)