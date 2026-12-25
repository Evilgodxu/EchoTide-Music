package com.yichao.evilgodxu.data.music.playback.audio
import android.media.AudioDeviceInfo

// USB 输出：设备、耳机、配件三类
internal val USB_OUTPUT_TYPES = setOf(
    AudioDeviceInfo.TYPE_USB_DEVICE,
    AudioDeviceInfo.TYPE_USB_HEADSET,
    AudioDeviceInfo.TYPE_USB_ACCESSORY,
)

/** 输出编码，取写出侧实际生效的位深 */
enum class OutputEncoding {
    PCM_8BIT,
    PCM_16BIT,
    PCM_24BIT,
    PCM_32BIT,
    PCM_FLOAT,
}

/** 独占接管的设备；已从系统音频消失，只能由接管方给出 */
data class UsbExclusiveDeviceInfo(
    val name: String,
    /** 设备声明的采样率，UAC2 档位由时钟查询补入 */
    val supportedSampleRates: List<Int>,
    /** 有效位深对应的写出编码，升序去重 */
    val supportedEncodings: List<OutputEncoding>,
    /** 设备声明的通道数 */
    val channelCount: Int?,
    /** UAC 版本，0 为未找到 AudioControl */
    val uacVersion: Int? = null,
)

/** 编码承载的位深，浮点按 32 位计 */
internal val OutputEncoding.bitDepth: Int
    get() = when (this) {
        OutputEncoding.PCM_8BIT -> 8
        OutputEncoding.PCM_16BIT -> 16
        OutputEncoding.PCM_24BIT -> 24
        OutputEncoding.PCM_32BIT, OutputEncoding.PCM_FLOAT -> 32
    }

/** 有效位深转展示编码，归不了一档返回 null */
internal fun outputEncodingOfBitDepth(bitDepth: Int): OutputEncoding? = when (bitDepth) {
    8 -> OutputEncoding.PCM_8BIT
    16 -> OutputEncoding.PCM_16BIT
    24 -> OutputEncoding.PCM_24BIT
    32 -> OutputEncoding.PCM_32BIT
    else -> null
}
