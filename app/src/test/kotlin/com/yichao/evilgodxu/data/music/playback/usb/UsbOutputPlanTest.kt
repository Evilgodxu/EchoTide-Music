package com.yichao.evilgodxu.data.music.playback.usb

import com.yichao.evilgodxu.data.music.playback.audio.OutputEncoding
import com.yichao.evilgodxu.data.music.playback.audio.UsbExclusiveDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 不能逐位原样送出就退回平台路径 */
class UsbOutputPlanTest {

    @Test
    fun `硬件音量可控时 24 位源优先原样选择 24 位`() {
        val plan = planUsbOutput(
            sampleRate = 44100,
            channelCount = 2,
            sourceBitDepth = 24,
            candidates = listOf(
                format(altSetting = 3, subslotBytes = 4, bitResolution = 32),
                format(altSetting = 2, subslotBytes = 3, bitResolution = 24),
            ),
            hardwareVolumeControlled = true,
        )

        assertEquals(2, plan?.format?.altSetting)
    }

    @Test
    fun `软件音量衰减时 24 位源取比源位深大的最小档 32 位`() {
        val plan = planUsbOutput(
            sampleRate = 44100,
            channelCount = 2,
            sourceBitDepth = 24,
            candidates = listOf(
                format(altSetting = 3, subslotBytes = 4, bitResolution = 32),
                format(altSetting = 2, subslotBytes = 3, bitResolution = 24),
            ),
            hardwareVolumeControlled = false,
        )

        assertEquals(3, plan?.format?.altSetting)
    }

    @Test
    fun `软件音量衰减时 24 位源没有 32 位仍保持 24 位`() {
        val plan = planUsbOutput(
            sampleRate = 44100,
            channelCount = 2,
            sourceBitDepth = 24,
            candidates = listOf(format(altSetting = 2, subslotBytes = 3, bitResolution = 24)),
            hardwareVolumeControlled = false,
        )

        assertEquals(2, plan?.format?.altSetting)
    }

    @Test
    fun `没有 24 位档位时 24 位源退回 32 位`() {
        val plan = planUsbOutput(
            sampleRate = 44100,
            channelCount = 2,
            sourceBitDepth = 24,
            candidates = listOf(format(altSetting = 3, subslotBytes = 4, bitResolution = 32)),
        )

        assertEquals(3, plan?.format?.altSetting)
    }

    // 同有效位深取更窄子槽
    @Test
    fun `位深相同时优先更窄的子槽`() {
        val plan = planUsbOutput(
            sampleRate = 44100,
            channelCount = 2,
            sourceBitDepth = 24,
            candidates = listOf(
                format(altSetting = 4, subslotBytes = 4, bitResolution = 24),
                format(altSetting = 1, subslotBytes = 3, bitResolution = 24),
            ),
        )

        assertEquals(1, plan?.format?.altSetting)
    }

    // 有效位深不足，宽槽也丢低位
    @Test
    fun `拒绝比源更浅的位深`() {
        val plan = planUsbOutput(
            sampleRate = 96000,
            channelCount = 2,
            sourceBitDepth = 32,
            candidates = listOf(
                format(subslotBytes = 4, bitResolution = 24),
                format(altSetting = 2, subslotBytes = 2, bitResolution = 16),
            ),
        )

        assertNull(plan)
    }

    // 硬件音量可控时 16 位源原位深直出，不强行升到 24 位换档
    @Test
    fun `硬件音量可控时 16 位源优先原样选择 16 位模式`() {
        val plan = planUsbOutput(
            sampleRate = 48000,
            channelCount = 2,
            sourceBitDepth = 16,
            candidates = listOf(
                format(altSetting = 1, subslotBytes = 2, bitResolution = 16),
                format(altSetting = 2, subslotBytes = 3, bitResolution = 24),
                format(altSetting = 3, subslotBytes = 4, bitResolution = 32),
            ),
            hardwareVolumeControlled = true,
        )

        assertEquals(1, plan?.format?.altSetting)
    }

    @Test
    fun `软件音量衰减时 16 位源取比源位深大的最小档位不跳到 32 位`() {
        val plan = planUsbOutput(
            sampleRate = 48000,
            channelCount = 2,
            sourceBitDepth = 16,
            candidates = listOf(
                format(altSetting = 1, subslotBytes = 2, bitResolution = 16),
                format(altSetting = 2, subslotBytes = 3, bitResolution = 24),
                format(altSetting = 3, subslotBytes = 4, bitResolution = 32),
            ),
            hardwareVolumeControlled = false,
        )

        assertEquals(2, plan?.format?.altSetting)
    }

    @Test
    fun `软件音量衰减时 16 位源没有更大档位就留在 16 位`() {
        val plan = planUsbOutput(
            sampleRate = 48000,
            channelCount = 2,
            sourceBitDepth = 16,
            candidates = listOf(format(altSetting = 1, subslotBytes = 2, bitResolution = 16)),
            hardwareVolumeControlled = false,
        )

        assertEquals(1, plan?.format?.altSetting)
    }

    @Test
    fun `软件音量衰减时向上取档在多位深候选中仍取窄子槽`() {
        val plan = planUsbOutput(
            sampleRate = 48000,
            channelCount = 2,
            sourceBitDepth = 16,
            candidates = listOf(
                format(altSetting = 3, subslotBytes = 4, bitResolution = 24),
                format(altSetting = 2, subslotBytes = 3, bitResolution = 24),
                format(altSetting = 4, subslotBytes = 4, bitResolution = 32),
            ),
            hardwareVolumeControlled = false,
        )

        assertEquals(2, plan?.format?.altSetting)
    }

    @Test
    fun `软件音量衰减时 16 位源只有 24 位档就选 24 位`() {
        val plan = planUsbOutput(
            sampleRate = 48000,
            channelCount = 2,
            sourceBitDepth = 16,
            candidates = listOf(
                format(altSetting = 1, subslotBytes = 2, bitResolution = 16),
                format(altSetting = 2, subslotBytes = 3, bitResolution = 24),
            ),
            hardwareVolumeControlled = false,
        )

        assertEquals(2, plan?.format?.altSetting)
    }

    // 硬件音量可控时设备没有 16 位档才向上取最窄档
    @Test
    fun `硬件音量可控时没有 16 位档位退回 24 位`() {
        val plan = planUsbOutput(
            sampleRate = 48000,
            channelCount = 2,
            sourceBitDepth = 16,
            candidates = listOf(
                format(altSetting = 2, subslotBytes = 3, bitResolution = 24),
                format(altSetting = 3, subslotBytes = 4, bitResolution = 32),
            ),
            hardwareVolumeControlled = true,
        )

        assertEquals(2, plan?.format?.altSetting)
    }

    @Test
    fun `硬件音量可控但启用响度均衡时抬一档位深保留增益余量`() {
        val plan = planUsbOutput(
            sampleRate = 44100,
            channelCount = 2,
            sourceBitDepth = 16,
            candidates = listOf(
                format(altSetting = 1, subslotBytes = 2, bitResolution = 16),
                format(altSetting = 2, subslotBytes = 3, bitResolution = 24),
                format(altSetting = 3, subslotBytes = 4, bitResolution = 32),
            ),
            hardwareVolumeControlled = true,
            softwareGainActive = true,
        )

        assertEquals(2, plan?.format?.altSetting)
    }

    @Test
    fun `启用响度均衡但设备没有更大档位时留在原位深`() {
        val plan = planUsbOutput(
            sampleRate = 48000,
            channelCount = 2,
            sourceBitDepth = 16,
            candidates = listOf(format(altSetting = 1, subslotBytes = 2, bitResolution = 16)),
            hardwareVolumeControlled = true,
            softwareGainActive = true,
        )

        assertEquals(1, plan?.format?.altSetting)
    }

    // 声道不匹配不映射，只送原样
    @Test
    fun `声道数不匹配被拒绝`() {
        val plan = planUsbOutput(
            sampleRate = 44100,
            channelCount = 1,
            sourceBitDepth = 16,
            candidates = listOf(format(channels = 2)),
        )

        assertNull(plan)
    }

    @Test
    fun `非 PCM 格式被拒绝`() {
        val plan = planUsbOutput(
            sampleRate = 44100,
            channelCount = 2,
            sourceBitDepth = 24,
            candidates = listOf(format(formatTag = 0)),
        )

        assertNull(plan)
    }

    // UAC2 无声明档位不得判不支持
    @Test
    fun `未声明采样率的格式可接受`() {
        val plan = planUsbOutput(
            sampleRate = 176400,
            channelCount = 2,
            sourceBitDepth = 24,
            candidates = listOf(format(rates = emptyList())),
        )

        assertEquals(1, plan?.format?.altSetting)
    }

    // 声明不含源采样率不算拒绝：降到整分档照样独占
    @Test
    fun `声明的采样率不含源采样率时改走重采样`() {
        val plan = planUsbOutput(
            sampleRate = 176400,
            channelCount = 2,
            sourceBitDepth = 24,
            candidates = listOf(format(rates = listOf(44100, 48000))),
        )

        assertEquals(44100, plan?.outputSampleRate)
    }

    @Test
    fun `连续范围按边界判定`() {
        val candidates = listOf(format(rates = emptyList(), continuousRates = true, minRate = 44100, maxRate = 96000))

        assertEquals(88200, planUsbOutput(88200, 2, 24, candidates)?.outputSampleRate)
        assertEquals(96000, planUsbOutput(192000, 2, 24, candidates)?.outputSampleRate)
    }

    @Test
    fun `空或无效输入返回空`() {
        assertNull(planUsbOutput(44100, 2, 24, emptyList()))
        assertNull("采样率未知时不挑格式", planUsbOutput(0, 2, 24, listOf(format())))
        assertNull("声道数未知时不挑格式", planUsbOutput(44100, 0, 24, listOf(format())))
    }

    // 设备只声明 44.1/48 时，96k 源降到 48k，链路仍是独占
    @Test
    fun `源采样率接不下时降到整数分之一档`() {
        val plan = planUsbOutput(
            sampleRate = 96000,
            channelCount = 2,
            sourceBitDepth = 24,
            candidates = listOf(format(rates = listOf(44100, 48000))),
        )

        assertEquals(48000, plan?.outputSampleRate)
        assertEquals(1, plan?.format?.altSetting)
    }

    // 88.2k 降到 44.1k 是整数分之一，优于量级更近的 48k
    @Test
    fun `八十八点二k优先落到四十四点一k`() {
        val plan = planUsbOutput(
            sampleRate = 88200,
            channelCount = 2,
            sourceBitDepth = 24,
            candidates = listOf(format(rates = listOf(44100, 48000))),
        )

        assertEquals(44100, plan?.outputSampleRate)
    }

    // UAC2 的档位只在时钟上，描述符不给档位时照样要按声明重采样
    @Test
    fun `描述符没档位时按时钟声明重采样`() {
        val plan = planUsbOutput(
            sampleRate = 96000,
            channelCount = 2,
            sourceBitDepth = 24,
            candidates = listOf(format(rates = emptyList())),
            declaredRates = listOf(44100, 48000),
        )

        assertEquals(48000, plan?.outputSampleRate)
    }

    @Test
    fun `源采样率低于设备全部档位时升到最低档`() {
        val plan = planUsbOutput(
            sampleRate = 32000,
            channelCount = 2,
            sourceBitDepth = 16,
            candidates = listOf(format(rates = listOf(44100, 48000))),
        )

        assertEquals(44100, plan?.outputSampleRate)
    }

    // 让出设备后，这一判据决定下一曲能否收回
    @Test
    fun `声明里没有的采样率判不可接管`() {
        val info = UsbExclusiveDeviceInfo(
            name = "DAC",
            supportedSampleRates = listOf(44100, 48000),
            supportedEncodings = listOf(OutputEncoding.PCM_24BIT),
            channelCount = 2,
        )

        assertFalse(info.canServe(96000, 2, 24))
        assertTrue(info.canServe(48000, 2, 24))
    }

    @Test
    fun `声明缺项按可接管处理`() {
        val info = UsbExclusiveDeviceInfo(
            name = "DAC",
            supportedSampleRates = emptyList(),
            supportedEncodings = emptyList(),
            channelCount = null,
        )

        assertTrue(info.canServe(192000, 2, 24))
    }

    @Test
    fun `位深不够或声道不符都判不可接管`() {
        val info = UsbExclusiveDeviceInfo(
            name = "DAC",
            supportedSampleRates = listOf(48000),
            supportedEncodings = listOf(OutputEncoding.PCM_16BIT),
            channelCount = 2,
        )

        assertFalse("16 位设备装不下 24 位源", info.canServe(48000, 2, 24))
        assertFalse("声道不符", info.canServe(48000, 6, 16))
        assertTrue(info.canServe(48000, 2, 16))
    }

    private fun format(
        altSetting: Int = 1,
        channels: Int = 2,
        subslotBytes: Int = 3,
        bitResolution: Int = 24,
        formatTag: Int = 1,
        rates: List<Int> = listOf(44100, 48000),
        continuousRates: Boolean = false,
        minRate: Int = 0,
        maxRate: Int = 0,
    ): UsbAudioOutputFormat = UsbAudioOutputFormat(
        interfaceNumber = 2,
        altSetting = altSetting,
        endpointAddress = 0x01,
        maxPacketBytes = 192,
        interval = 1,
        syncType = UsbAudioSyncType.ASYNCHRONOUS,
        feedbackEndpoint = 0x81,
        feedbackMaxPacketBytes = 4,
        formatTag = formatTag,
        channels = channels,
        subslotBytes = subslotBytes,
        bitResolution = bitResolution,
        continuousRates = continuousRates,
        minRate = minRate,
        maxRate = maxRate,
        rates = rates,
        rateControlOnEndpoint = false,
        clockId = 41,
        terminalLink = 1,
    )
}
