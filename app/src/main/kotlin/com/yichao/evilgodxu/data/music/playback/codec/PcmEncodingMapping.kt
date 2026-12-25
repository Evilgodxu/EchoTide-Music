package com.yichao.evilgodxu.data.music.playback.codec

import com.yichao.evilgodxu.data.music.playback.pcm.PcmSampleEncoding
/** 解码核的输出编码到平台 PCM 样本编码（取值与 AudioFormat 同值） */
internal fun PcmEncoding.pcmEncoding(): Int = when (this) {
    PcmEncoding.FLOAT -> PcmSampleEncoding.PCM_FLOAT
    PcmEncoding.INT16 -> PcmSampleEncoding.PCM_16BIT
    PcmEncoding.INT24 -> PcmSampleEncoding.PCM_24BIT
    PcmEncoding.INT32 -> PcmSampleEncoding.PCM_32BIT
}