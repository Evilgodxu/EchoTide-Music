package com.yichao.evilgodxu.data.music.playback.codec

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi

/** 解码核的输出编码到 media3 的 PCM 编码 */
@UnstableApi
internal fun PcmEncoding.pcmEncoding(): Int = when (this) {
    PcmEncoding.FLOAT -> C.ENCODING_PCM_FLOAT
    PcmEncoding.INT16 -> C.ENCODING_PCM_16BIT
    PcmEncoding.INT24 -> C.ENCODING_PCM_24BIT
    PcmEncoding.INT32 -> C.ENCODING_PCM_32BIT
}
