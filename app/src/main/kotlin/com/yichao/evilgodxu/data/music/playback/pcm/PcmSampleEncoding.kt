package com.yichao.evilgodxu.data.music.playback.pcm
/**
 * 线性 PCM 的样本编码标识。
 *
 * 常见项与平台 FileFormat/AudioFormat 的 ENCODING_PCM_* 同值；大端与双精度没有平台常量，
 * 沿用同一位域方案自行分配，仅供进程内读写与重采样使用。
 */
internal object PcmSampleEncoding {
    const val PCM_8BIT = 3
    // AIFF 的 8 位样本是带符号补码，与 WAV 的无符号口径不同
    const val PCM_8BIT_SIGNED = 536870912
    const val PCM_16BIT = 2
    const val PCM_16BIT_BIG_ENDIAN = 268435456
    const val PCM_24BIT = 21
    const val PCM_24BIT_BIG_ENDIAN = 1342177280
    const val PCM_32BIT = 22
    const val PCM_32BIT_BIG_ENDIAN = 1610612736
    const val PCM_FLOAT = 4
    const val PCM_FLOAT_BIG_ENDIAN = 1895825408
    const val PCM_DOUBLE = 1879048192
    const val PCM_DOUBLE_BIG_ENDIAN = 1912602624
}