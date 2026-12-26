package com.yichao.evilgodxu.core.data.playback.engine

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import com.yichao.evilgodxu.core.audio.pipeline.SharedOutputSampleRate

/**
 * 共享输出目标采样率：读当前主输出播放线程的采样率，供共享写出端对齐。
 *
 * 蓝牙、HDMI、USB 等独立输出通路承接媒体时，主输出采样率不代表它们；
 * 这类路由成立时返回 null 保持直通交给系统处理，避免按错误目标率二次重采样。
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

    /**
     * 媒体实际路由是否仍落在主输出：Android 13+ 优先问系统媒体策略会走的设备，
     * 耳机连着但媒体还走扬声器时不会被误判为独立通路；读不到或旧版本再退回全部输出设备。
     */
    private fun routesOnPrimaryOutput(): Boolean {
        val manager = audioManager ?: return false
        val connectedTypes = runCatching { manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }
            .getOrNull()
            ?.map { it.type }
            ?: return false
        return usesPrimaryOutput(activeMediaOutputTypes(manager), connectedTypes)
    }

    private fun activeMediaOutputTypes(manager: AudioManager): List<Int>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val devices = runCatching { manager.getAudioDevicesForAttributes(MEDIA_ATTRIBUTES) }
            .getOrNull()
            ?: return null
        return devices
            .filter { it.type != AudioDeviceInfo.TYPE_REMOTE_SUBMIX }
            .map { it.type }
            .takeIf { it.isNotEmpty() }
    }

    internal companion object {
        // 延迟构建：纯路由判定单测不依赖 Android Framework 构建器
        private val MEDIA_ATTRIBUTES: AudioAttributes by lazy {
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
        }

        /** 只有媒体实际输出里没有独立通路的设备时，主输出采样率才代表应用侧共享轨道 */
        internal fun usesPrimaryOutput(activeMediaTypes: List<Int>?, connectedTypes: List<Int>): Boolean {
            val types = activeMediaTypes?.takeIf { it.isNotEmpty() } ?: connectedTypes
            return types.none { it in DETACHED_OUTPUT_TYPES }
        }

        /**
         * 走独立输出线程或直通档位的设备类型。
         * 蓝牙 LE Audio 的广播/中枢类型 API 级别高于 minSdk 且部分带 FlaggedApi，
         * 这里直接写平台上层已固定的数值，避免为比较整数引入新版本常量。
         */
        private val DETACHED_OUTPUT_TYPES: Set<Int> = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_HEARING_AID,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            30, // AudioDeviceInfo.TYPE_BLE_BROADCAST
            33, // AudioDeviceInfo.TYPE_BLE_HEARING_AID
            34, // AudioDeviceInfo.TYPE_BLE_CENTRAL
            35, // AudioDeviceInfo.TYPE_BLE_CENTRAL_BROADCAST
            AudioDeviceInfo.TYPE_HDMI,
            AudioDeviceInfo.TYPE_HDMI_ARC,
            AudioDeviceInfo.TYPE_HDMI_EARC,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_USB_ACCESSORY,
            AudioDeviceInfo.TYPE_USB_HEADSET,
        )
    }
}