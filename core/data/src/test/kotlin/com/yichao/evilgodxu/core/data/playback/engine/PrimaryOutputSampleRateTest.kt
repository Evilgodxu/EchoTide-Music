package com.yichao.evilgodxu.core.data.playback.engine

import android.media.AudioDeviceInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 主输出采样率适用判定：媒体实际路由优先，独立通路退回直通 */
class PrimaryOutputSampleRateTest {

    @Test
    fun `媒体实际路由在主输出时可用主输出采样率`() {
        assertTrue(
            PrimaryOutputSampleRate.usesPrimaryOutput(
                activeMediaTypes = listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER),
                connectedTypes = listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
            ),
        )
    }

    @Test
    fun `媒体实际路由在独立通路上时退回直通`() {
        assertFalse(
            PrimaryOutputSampleRate.usesPrimaryOutput(
                activeMediaTypes = listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
                connectedTypes = listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
            ),
        )
        assertFalse(
            PrimaryOutputSampleRate.usesPrimaryOutput(
                activeMediaTypes = listOf(AudioDeviceInfo.TYPE_USB_HEADSET),
                connectedTypes = listOf(AudioDeviceInfo.TYPE_USB_HEADSET),
            ),
        )
        assertFalse(
            PrimaryOutputSampleRate.usesPrimaryOutput(
                activeMediaTypes = listOf(AudioDeviceInfo.TYPE_HDMI_ARC),
                connectedTypes = listOf(AudioDeviceInfo.TYPE_HDMI_ARC),
            ),
        )
    }

    @Test
    fun `媒体路由读不到或为空时按全部已连接设备判断`() {
        assertFalse(
            PrimaryOutputSampleRate.usesPrimaryOutput(
                activeMediaTypes = null,
                connectedTypes = listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP),
            ),
        )
        assertFalse(
            PrimaryOutputSampleRate.usesPrimaryOutput(
                activeMediaTypes = emptyList(),
                connectedTypes = listOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO),
            ),
        )
        assertTrue(
            PrimaryOutputSampleRate.usesPrimaryOutput(
                activeMediaTypes = null,
                connectedTypes = listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_WIRED_HEADPHONES),
            ),
        )
    }

    @Test
    fun `Android 17 新增蓝牙 LE 类型同样按独立通路处理`() {
        // 平台数值：30=TYPE_BLE_BROADCAST、33=TYPE_BLE_HEARING_AID、34=TYPE_BLE_CENTRAL、35=TYPE_BLE_CENTRAL_BROADCAST
        listOf(30, 33, 34, 35).forEach { type ->
            assertFalse(
                "类型 $type 应退回直通",
                PrimaryOutputSampleRate.usesPrimaryOutput(listOf(type), listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)),
            )
        }
        listOf(
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_HEARING_AID,
        ).forEach { type ->
            assertFalse(
                "类型 $type 应退回直通",
                PrimaryOutputSampleRate.usesPrimaryOutput(null, listOf(type)),
            )
        }
    }
}