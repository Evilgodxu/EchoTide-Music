package com.yichao.evilgodxu.data.music.playback.usb

import com.yichao.evilgodxu.data.music.playback.audio.UsbExclusiveDeviceInfo
import com.yichao.evilgodxu.data.music.playback.audio.bitDepth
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
 * 无需软件缩放样本时（硬件音量可控且未启用响度均衡等软件增益），原位深直出即可
 * （16→16、24→24、32→32），缺档时才取更高的最窄一档；需要软件数字音量或软件增益改写样本时，
 * 优先选比源位深大的最小档位保留量化与衰减余量，不跳到设备最大位深做无意义的抬升，
 * 没有更大档位才落回原位深。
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
    softwareGainActive: Boolean = false,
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
    chooseBitDepth(direct, sourceBitDepth, !hardwareVolumeControlled || softwareGainActive)?.let {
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
    val chosen = chooseBitDepth(
        resampled,
        sourceBitDepth,
        !hardwareVolumeControlled || softwareGainActive,
    ) ?: return null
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
 * 位深选择：原位深优先；需要向上时取比源位深大的最小档位，不取设备最大位深。
 * [preserveHeadroom] 为 false（硬件音量可控且没有软件增益）时原位深直出，缺档才向上取最窄档；
 * 为 true（软件数字音量或响度均衡等软件增益会缩放样本）时先取大于源位深的最窄档保留余量，
 * 没有更大档位才回到原位深。同位深取窄子槽。
 */
private fun chooseBitDepth(
    candidates: List<UsbAudioOutputFormat>,
    sourceBitDepth: Int,
    preserveHeadroom: Boolean,
): UsbAudioOutputFormat? {
    if (candidates.isEmpty()) return null
    val same = candidates.filter { it.bitResolution == sourceBitDepth }.narrowest()
    val higher = candidates.filter { it.bitResolution > sourceBitDepth }.narrowest()
    return if (preserveHeadroom) higher ?: same else same ?: higher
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
