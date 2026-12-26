package com.yichao.evilgodxu.core.audio.stream

import kotlin.math.pow

/**
 * 数字音量无硬件接管时的档数：-80dB 到 0dB，每档 0.5dB。
 * 硬件接管后档数与步长都由设备决定。
 */
const val EXCLUSIVE_VOLUME_STEPS = 160

/** 数字音量基准步长与未读到硬件刻度时的兜底步长，单位 1/256 dB：0.5dB × 256 */
const val EXCLUSIVE_VOLUME_STEP_UNITS = 128

/** 未声明硬件步进（连续音量）时按区间宽度自适应分度的目标档数 */
private const val CONTINUOUS_HARDWARE_TARGET_STEPS = 100

/** 软件衰减下限 -80dB，单位 1/256 dB */
const val EXCLUSIVE_VOLUME_MIN_UNITS = -80 * 256

/** 数字音量默认 -30dB，单位 1/256 dB */
const val EXCLUSIVE_VOLUME_DEFAULT_UNITS = -30 * 256

/**
 * 设备硬件音量区间，单位 1/256 dB。
 * res 为设备能分辨的最小步进，0 视为连续。
 */
data class HardwareVolumeRange(val min: Int, val max: Int, val res: Int)

/** 独占音量当前生效刻度快照，供界面展示分贝范围与当前值 */
data class ExclusiveVolumeScale(
    val currentUnits: Int,
    val minUnits: Int,
    val maxUnits: Int,
    val stepUnits: Int,
)

/**
 * 硬件音量的默认档与归还目标：区间自下而上的 25%，并按设备步进对齐。
 * 不写满幅：共享路径还要再叠系统音量，设备留在最高档会失去调整余量且整体偏响。
 */
fun defaultHardwareVolume(range: HardwareVolumeRange): Int {
    val span = range.max - range.min
    if (span <= 0) return range.min
    val target = range.min + span / 4
    if (range.res <= 0) return target
    return (range.min + (target - range.min) / range.res * range.res).coerceIn(range.min, range.max)
}

/**
 * 独占自持音量：数字音量与硬件音量各自独立，任一时刻只生效一种。
 *
 * - 数字音量默认 -30dB，仅在硬件音量不可控制时生效，档位 -80..0dB、每档 0.5dB；
 * - 硬件音量启用后接管输出，默认取设备区间 25%，用户调整后的硬件档位独立保存并持久化；
 * - 硬件接管期间软件增益返回 null，不参与计算；归还后恢复数字音量设置。
 * 跨线程读写，故 volatile。
 */
class ExclusiveVolume(initialDigitalUnits: Int = EXCLUSIVE_VOLUME_DEFAULT_UNITS) {

    @Volatile
    private var digitalUnits = initialDigitalUnits.coerceIn(EXCLUSIVE_VOLUME_MIN_UNITS, 0)

    @Volatile
    private var digitalGain = gainOf(digitalUnits)

    /**
     * 接管设备的硬件音量区间，null 表示由数字音量承担。
     * 接入与拔出会跨线程改写，故 volatile。
     */
    @Volatile
    private var hardware: HardwareVolumeRange? = null

    /** 当前硬件区间下实际生效的硬件音量，1/256 dB */
    @Volatile
    private var hardwareUnits = 0

    /** 用户设置过的硬件音量偏好，1/256 dB；null 表示用区间 25% 默认值 */
    @Volatile
    private var hardwareSettingUnits: Int? = null

    /** 当前生效区间的下限与上限、步长，单位 1/256 dB */
    @Volatile
    private var minUnits = EXCLUSIVE_VOLUME_MIN_UNITS

    @Volatile
    private var maxUnits = 0

    @Volatile
    private var stepUnits = EXCLUSIVE_VOLUME_STEP_UNITS

    /** 当前是否由硬件音量控制输出；此时数字音量不生效 */
    val isHardwareControlled: Boolean get() = hardware != null

    /** 当前生效的音量：硬件接管时为硬件值，否则为数字值，单位 1/256 dB */
    val currentVolumeUnits: Int get() = if (hardware != null) hardwareUnits else digitalUnits

    /** 当前生效刻度与底座步长，跨线程读取；界面按此换算分贝文本 */
    fun scale(): ExclusiveVolumeScale = ExclusiveVolumeScale(
        currentUnits = currentVolumeUnits,
        minUnits = minUnits,
        maxUnits = maxUnits,
        stepUnits = stepUnits,
    )

    /** 当前档位序号，0 为区间下限 */
    val currentStep: Int get() = (currentVolumeUnits - minUnits) / stepUnits

    val currentMinStep: Int get() = 0

    val currentMaxStep: Int get() = (maxUnits - minUnits) / stepUnits

    /**
     * 启用或归还硬件音量。
     * 启用时优先使用持久化过的硬件设置，没有则取设备区间 25%；归还后数字音量保持原值。
     * 返回当前生效音量是否发生变化。
     *
     * 启用前设备侧须已按 [previewHardwareValue] 写好：先写设备、再调此处，
     * 中途软件仍在衰减，最多偏轻；顺序反了会出现「软件已满幅、设备还没降下来」的满音量窗口。
     */
    fun setHardwareRange(range: HardwareVolumeRange?): Boolean {
        val previous = currentVolumeUnits
        if (range == null) {
            hardware = null
            minUnits = EXCLUSIVE_VOLUME_MIN_UNITS
            maxUnits = 0
            stepUnits = EXCLUSIVE_VOLUME_STEP_UNITS
        } else {
            val grid = gridOf(range)
            val target = resolveHardwareTarget(range, grid)
            hardwareUnits = target
            minUnits = grid.min
            maxUnits = grid.max
            stepUnits = grid.step
            hardware = range
        }
        return currentVolumeUnits != previous
    }

    /**
     * 接管前预演：该区间下应写进设备的值，不改动任何状态。
     * 有持久化硬件设置时对齐到该设备栅格，否则取区间 25% 并对齐栅格。
     */
    fun previewHardwareValue(range: HardwareVolumeRange): Int =
        resolveHardwareTarget(range, gridOf(range))

    /** 当前音量在设备侧应写的值；数字音量生效时为 null */
    fun hardwareValue(): Int? = hardware?.let { hardwareUnits }

    /**
     * 当前应施加的线性增益，取值 0..1；写出侧每块缓冲读一次。
     * 硬件接管期间响度全由设备承担，软件不参与。
     */
    fun gain(): Float = softwareGain() ?: 1f

    /**
     * 独占写出端仍需施加的数字音量；null 表示硬件音量已生效，软件不再计算或相乘。
     */
    fun softwareGain(): Float? {
        if (hardware != null) return null
        return digitalGain
    }

    /** 写入当前生效模式的档位序号，返回是否变化；越界按区间两端收口 */
    fun setStep(value: Int): Boolean {
        if (hardware != null) {
            val next = minUnits + value.coerceIn(0, currentMaxStep) * stepUnits
            if (next == hardwareUnits) return false
            hardwareUnits = next
            hardwareSettingUnits = next
            return true
        }
        val next = EXCLUSIVE_VOLUME_MIN_UNITS + value.coerceIn(0, EXCLUSIVE_VOLUME_STEPS) * EXCLUSIVE_VOLUME_STEP_UNITS
        if (next == digitalUnits) return false
        digitalUnits = next
        digitalGain = gainOf(next)
        return true
    }

    /** 恢复持久化的数字音量，单位 1/256 dB；落不上数字栅格时取最近档 */
    fun restoreDigitalVolume(units: Int): Boolean {
        val next = snapToGrid(units.coerceIn(EXCLUSIVE_VOLUME_MIN_UNITS, 0), EXCLUSIVE_VOLUME_MIN_UNITS, EXCLUSIVE_VOLUME_STEP_UNITS)
            .coerceIn(EXCLUSIVE_VOLUME_MIN_UNITS, 0)
        if (next == digitalUnits) return false
        digitalUnits = next
        digitalGain = gainOf(next)
        return true
    }

    /** 恢复持久化的硬件音量设置，单位 1/256 dB；硬件区间生效时立即对齐重算 */
    fun restoreHardwareVolumeSetting(units: Int): Boolean {
        hardwareSettingUnits = units
        val range = hardware ?: return false
        val grid = gridOf(range)
        val next = resolveHardwareTarget(range, grid)
        if (next == hardwareUnits) return false
        hardwareUnits = next
        return true
    }

    private fun resolveHardwareTarget(range: HardwareVolumeRange, grid: VolumeGrid): Int {
        val target = hardwareSettingUnits ?: defaultHardwareVolume(range)
        return snapToGrid(target, grid.min, grid.step).coerceIn(grid.min, grid.max)
    }

    /** 取最近的栅格值，拖到两档之间时不会停在落不上硬件的音量上 */
    private fun snapToGrid(units: Int, min: Int, step: Int): Int {
        val offset = units - min
        return min + Math.round(offset.toDouble() / step).toInt() * step
    }

    /**
     * 设备区间折成可用栅格。
     * 高于 0dB 的档位没有对应的源量程，低于 -80dB 也超出自持刻度，两端一律收口；
     * 上限向内对齐到步长栅格，写入永不越过设备声明。
     */
    private fun gridOf(range: HardwareVolumeRange): VolumeGrid {
        val min = range.min.coerceIn(EXCLUSIVE_VOLUME_MIN_UNITS, 0)
        val step = stepUnitsFor(range, min)
        val max = min + (range.max.coerceIn(min, 0) - min) / step * step
        return VolumeGrid(min, max, step)
    }

    private class VolumeGrid(val min: Int, val max: Int, val step: Int)

    /**
     * 硬件音量步长跟随设备声明的最小步进，不再强行凑成 0.5dB 的整数倍；
     * 设备未声明步进（res <= 0，连续音量或读不到 RES）时按区间宽度自适应分档。
     */
    private fun stepUnitsFor(range: HardwareVolumeRange, min: Int): Int {
        if (range.res > 0) return range.res
        val span = (range.max.coerceIn(min, 0) - min).coerceAtLeast(1)
        return ceilDiv(span, CONTINUOUS_HARDWARE_TARGET_STEPS).coerceAtLeast(1)
    }

    private companion object {
        fun gainOf(units: Int): Float = 10f.pow(units / 256f / 20f)
    }
}

/** 向上取整的整数除法，除数为正 */
private fun ceilDiv(value: Int, divisor: Int): Int = -Math.floorDiv(-value, divisor)