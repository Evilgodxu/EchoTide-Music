package com.yichao.evilgodxu.core.audio.engine

import com.yichao.evilgodxu.core.audio.codec.InProcessDecoder
import com.yichao.evilgodxu.core.audio.codec.PcmEncoding

/** 一条已打开条目的解码器及其期望写出编码 */
class DecoderAssembly(
    val decoder: InProcessDecoder,
    val outputEncoding: PcmEncoding,
)