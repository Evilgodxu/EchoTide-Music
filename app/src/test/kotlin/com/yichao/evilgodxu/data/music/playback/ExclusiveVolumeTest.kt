package com.yichao.evilgodxu.data.music.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/** 音量以 1/256 dB 为事实，档位刻度无硬件时 0.5dB、接管后跟随设备步进 */
class ExclusiveVolumeTest {

    private val tolerance = 0.0005f

    // 默认 -30dB，起播不满幅
    @Test
    fun `默认音量为负三十分贝`() {
        val volume = ExclusiveVolume()

        assertEquals(EXCLUSIVE_VOLUME_DEFAULT_UNITS, volume.currentVolumeUnits)
        assertEquals(EXCLUSIVE_VOLUME_STEPS - 60, volume.currentStep)
        assertEquals(10f.pow(-30f / 20f), volume.gain(), tolerance)
    }

    // 0 档 -80dB 即 1e-4，非零
    @Test
    fun `最低档为负八十分贝`() {
        val volume = ExclusiveVolume()
        volume.setStep(0)

        assertEquals(1e-4f, volume.gain(), tolerance)
    }

    // 写入带钳制，如实回答是否真的变了
    @Test
    fun `设置档位会钳制并回报变化`() {
        val volume = ExclusiveVolume()

        assertTrue(volume.setStep(volume.currentStep + 1))
        assertFalse("同值写入不算变化", volume.setStep(volume.currentStep))
        assertTrue(volume.setStep(EXCLUSIVE_VOLUME_STEPS + 10))
        assertEquals(EXCLUSIVE_VOLUME_STEPS, volume.currentStep)
        assertEquals(0, volume.currentVolumeUnits)
        volume.setStep(-10)
        assertEquals(0, volume.currentStep)
    }

    // 静音只归零增益，音量保留
    @Test
    fun `静音不丢失当前音量`() {
        val volume = ExclusiveVolume()
        val units = volume.currentVolumeUnits

        assertTrue(volume.setMuted(true))
        assertEquals(0f, volume.gain(), tolerance)
        assertEquals(units, volume.currentVolumeUnits)
        volume.setMuted(false)
        assertEquals(10f.pow(-30f / 20f), volume.gain(), tolerance)
    }

    // 区间内的档位交给设备，软件不再衰减
    @Test
    fun `硬件音量覆盖的档位增益为满幅`() {
        val volume = ExclusiveVolume()
        volume.setHardwareRange(HardwareVolumeRange(min = -12800, max = 0, res = 128))

        volume.setStep(volume.currentMaxStep)
        assertEquals(0, volume.hardwareValue())
        assertEquals(1f, volume.gain(), tolerance)

        volume.setStep(volume.currentMaxStep - 20)
        assertEquals(-2560, volume.hardwareValue())
        assertEquals(1f, volume.gain(), tolerance)
    }

    // 区间随设备收窄，档位序号以区间下限为 0
    @Test
    fun `档位区间随设备能力收窄`() {
        val volume = ExclusiveVolume()
        volume.setHardwareRange(HardwareVolumeRange(min = -12800, max = 0, res = 128))

        assertEquals(0, volume.currentMinStep)
        assertEquals(100, volume.currentMaxStep)
        assertEquals(40, volume.currentStep)
        assertEquals(-7680, volume.hardwareValue())

        volume.setStep(volume.currentMaxStep + 10)
        assertEquals(volume.currentMaxStep, volume.currentStep)
    }

    // 归还设备后回到全数字衰减
    @Test
    fun `清除硬件区间后恢复数字衰减`() {
        val volume = ExclusiveVolume()
        volume.setHardwareRange(HardwareVolumeRange(min = -12800, max = 0, res = 128))
        volume.setStep(volume.currentMaxStep - 20)
        volume.setHardwareRange(null)

        assertEquals(-2560, volume.currentVolumeUnits)
        assertEquals(10f.pow(-10f / 20f), volume.gain(), tolerance)
    }

    @Test
    fun `硬件接管且未静音时无需软件倍率，静音仍须软件归零`() {
        val volume = ExclusiveVolume()
        volume.setHardwareRange(HardwareVolumeRange(min = -10752, max = 0, res = 128))

        assertNull(volume.softwareGain())
        volume.setMuted(true)
        assertEquals(0f, volume.softwareGain()!!, tolerance)
        volume.setMuted(false)
        assertNull(volume.softwareGain())
        volume.setHardwareRange(null)
        assertEquals(10f.pow(-30f / 20f), volume.softwareGain()!!, tolerance)
    }

    // 区间放宽不改动音量
    @Test
    fun `清除硬件区间后档位区间复原`() {
        val volume = ExclusiveVolume()
        volume.setHardwareRange(HardwareVolumeRange(min = -12800, max = 0, res = 128))

        assertFalse(volume.setHardwareRange(null))
        assertEquals(0, volume.currentMinStep)
        assertEquals(EXCLUSIVE_VOLUME_STEPS, volume.currentMaxStep)
    }

    // 设备步进粗于 0.5dB：档位粒度随之变粗，每档都精确落在硬件栅格上
    @Test
    fun `档位步长跟随设备步进`() {
        val volume = ExclusiveVolume()
        volume.setHardwareRange(HardwareVolumeRange(min = -10752, max = 0, res = 256))

        assertEquals(42, volume.currentMaxStep)
        volume.setStep(42)
        assertEquals(0, volume.hardwareValue())
        volume.setStep(41)
        assertEquals(-256, volume.hardwareValue())
        assertEquals(1f, volume.gain(), tolerance)
    }

    // 设备步进细于 0.5dB：取不小于 0.5dB 的最细整数倍，仍精确落栅格
    @Test
    fun `细于半档的设备按最细整数倍取步长`() {
        val volume = ExclusiveVolume()
        volume.setHardwareRange(HardwareVolumeRange(min = -10752, max = 0, res = 51))

        // 153 个单位的档位步长即 0.6dB，上限向内对齐后为 -42
        assertEquals(70, volume.currentMaxStep)
        volume.setStep(70)
        assertEquals(-42, volume.hardwareValue())
        assertEquals(1f, volume.gain(), tolerance)
    }

    // 连续设备可写任意 1/256dB，步长回到 0.5dB 基准
    @Test
    fun `连续步进的设备按半档取步长`() {
        val volume = ExclusiveVolume()
        volume.setHardwareRange(HardwareVolumeRange(min = -10752, max = 0, res = 0))

        assertEquals(84, volume.currentMaxStep)
        volume.setStep(84)
        assertEquals(0, volume.hardwareValue())
    }

    // 高于 0dB 的档位没有对应源量程，上限收口到 0dB
    @Test
    fun `设备上限高于零分贝时收口到零分贝`() {
        val volume = ExclusiveVolume()
        volume.setHardwareRange(HardwareVolumeRange(min = -2560, max = 512, res = 128))

        volume.setStep(volume.currentMaxStep)
        assertEquals(0, volume.hardwareValue())
    }

    // 接管时把已有音量对齐到设备栅格
    @Test
    fun `接管时把音量对齐到设备栅格`() {
        val volume = ExclusiveVolume()

        volume.setHardwareRange(HardwareVolumeRange(min = -10000, max = 0, res = 256))

        assertEquals(-7696, volume.currentVolumeUnits)
        assertEquals(-7696, volume.hardwareValue())
    }

    // 硬件写入失败回退数字衰减时，按设备当前硬件音量补偿，不重复叠加整份衰减
    @Test
    fun `回退数字衰减按设备当前音量补偿`() {
        val volume = ExclusiveVolume()

        // 设备在满幅 0dB：软件承担完整 -30dB
        volume.setHardwareRange(null, fallbackHardwareUnits = 0)
        assertEquals(10f.pow(-30f / 20f), volume.gain(), tolerance)

        // 设备本身已在 -30dB：软件不再叠加
        volume.setHardwareRange(null, fallbackHardwareUnits = -7680)
        assertEquals(1f, volume.gain(), tolerance)

        // 设备比目标更小声（-37.5dB）：软件不补正增益，仍保持设备当前的更小音量
        volume.setHardwareRange(null, fallbackHardwareUnits = -9600)
        assertEquals(1f, volume.gain(), tolerance)

        // 设备在 -10dB：软件只补 -20dB，总衰减仍为 -30dB
        volume.setHardwareRange(null, fallbackHardwareUnits = -2560)
        assertEquals(10f.pow(-20f / 20f), volume.gain(), tolerance)
    }

    // 归还时不写设备满幅，取区间自下而上的 25% 并对齐设备步进
    @Test
    fun `归还硬件音量取区间四分之一并对齐步进`() {
        assertEquals(
            -9600,
            restoredHardwareVolume(HardwareVolumeRange(min = -12800, max = 0, res = 128)),
        )
        // 1dB 步进落不到 -37.5dB，向下对齐到 -38dB
        assertEquals(
            -9728,
            restoredHardwareVolume(HardwareVolumeRange(min = -12800, max = 0, res = 256)),
        )
        assertEquals(
            -7500,
            restoredHardwareVolume(HardwareVolumeRange(min = -10000, max = 0, res = 0)),
        )
    }

    // 先写设备、再启用区间靠的就是这个不变式：预演值必须等于接管后的实际值
    @Test
    fun `预演值与接管后的音量一致`() {
        val volume = ExclusiveVolume()
        val range = HardwareVolumeRange(min = -10000, max = 0, res = 256)

        val preview = volume.previewHardwareValue(range)
        assertEquals("预演不得改动当前音量", EXCLUSIVE_VOLUME_DEFAULT_UNITS, volume.currentVolumeUnits)
        assertEquals("区间未启用前软件仍承担衰减", 10f.pow(-30f / 20f), volume.gain(), tolerance)

        volume.setHardwareRange(range)
        assertEquals(preview, volume.hardwareValue())
        assertEquals(preview, volume.currentVolumeUnits)
    }
}
