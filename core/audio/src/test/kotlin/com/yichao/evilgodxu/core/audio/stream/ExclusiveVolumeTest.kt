package com.yichao.evilgodxu.core.audio.stream

import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 独占音量策略：
 * - 数字音量默认 -30dB，未接管时生效；
 * - 硬件音量默认区间 25%，接管时生效并独立持久化；
 * - 两者互斥，硬件生效时软件不计算增益；写失败直接回退数字音量。
 */
class ExclusiveVolumeTest {

    private val tolerance = 0.0005f
    private val dacRange = HardwareVolumeRange(min = -12800, max = 0, res = 128)

    @Test
    fun `数字音量默认为负三十分贝`() {
        val volume = ExclusiveVolume()

        assertFalse(volume.isHardwareControlled)
        assertEquals(EXCLUSIVE_VOLUME_DEFAULT_UNITS, volume.currentVolumeUnits)
        assertEquals(EXCLUSIVE_VOLUME_STEPS - 60, volume.currentStep)
        assertEquals(EXCLUSIVE_VOLUME_STEPS, volume.currentMaxStep)
        assertEquals(10f.pow(-30f / 20f), volume.gain(), tolerance)
        assertEquals(10f.pow(-30f / 20f), volume.softwareGain()!!, tolerance)
        assertNull(volume.hardwareValue())
    }

    @Test
    fun `数字音量最低档为负八十分贝且设置会钳制`() {
        val volume = ExclusiveVolume()

        assertTrue(volume.setStep(0))
        assertEquals(1e-4f, volume.gain(), tolerance)
        assertFalse("同值写入不算变化", volume.setStep(0))
        assertTrue(volume.setStep(EXCLUSIVE_VOLUME_STEPS + 10))
        assertEquals(EXCLUSIVE_VOLUME_STEPS, volume.currentStep)
        assertEquals(0, volume.currentVolumeUnits)
        volume.setStep(-10)
        assertEquals(0, volume.currentStep)
    }

    @Test
    fun `硬件接管默认取设备区间四分之一`() {
        val volume = ExclusiveVolume()

        volume.setHardwareRange(dacRange)

        assertTrue(volume.isHardwareControlled)
        // 区间 [-12800, 0] 的 25% 即 -9600，对齐 128 步进后不变
        assertEquals(-9600, volume.hardwareValue())
        assertEquals(-9600, volume.currentVolumeUnits)
        assertEquals(25, volume.currentStep)
        assertEquals(100, volume.currentMaxStep)
        assertEquals("硬件接管时软件不参与计算", null, volume.softwareGain())
        assertEquals(1f, volume.gain(), tolerance)
        // 数字音量默认值没有被动过
        volume.setHardwareRange(null)
        assertEquals(EXCLUSIVE_VOLUME_DEFAULT_UNITS, volume.currentVolumeUnits)
        assertEquals(10f.pow(-30f / 20f), volume.gain(), tolerance)
    }

    @Test
    fun `硬件音量与数字音量互斥且各自独立保存`() {
        val volume = ExclusiveVolume()
        volume.setStep(40) // 数字 -60dB
        assertEquals(-60 * 256, volume.currentVolumeUnits)

        volume.setHardwareRange(dacRange)
        assertEquals("硬件默认值不继承数字档位", -9600, volume.hardwareValue())
        volume.setStep(volume.currentMaxStep)
        assertEquals(0, volume.hardwareValue())

        // 归还后数字音量仍停在 -60dB，不受硬件档位影响
        volume.setHardwareRange(null)
        assertEquals(-60 * 256, volume.currentVolumeUnits)
        assertEquals(10f.pow(-60f / 20f), volume.gain(), tolerance)

        // 再次接管沿用刚设置的硬件档位
        volume.setHardwareRange(dacRange)
        assertEquals(0, volume.hardwareValue())
    }

    @Test
    fun `硬件音量设置可恢复并落在设备栅格上`() {
        val volume = ExclusiveVolume()
        volume.restoreHardwareVolumeSetting(-8000)
        val preview = volume.previewHardwareValue(dacRange)

        volume.setHardwareRange(dacRange)
        assertEquals(preview, volume.hardwareValue())
        assertEquals(-7936, volume.hardwareValue())
    }

    @Test
    fun `硬件接管后恢复用户设置会立即重算当前音量`() {
        val volume = ExclusiveVolume()
        volume.setHardwareRange(dacRange)

        assertTrue(volume.restoreHardwareVolumeSetting(-2560))
        assertEquals(-2560, volume.hardwareValue())
        assertEquals(volume.currentStep, 80)
    }

    @Test
    fun `数字音量可恢复并落在半档栅格上`() {
        val volume = ExclusiveVolume()
        volume.setStep(40)

        assertTrue(volume.restoreDigitalVolume(-7681))
        assertEquals(-7680, volume.currentVolumeUnits)
        assertTrue(volume.restoreDigitalVolume(-99999))
        assertEquals(-80 * 256, volume.currentVolumeUnits)
    }

    @Test
    fun `清除硬件区间后档位回到数字刻度`() {
        val volume = ExclusiveVolume()
        volume.setHardwareRange(dacRange)

        volume.setHardwareRange(null)
        assertEquals(0, volume.currentMinStep)
        assertEquals(EXCLUSIVE_VOLUME_STEPS, volume.currentMaxStep)
        assertEquals(EXCLUSIVE_VOLUME_DEFAULT_UNITS, volume.currentVolumeUnits)
    }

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

    @Test
    fun `细于半档的设备直接采用硬件步进`() {
        val volume = ExclusiveVolume()
        volume.setHardwareRange(HardwareVolumeRange(min = -10752, max = 0, res = 51))

        assertEquals(51, volume.scale().stepUnits)
        assertEquals(210, volume.currentMaxStep)
        assertTrue(volume.setStep(1))
        assertEquals(-10701, volume.hardwareValue())
        volume.setStep(210)
        assertEquals(-42, volume.hardwareValue())
    }

    @Test
    fun `非半档整数倍的硬件步进不放大`() {
        val volume = ExclusiveVolume()
        volume.setHardwareRange(HardwareVolumeRange(min = -12800, max = 0, res = 64))

        assertEquals(64, volume.scale().stepUnits)
        assertEquals(200, volume.currentMaxStep)
        volume.setStep(25)
        assertEquals(-11200, volume.hardwareValue())
    }

    @Test
    fun `连续步进的设备按区间自适应分档`() {
        val volume = ExclusiveVolume()
        volume.setHardwareRange(HardwareVolumeRange(min = -10752, max = 0, res = 0))

        assertEquals(108, volume.scale().stepUnits)
        assertEquals(99, volume.currentMaxStep)
        volume.setStep(1)
        assertEquals(-10644, volume.hardwareValue())
        volume.setStep(volume.currentMaxStep)
        assertEquals(-60, volume.hardwareValue())
    }

    @Test
    fun `设备上限高于零分贝时收口到零分贝`() {
        val volume = ExclusiveVolume()
        volume.setHardwareRange(HardwareVolumeRange(min = -2560, max = 512, res = 128))

        volume.setStep(volume.currentMaxStep)
        assertEquals(0, volume.hardwareValue())
    }

    @Test
    fun `默认硬件音量取区间四分之一并对齐设备步进`() {
        assertEquals(
            -9600,
            defaultHardwareVolume(HardwareVolumeRange(min = -12800, max = 0, res = 128)),
        )
        assertEquals(
            -9728,
            defaultHardwareVolume(HardwareVolumeRange(min = -12800, max = 0, res = 256)),
        )
        assertEquals(
            -7500,
            defaultHardwareVolume(HardwareVolumeRange(min = -10000, max = 0, res = 0)),
        )
    }

    @Test
    fun `预演值与接管后的实际值一致`() {
        val volume = ExclusiveVolume()
        val range = HardwareVolumeRange(min = -10000, max = 0, res = 256)

        val preview = volume.previewHardwareValue(range)
        assertEquals("预演不得改动当前音量", EXCLUSIVE_VOLUME_DEFAULT_UNITS, volume.currentVolumeUnits)
        assertEquals("区间未启用前软件仍承担衰减", 10f.pow(-30f / 20f), volume.gain(), tolerance)

        volume.setHardwareRange(range)
        assertEquals(preview, volume.hardwareValue())
        assertEquals(preview, volume.currentVolumeUnits)
        assertEquals(1f, volume.gain(), tolerance)
    }

    @Test
    fun `硬件写失败回退数字音量时不读取设备当前值也不叠加补偿`() {
        val volume = ExclusiveVolume()
        // 模拟接管失败：从未启用硬件区间，数字音量默认 -30dB 保持原样，软件只承担这一份
        volume.setHardwareRange(null)

        assertEquals(EXCLUSIVE_VOLUME_DEFAULT_UNITS, volume.currentVolumeUnits)
        assertEquals(10f.pow(-30f / 20f), volume.gain(), tolerance)
        assertNull(volume.hardwareValue())
    }

    @Test
    fun `硬件区间切换返回当前生效音量是否变化`() {
        val volume = ExclusiveVolume()
        val defaultUnits = volume.currentVolumeUnits

        assertTrue(volume.setHardwareRange(dacRange))
        assertTrue(volume.currentVolumeUnits != defaultUnits)
        assertFalse("重复设置同一区间不算变化", volume.setHardwareRange(dacRange))
        assertTrue(volume.setHardwareRange(null))
        assertFalse("本就由数字音量承担时归还不算变化", volume.setHardwareRange(null))
    }

    @Test
    fun `硬件档位写入在区间两端钳制`() {
        val volume = ExclusiveVolume()
        volume.setHardwareRange(dacRange)

        volume.setStep(Int.MAX_VALUE)
        assertEquals(0, volume.hardwareValue())

        volume.setStep(Int.MIN_VALUE)
        assertEquals(-12800, volume.hardwareValue())
        assertEquals(0, volume.currentStep)
    }

    @Test
    fun `恢复数字音量落在同一档位时不算变化`() {
        val volume = ExclusiveVolume()
        volume.setStep(40)
        val units = volume.currentVolumeUnits

        assertFalse(volume.restoreDigitalVolume(units))
        assertFalse("未越过半档仍落在当前档位", volume.restoreDigitalVolume(units + 63))
        assertTrue("越过半档改落相邻档位", volume.restoreDigitalVolume(units + 65))
    }
}