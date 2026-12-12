package com.yichao.evilgodxu.data.music.playback

import kotlin.math.pow
import kotlin.math.roundToInt

/** 独占音量：160 级、每级 0.5dB */
internal const val EXCLUSIVE_VOLUME_STEPS = 160

/** 每级衰减，单位 dB */
private const val STEP_DB = 0.5f

/** 每级对应的硬件音量单位数：0.5dB × 256 */
private const val STEP_VOLUME_UNITS = 128

/** 默认档位 -30dB，之后按上次取值恢复 */
internal const val EXCLUSIVE_VOLUME_DEFAULT_STEP = 100

/**
 * 设备硬件音量区间，单位 1/256 dB。
 * res 为设备能分辨的最小步进，0 视为连续。
 */
internal data class HardwareVolumeRange(val min: Int, val max: Int, val res: Int)

/**
 * 应用自持音量：160 级 0dB，0 级 -80dB
 * 与系统音量无关，音量键经会话远端通道落到这里。
 * 档位是唯一事实；跨线程读写，故 volatile。
 */
internal class ExclusiveVolume(initialStep: Int = EXCLUSIVE_VOLUME_DEFAULT_STEP) {

    @Volatile
    private var step = initialStep.coerceIn(0, EXCLUSIVE_VOLUME_STEPS)

    // 静音是会话临时状态，不落盘
    @Volatile
    private var muted = false

    /**
     * 接管设备的硬件音量区间，null 表示全部由软件衰减承担。
     * 接入与拔出会跨线程改写，故 volatile。
     */
    @Volatile
    private var hardware: HardwareVolumeRange? = null

    /** 可用档位下限：硬件接管后抬到设备能表达的最低档 */
    @Volatile
    private var minStep = 0

    /** 可用档位上限：设备满幅低于 0dB 时会低于满量程 */
    @Volatile
    private var maxStep = EXCLUSIVE_VOLUME_STEPS

    val currentStep: Int get() = step

    val currentMinStep: Int get() = minStep

    val currentMaxStep: Int get() = maxStep

    val isMuted: Boolean get() = muted

    /**
     * 接管到支持硬件音量的设备时启用，归还时传 null 回到全数字衰减。
     * 档位区间同时收窄到设备能表达的档，区间外不再出现写了也不起作用的档。
     * 返回当前档位是否因此被钳。
     */
    fun setHardwareRange(range: HardwareVolumeRange?): Boolean {
        hardware = range
        if (range == null) {
            minStep = 0
            maxStep = EXCLUSIVE_VOLUME_STEPS
        } else {
            minStep = (EXCLUSIVE_VOLUME_STEPS + ceilDiv(range.min, STEP_VOLUME_UNITS))
                .coerceIn(0, EXCLUSIVE_VOLUME_STEPS)
            maxStep = (EXCLUSIVE_VOLUME_STEPS + Math.floorDiv(range.max, STEP_VOLUME_UNITS))
                .coerceIn(minStep, EXCLUSIVE_VOLUME_STEPS)
        }
        val clamped = step.coerceIn(minStep, maxStep)
        if (clamped == step) return false
        step = clamped
        return true
    }

    /** 当前档位在设备侧应写的值；无硬件或区间无效时为 null */
    fun hardwareValue(): Int? = hardware?.let(::quantize)

    /**
     * 当前应施加的线性增益，取值 0..1；写出侧每块缓冲读一次。
     * 硬件落到的部分不再重复衰减，只有量化差额留在软件侧。
     */
    fun gain(): Float {
        if (muted) return 0f
        val range = hardware ?: return stepToGain(step)
        // 设备步进粗于档位时量化结果可能高于目标，软件只减不增，避免削顶
        val digitalUnits = (stepVolumeUnits() - quantize(range)).coerceAtMost(0)
        if (digitalUnits == 0) return 1f
        return 10f.pow(digitalUnits / 256f / 20f)
    }

    /** 写入档位，返回是否变了 */
    fun setStep(value: Int): Boolean {
        val next = value.coerceIn(minStep, maxStep)
        if (next == step) return false
        step = next
        return true
    }

    fun setMuted(value: Boolean): Boolean {
        if (value == muted) return false
        muted = value
        return true
    }

    /** 当前档位相对满幅的音量，单位 1/256 dB，0 为满幅 */
    private fun stepVolumeUnits(): Int = (step - EXCLUSIVE_VOLUME_STEPS) * STEP_VOLUME_UNITS

    /** 取设备能表达的最接近值，不越过两端 */
    private fun quantize(range: HardwareVolumeRange): Int {
        val clamped = stepVolumeUnits().coerceIn(range.min, range.max)
        if (range.res <= 1) return clamped
        val steps = ((clamped - range.min).toDouble() / range.res).roundToInt()
        return (range.min + steps * range.res).coerceIn(range.min, range.max)
    }
}


/** 档位转线性增益，满幅为 0dB */
internal fun stepToGain(step: Int): Float {
    val clamped = step.coerceIn(0, EXCLUSIVE_VOLUME_STEPS)
    return 10f.pow((clamped - EXCLUSIVE_VOLUME_STEPS) * STEP_DB / 20f)
}

/** 向上取整的整数除法，除数为正 */
private fun ceilDiv(value: Int, divisor: Int): Int = -Math.floorDiv(-value, divisor)
