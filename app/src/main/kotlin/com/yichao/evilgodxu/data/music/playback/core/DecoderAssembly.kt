package com.yichao.evilgodxu.data.music.playback.core

import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding

/** 一条已打开条目的解码器及其期望写出编码 */
internal class DecoderAssembly(
    val decoder: InProcessDecoder,
    val outputEncoding: PcmEncoding,
)