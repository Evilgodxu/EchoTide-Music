package com.yichao.evilgodxu.data.music.playback.usb

import com.yichao.evilgodxu.data.music.playback.UsbExclusiveDeviceInfo
import com.yichao.evilgodxu.data.music.playback.bitDepth

/**
 * 一次独占输出的档位：设备格式与写出采样率。
 *
 * [outputSampleRate] 与源采样率不同即由写出侧重采样，
 * 设备接不下源采样率时照样直送，不退回共享混音。
 */
internal data class UsbOutputPlan(
    val format: UsbAudioOutputFormat,
    val outputSampleRate: Int,
)

/**
 * 为解码输出挑选设备格式与写出采样率，优先逐位一致。
 *
 * 判据：PCM、声道相等、采样率在档；位深不足只能丢低位，一律不选。
 * 硬件音量可控时输出在设备侧已留有余量，原位深直出即可（16→16、24→24、32→32），
 * 缺档时才取更高的最窄一档；硬件音量不可控时信号由软件数字音量衰减，优先选更大位深
 * 保留量化和衰减余量（16/24 位源能升到 32 位就升，否则取设备可用的最大位深）。
 * 源采样率接不下时退回设备声明的档位重采样：取不高于源的最高档，没有则取最低档。
 * [declaredRates] 是设备另行声明的档位（UAC2 的时钟），为空表示只按描述符判。
 */
internal fun planUsbOutput(
    sampleRate: Int,
    channelCount: Int,
    sourceBitDepth: Int,
    candidates: List<UsbAudioOutputFormat>,
    declaredRates: List<Int> = emptyList(),
    hardwareVolumeControlled: Boolean = false,
): UsbOutputPlan? {
    if (sampleRate <= 0 || channelCount <= 0 || sourceBitDepth <= 0) return null
    val usable = candidates.filter { format ->
        format.formatTag == PCM_FORMAT_TAG &&
            format.channels == channelCount &&
            format.bitResolution >= sourceBitDepth
    }
    if (usable.isEmpty()) return null

    val direct = usable.filter { format ->
        rateAvailable(format, sampleRate) && rateDeclaredAs(declaredRates, sampleRate)
    }
    chooseBitDepth(direct, sourceBitDepth, hardwareVolumeControlled)?.let {
        return UsbOutputPlan(it, sampleRate)
    }

    // 连续区间取两端边界：够表达「降到最高档」与「升到最低档」两个方向
    val resampleRates = if (declaredRates.isNotEmpty()) {
        declaredRates.filter { rate -> usable.any { rateAvailable(it, rate) } }
    } else {
        usable.flatMap { format ->
            if (format.continuousRates) listOf(format.minRate, format.maxRate) else format.rates
        }.filter { it > 0 }.distinct()
    }
    val target = integerDivisorRate(sampleRate, resampleRates)
        ?: resampleRates.filter { it <= sampleRate }.maxOrNull()
        ?: resampleRates.minOrNull()
    if (target == null || target == sampleRate) return null
    val resampled = usable.filter { format ->
        rateAvailable(format, target) && rateDeclaredAs(declaredRates, target)
    }
    val chosen = chooseBitDepth(resampled, sourceBitDepth, hardwareVolumeControlled) ?: return null
    return UsbOutputPlan(chosen, target)
}

/**
 * 设备声明是否接得住这些参数，只按声明判，不实际接管。
 * 声明缺项按可接处理：真正成败留给接管后的协商。
 */
internal fun UsbExclusiveDeviceInfo.canServe(
    sampleRate: Int,
    channelCount: Int,
    sourceBitDepth: Int,
): Boolean {
    if (sampleRate <= 0 || channelCount <= 0 || sourceBitDepth <= 0) return false
    val rateOk = supportedSampleRates.isEmpty() || sampleRate in supportedSampleRates
    val channelOk = this.channelCount == null || this.channelCount == channelCount
    val depthOk = supportedEncodings.isEmpty() ||
        supportedEncodings.any { it.bitDepth >= sourceBitDepth }
    return rateOk && channelOk && depthOk
}

/**
 * 位深选择：硬件音量可控时原位深直出，缺档才向上取最窄档；
 * 软件音量衰减时优先最大位深保留余量，同位深仍取窄子槽。
 */
private fun chooseBitDepth(
    candidates: List<UsbAudioOutputFormat>,
    sourceBitDepth: Int,
    hardwareVolumeControlled: Boolean,
): UsbAudioOutputFormat? {
    if (candidates.isEmpty()) return null
    if (hardwareVolumeControlled) {
        return candidates.filter { it.bitResolution == sourceBitDepth }.narrowest()
            ?: candidates.filter { it.bitResolution >= sourceBitDepth }.narrowest()
    }
    return candidates.maxWithOrNull(
        compareBy<UsbAudioOutputFormat> { it.bitResolution }.thenByDescending { it.subslotBytes },
    )
}

private fun List<UsbAudioOutputFormat>.narrowest(): UsbAudioOutputFormat? =
    minWithOrNull(compareBy<UsbAudioOutputFormat> { it.bitResolution }.thenBy { it.subslotBytes })

/**
 * 采样率是否可用，未声明档位时视为可用。
 * UAC2 档位要问时钟才知道，否则全被挡。
 */
private fun rateAvailable(format: UsbAudioOutputFormat, sampleRate: Int): Boolean {
    val declaresNothing = format.rates.isEmpty() && !format.continuousRates
    return declaresNothing || format.supportsRate(sampleRate)
}

/** 设备另行声明的档位不含该采样率即不当作直送，转去重采样 */
private fun rateDeclaredAs(declaredRates: List<Int>, sampleRate: Int): Boolean =
    declaredRates.isEmpty() || sampleRate in declaredRates

/**
 * 取源的整数分之一档，降采样时抽头最少、混叠最干净。
 * 96k→48k、88.2k→44.1k、192k→96k 都走这一档，压不到再按最接近的档退。
 */
private fun integerDivisorRate(sourceRate: Int, rates: List<Int>): Int? =
    rates.filter { it > 0 && it < sourceRate && sourceRate % it == 0 }.maxOrNull()

/** 格式标签中表示 PCM（Type I）的取值 */
private const val PCM_FORMAT_TAG = 1
