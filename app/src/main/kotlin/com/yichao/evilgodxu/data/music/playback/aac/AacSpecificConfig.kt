package com.yichao.evilgodxu.data.music.playback.aac

/**
 * 容器给的 csd 能不能交给本核。
 *
 * 只回答“本核能不能解”，不在这里算采样率——HE-AAC 的输出采样率容器已经给出，
 * 且 SBR 是否真的生效要等首帧才确定。
 *
 * .aac 裸流也走这里：media3 会按帧头合成一份 AudioSpecificConfig（对象类型一律折成 LC，
 * 见 AdtsReader.parseAdtsHeader），HE-AAC 的 SBR/PS 由解码核按码流隐式识别。
 */
internal object AacSpecificConfig {

    /** 本核认得的对象类型：LC、SBR(HE-AAC v1)、PS(HE-AAC v2)、LD、ELD、USAC(xHE-AAC) */
    private val SUPPORTED_OBJECT_TYPES = setOf(2, 5, 29, 23, 39, 42)

    fun isSupported(csd: ByteArray?): Boolean {
        if (csd == null || csd.size < 2) return false
        val objectType = (csd[0].toInt() ushr 3) and 0x1F
        return objectType in SUPPORTED_OBJECT_TYPES
    }
}