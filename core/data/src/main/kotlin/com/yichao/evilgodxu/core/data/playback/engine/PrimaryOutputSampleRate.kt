package com.yichao.evilgodxu.core.data.playback.engine

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioTrack
import com.yichao.evilgodxu.core.audio.pipeline.SharedOutputSampleRate

/**
 * 共享输出目标采样率：读当前主输出播放线程的采样率，供共享写出端对齐。
 *
 * 蓝牙、HDMI、USB 等连接时音乐由各自的输出线程或直通档位承担，主输出采样率不代表它们；
 * 这类输出在位时返回 null 保持直通交给系统处理，避免按错误目标率二次重采样。
 */
class PrimaryOutputSampleRate(context: Context) : SharedOutputSampleRate {

    private val audioManager = context.applicationContext.getSystemService(AudioManager::class.java)

    override fun currentSampleRate(): Int? {
        if (!routesOnPrimaryOutput()) return null
        val manager = audioManager ?: return null
        val reported = runCatching { manager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE) }
            .getOrNull()
            ?.toIntOrNull()
        if (reported != null && reported > 0) return reported
        return runCatching { AudioTrack.getNativeOutputSampleRate(AudioManager.STREAM_MUSIC) }
            .getOrNull()
            ?.takeIf { it > 0 }
    }

    /** 只有独立输出通路的设备都不在位时才信任主输出采样率；读不到设备列表按不可信处理 */
    private fun routesOnPrimaryOutput(): Boolean {
        val manager = audioManager ?: return false
        val devices = runCatching { manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }
            .getOrNull()
            ?: return false
        return devices.none { it.type in DETACHED_OUTPUT_TYPES }
    }

    private companion object {
        /** 走独立输出线程或直通档位的设备类型 */
        val DETACHED_OUTPUT_TYPES: Set<Int> = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_HDMI,
            AudioDeviceInfo.TYPE_HDMI_ARC,
            AudioDeviceInfo.TYPE_HDMI_EARC,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_ACCESSORY,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_HEARING_AID,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
        )
    }
}