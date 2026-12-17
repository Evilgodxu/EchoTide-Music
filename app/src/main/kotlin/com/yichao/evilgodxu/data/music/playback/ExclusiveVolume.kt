package com.yichao.evilgodxu.data.music.playback

import kotlin.math.pow

/**
 * 无硬件音量时的档数：-80dB 到 0dB，每档 0.5dB。
 * 硬件接管后档数与步长都由设备决定。
 */
internal const val EXCLUSIVE_VOLUME_STEPS = 160

/** 基准步长，单位 1/256 dB：0.5dB × 256 */
private const val BASE_STEP_UNITS = 128

/** 软件衰减下限 -80dB，单位 1/256 dB */
private const val MIN_VOLUME_UNITS = -80 * 256

/** 默认音量 -30dB，单位 1/256 dB；之后按上次取值恢复 */
internal const val EXCLUSIVE_VOLUME_DEFAULT_UNITS = -30 * 256

/**
 * 设备硬件音量区间，单位 1/256 dB。
 * res 为设备能分辨的最小步进，0 视为连续。
 */
internal data class HardwareVolumeRange(val min: Int, val max: Int, val res: Int)

/**
 * 归还设备时写回的硬件音量：区间自下而上的 25%，并按设备步进对齐。
 * 不写满幅：共享路径还要再叠系统音量，设备留在最高档会失去调整余量且整体偏响。
 */
internal fun restoredHardwareVolume(range: HardwareVolumeRange): Int {
    val span = range.max - range.min
    if (span <= 0) return range.min
    val target = range.min + span / 4
    if (range.res <= 0) return target
    return (range.min + (target - range.min) / range.res * range.res).coerceIn(range.min, range.max)
}

/**
 * 应用自持音量：以 1/256 dB 为唯一事实，与系统音量无关。
 * 音量键经会话远端通道落到这里。
 *
 * 对外仍是档位序号，但刻度随设备走：无硬件音量时 -80..0dB、每档 0.5dB；
 * 接管后区间取设备能表达的范围，步长取设备步进的整数倍且不小于 0.5dB，
 * 因此每一档都精确落在硬件栅格上，数字增益恒为 1。
 * 跨线程读写，故 volatile。
 */
internal class ExclusiveVolume(initialUnits: Int = EXCLUSIVE_VOLUME_DEFAULT_UNITS) {

    @Volatile
    private var volumeUnits = initialUnits.coerceIn(MIN_VOLUME_UNITS, 0)

    // 静音是会话临时状态，不落盘
    @Volatile
    private var muted = false

    /**
     * 接管设备的硬件音量区间，null 表示全部由软件衰减承担。
     * 接入与拔出会跨线程改写，故 volatile。
     */
    @Volatile
    private var hardware: HardwareVolumeRange? = null

    /**
     * 回退到软件衰减时设备仍保持的硬件音量，单位 1/256 dB。
     * 写入硬件失败后读回当前值，软件只补足目标音量与设备现有衰减的差值，避免再叠一层满幅衰减；
     * null 表示按设备满幅（0dB）处理。
     */
    @Volatile
    private var fallbackHardwareUnits: Int? = null

    /** 区间下限，单位 1/256 dB */
    @Volatile
    private var minUnits = MIN_VOLUME_UNITS

    /** 区间上限，单位 1/256 dB；设备满幅低于 0dB 时会低于满量程 */
    @Volatile
    private var maxUnits = 0

    /** 每档步长，单位 1/256 dB；接管后跟随设备步进 */
    @Volatile
    private var stepUnits = BASE_STEP_UNITS

    /** 当前音量，单位 1/256 dB，落盘用 */
    val currentVolumeUnits: Int get() = volumeUnits

    /** 当前档位序号，0 为区间下限 */
    val currentStep: Int get() = (volumeUnits - minUnits) / stepUnits

    val currentMinStep: Int get() = 0

    val currentMaxStep: Int get() = (maxUnits - minUnits) / stepUnits

    val isMuted: Boolean get() = muted

    /**
     * 接管到支持硬件音量的设备时启用，归还时传 null 回到全数字衰减。
     * 区间收窄到设备能表达的范围，步长跟随设备步进；返回当前音量是否因此被改写。
     *
     * 生效即表示设备侧已按 [previewHardwareValue] 写好：先写设备、再调此处，
     * 中途软件仍在衰减，最多偏轻；顺序反了会出现「软件已满幅、设备还没降下来」的满音量窗口。
     */
    fun setHardwareRange(
        range: HardwareVolumeRange?,
        fallbackHardwareUnits: Int? = null,
    ): Boolean {
        hardware = range
        this.fallbackHardwareUnits = if (range == null) fallbackHardwareUnits else null
        if (range == null) {
            stepUnits = BASE_STEP_UNITS
            minUnits = MIN_VOLUME_UNITS
            maxUnits = 0
        } else {
            val grid = gridOf(range)
            minUnits = grid.min
            maxUnits = grid.max
            stepUnits = grid.step
        }
        val snapped = snapToGrid(volumeUnits).coerceIn(minUnits, maxUnits)
        if (snapped == volumeUnits) return false
        volumeUnits = snapped
        return true
    }

    /**
     * 接管前预演：该区间下当前音量应写进设备的值，不改动任何状态。
     * 设备写成功后再调 [setHardwareRange]，两者算出的音量必然一致。
     */
    fun previewHardwareValue(range: HardwareVolumeRange): Int {
        val grid = gridOf(range)
        return snapToGrid(volumeUnits, grid.min, grid.step).coerceIn(grid.min, grid.max)
    }

    /** 当前音量在设备侧应写的值；无硬件区间时为 null */
    fun hardwareValue(): Int? = hardware?.let { volumeUnits }

    /**
     * 当前应施加的线性增益，取值 0..1；写出侧每块缓冲读一次。
     * 档位恒落在设备栅格上，硬件接管期间响度全由设备承担。
     */
    fun gain(): Float = softwareGain() ?: 1f

    /**
     * 独占写出端仍需施加的应用音量；null 表示音量已确实由硬件承担，软件不要再乘。
     * 静音优先于硬件接管，必须返回 0 让软件链路保持数字静音。
     */
    fun softwareGain(): Float? {
        if (muted) return 0f
        if (hardware != null) return null
        // 硬件写失败回退时可能仍保留着自己的衰减；软件只补差值且不做正增益，
        // 设备当前更小声时宁可比目标轻，也不额外叠加一整份 -30dB
        val hardwareUnits = fallbackHardwareUnits ?: 0
        val softwareUnits = (volumeUnits - hardwareUnits)
            .coerceAtMost(0)
            .coerceAtLeast(MIN_VOLUME_UNITS)
        return 10f.pow(softwareUnits / 256f / 20f)
    }

    /** 写入档位序号，返回是否变了；越界按区间两端收口 */
    fun setStep(value: Int): Boolean {
        val units = minUnits + value.coerceIn(0, currentMaxStep) * stepUnits
        if (units == volumeUnits) return false
        volumeUnits = units
        return true
    }

    /** 读盘恢复音量，单位 1/256 dB；落不上当前栅格时取最近档 */
    fun restoreVolume(units: Int): Boolean {
        val next = snapToGrid(units.coerceIn(MIN_VOLUME_UNITS, 0)).coerceIn(minUnits, maxUnits)
        if (next == volumeUnits) return false
        volumeUnits = next
        return true
    }

    fun setMuted(value: Boolean): Boolean {
        if (value == muted) return false
        muted = value
        return true
    }

    /** 取最近的栅格值，拖到两档之间时不会停在落不上硬件的音量上 */
    private fun snapToGrid(units: Int): Int = snapToGrid(units, minUnits, stepUnits)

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
        val min = range.min.coerceIn(MIN_VOLUME_UNITS, 0)
        val step = stepUnitsFor(range.res)
        val max = min + (range.max.coerceIn(min, 0) - min) / step * step
        return VolumeGrid(min, max, step)
    }

    private class VolumeGrid(val min: Int, val max: Int, val step: Int)

    /**
     * 设备步进对应的档位步长。
     * 大于 0.5dB 直接取设备步进；小于 0.5dB 时取不小于 0.5dB 的最细整数倍，
     * 既保住每档精确落栅格，也避免超细步进把档数撑到几百。
     */
    private fun stepUnitsFor(res: Int): Int = when {
        // 连续设备可写任意 1/256 dB 值
        res <= 0 -> BASE_STEP_UNITS
        res >= BASE_STEP_UNITS -> res
        else -> res * ceilDiv(BASE_STEP_UNITS, res)
    }
}

/** 向上取整的整数除法，除数为正 */
private fun ceilDiv(value: Int, divisor: Int): Int = -Math.floorDiv(-value, divisor)
