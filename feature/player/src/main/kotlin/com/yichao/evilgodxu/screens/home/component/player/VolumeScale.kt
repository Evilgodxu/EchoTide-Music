package com.yichao.evilgodxu.screens.home.component.player

import android.content.Context
import com.yichao.evilgodxu.data.music.playback.audio.EXCLUSIVE_VOLUME_MIN_UNITS
import com.yichao.evilgodxu.data.music.playback.audio.EXCLUSIVE_VOLUME_STEP_UNITS
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import kotlin.math.abs
import kotlin.math.roundToInt

/** 音量刻度：档位映射到展示文本，媒体为整数档、独占为分贝 */
internal sealed interface VolumeScale {
    val level: Int
    val min: Int
    val max: Int

    val fraction: Float
        get() = if (max <= min) 0f else (level - min).toFloat() / (max - min)

    fun label(step: Int): String

    fun withLevel(newLevel: Int): VolumeScale
}

internal data class LevelScale(
    override val level: Int,
    override val min: Int,
    override val max: Int,
) : VolumeScale {
    override fun label(step: Int): String = step.toString()

    override fun withLevel(newLevel: Int): VolumeScale = copy(level = newLevel)
}

internal data class DecibelScale(
    override val level: Int,
    override val min: Int,
    override val max: Int,
    val minUnits: Int,
    val stepUnits: Int,
) : VolumeScale {
    override fun label(step: Int): String = formatVolumeDb(minUnits + step * stepUnits)

    override fun withLevel(newLevel: Int): VolumeScale = copy(level = newLevel)
}

/** 归一化进度换算为最近档位，钳在区间内 */
internal fun volumeStepAt(fraction: Float, min: Int, max: Int): Int {
    if (max <= min) return min
    val clamped = fraction.coerceIn(0f, 1f)
    return (min + clamped * (max - min)).roundToInt().coerceIn(min, max)
}

/** 1/256 dB 刻度转为最多一位小数的分贝文本，整数省略小数位 */
internal fun formatVolumeDb(units: Int): String {
    val tenths = (units * 10.0 / 256).roundToInt()
    val sign = if (tenths < 0) "-" else ""
    val absTenths = abs(tenths)
    val whole = absTenths / 10
    val frac = absTenths % 10
    val number = if (frac == 0) whole.toString() else "$whole.$frac"
    return "$sign$number dB"
}

/** 音量刻度的读写口，浮层状态持有者可注入内存实现 */
internal interface VolumeScaleIo {
    fun read(): VolumeScale

    fun write(step: Int)
}

/** 按当前播放链路读取并写回音量：独占走服务刻度，其余走系统媒体音量 */
internal class VolumeScaleController(
    context: Context,
    private val playbackState: MusicPlaybackState,
) : VolumeScaleIo {
    private val output = OutputVolumeController(context, playbackState)

    override fun read(): VolumeScale {
        val current = output.current()
        if (playbackState.usbExclusiveClaimed) {
            val snapshot = playbackState.exclusiveVolumeScale?.invoke()
            if (snapshot != null && snapshot.stepUnits > 0) {
                val max = ((snapshot.maxUnits - snapshot.minUnits) / snapshot.stepUnits).coerceAtLeast(0)
                val level = ((snapshot.currentUnits - snapshot.minUnits) / snapshot.stepUnits).coerceIn(0, max)
                return DecibelScale(level, 0, max, snapshot.minUnits, snapshot.stepUnits)
            }
            return DecibelScale(
                level = current.level,
                min = 0,
                max = current.max.coerceAtLeast(1),
                minUnits = EXCLUSIVE_VOLUME_MIN_UNITS,
                stepUnits = EXCLUSIVE_VOLUME_STEP_UNITS,
            )
        }
        return LevelScale(
            level = current.level,
            min = 0,
            max = current.max.coerceAtLeast(1),
        )
    }

    override fun write(step: Int) = output.set(step)
}
