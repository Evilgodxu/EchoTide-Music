package com.yichao.evilgodxu.data.music.playback.usb

import com.yichao.evilgodxu.data.music.playback.audio.HardwareVolumeRange
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 控制请求打错时设备静默忽略，须逐位核对 */
class UsbAudioRequestsTest {

    // 请求类型

    // bmRequestType 由三段拼成，逐段核对
    @Test
    fun `请求类型携带方向、类别与接收方`() {
        val inBit = 0x80
        val classType = 0x20
        val recipientInterface = 0x01
        val recipientEndpoint = 0x02

        assertEquals(recipientInterface or classType, UsbAudioRequests.OUT_INTERFACE)
        assertEquals(inBit or recipientInterface or classType, UsbAudioRequests.IN_INTERFACE)
        assertEquals(recipientEndpoint or classType, UsbAudioRequests.OUT_ENDPOINT)
        assertEquals(inBit or recipientEndpoint or classType, UsbAudioRequests.IN_ENDPOINT)
    }

    // wValue / wIndex

    @Test
    fun `功能单元取值打包控制与声道`() {
        // 选择子 0x02、声道 1 → 0x0201
        assertEquals(0x0201, UsbAudioRequests.featureUnitValue(UsbAudioRequests.CONTROL_VOLUME, 1))
        // 主控声道 0，低字节须为 0
        assertEquals(0x0200, UsbAudioRequests.featureUnitValue(UsbAudioRequests.CONTROL_VOLUME, 0))
    }

    @Test
    fun `功能单元索引打包单元与控制接口`() {
        assertEquals(0x0501, UsbAudioRequests.featureUnitIndex(unitId = 5, controlInterface = 1))
    }

    @Test
    fun `时钟取值与索引打包选择器与时钟`() {
        assertEquals(0x0100, UsbAudioRequests.clockValue(UsbAudioRequests.CONTROL_SAMPLING_FREQ))
        assertEquals(0x2A01, UsbAudioRequests.clockIndex(clockId = 42, controlInterface = 1))
    }

    // 溢出时高位落在高字节
    @Test
    fun `打包保留高字节`() {
        assertEquals(0xFF0A, UsbAudioRequests.featureUnitIndex(unitId = 0xFF, controlInterface = 0x0A))
        assertEquals(0xFF00, UsbAudioRequests.clockValue(0xFF))
    }

    // 采样率字节序

    @Test
    fun `UAC1 采样率为三字节小端`() {
        assertEquals(listOf(0x44, 0xAC, 0x00), UsbAudioRequests.uac1Rate(44100).map { it.toInt() and 0xFF })
        // 176.4kHz 用到第三个字节
        assertEquals(listOf(0x10, 0xB1, 0x02), UsbAudioRequests.uac1Rate(176400).map { it.toInt() and 0xFF })
    }

    @Test
    fun `UAC2 采样率为四字节小端`() {
        assertEquals(
            listOf(0x80, 0xBB, 0x00, 0x00),
            UsbAudioRequests.uac2Rate(48000).map { it.toInt() and 0xFF },
        )
    }

    @Test
    fun `采样率按自身字节序往返一致`() {
        assertEquals(44100, UsbAudioRequests.unsigned24(UsbAudioRequests.uac1Rate(44100), 0))
    }

    // 音量值

    // 1/256dB 有符号，负值补码往返
    @Test
    fun `音量取值为 16 位有符号`() {
        assertEquals(listOf(0x00, 0xF6), UsbAudioRequests.volumeValue(-2560).map { it.toInt() and 0xFF })
        assertEquals(-2560, UsbAudioRequests.signed16(UsbAudioRequests.volumeValue(-2560), 0))
        assertEquals(0, UsbAudioRequests.signed16(UsbAudioRequests.volumeValue(0), 0))
    }

    // UAC1 的区间由 MIN / MAX / RES 三次应答拼成
    @Test
    fun `UAC1 音量区间取三次应答`() {
        val range = UsbAudioRequests.volumeRange(
            minReply = UsbAudioRequests.volumeValue(-12800),
            maxReply = UsbAudioRequests.volumeValue(0),
            res = 128,
        )

        assertEquals(HardwareVolumeRange(min = -12800, max = 0, res = 128), range)
    }

    // 下限不低于上限即无从表达区间，按不支持硬件音量处理
    @Test
    fun `UAC1 音量区间下限不低于上限时无效`() {
        assertNull(
            UsbAudioRequests.volumeRange(
                minReply = UsbAudioRequests.volumeValue(0),
                maxReply = UsbAudioRequests.volumeValue(0),
                res = 128,
            )
        )
    }
}
