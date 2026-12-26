package com.yichao.evilgodxu.core.audio.stream

/**
 * 解码输出采样率的合理区间：低于标准音频最低档（AAC 最低 7350 Hz）或高过 DXD 量级（768 kHz）
 * 就视为容器头字段失真，不能拿去建输出轨道。
 */
object PlausibleSampleRate {
    const val MIN_HZ = 7_350
    const val MAX_HZ = 768_000

    // 样本入口 16.16 字段只装得下 16 位整数率，超高采样率在这里会被截断成非标准值；
    // 回退只信任常见档位，避免把截断数当真实采样率
    private val FALLBACK_HZ = setOf(
        7_350, 8_000, 11_025, 12_000, 16_000, 22_050,
        24_000, 32_000, 44_100, 48_000, 64_000,
    )

    fun accepts(rate: Int): Boolean = rate in MIN_HZ..MAX_HZ

    fun acceptsFallback(rate: Int): Boolean = rate in FALLBACK_HZ
}