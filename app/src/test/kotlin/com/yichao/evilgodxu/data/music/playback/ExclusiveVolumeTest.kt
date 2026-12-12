package com.yichao.evilgodxu.data.music.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.pow

/** 档位→增益：-80dB 到 0dB，逐级 0.5dB */
class ExclusiveVolumeTest {

    private val tolerance = 0.0005f

    // 满档 0dB，打包器不缩放
    @Test
    fun `最高档为增益 1`() {
        assertEquals(1f, stepToGain(EXCLUSIVE_VOLUME_STEPS), tolerance)
    }

    // 每级 0.5dB，降 20 级为 -10dB
    @Test
    fun `每二十档降低十分贝`() {
        assertEquals(0.316228f, stepToGain(EXCLUSIVE_VOLUME_STEPS - 20), tolerance)
    }

    // 0 档 -80dB 即 1e-4，非零
    @Test
    fun `最低档为负八十分贝`() {
        assertEquals(1e-4f, stepToGain(0), tolerance)
    }

    // 越界取端点，不放大也不为负
    @Test
    fun `越界档位钳到两端`() {
        assertEquals(stepToGain(EXCLUSIVE_VOLUME_STEPS), stepToGain(EXCLUSIVE_VOLUME_STEPS + 5))
        assertEquals(stepToGain(0), stepToGain(-5))
    }

    // 逐级单调，否则级数或衰减写反
    @Test
    fun `增益随档位递增`() {
        val gains = (0..EXCLUSIVE_VOLUME_STEPS).map(::stepToGain)

        assertEquals(gains.sorted(), gains)
    }

    // 默认 -30dB，起播不满幅
    @Test
    fun `默认档为负三十分贝`() {
        val volume = ExclusiveVolume()

        assertEquals(EXCLUSIVE_VOLUME_DEFAULT_STEP, volume.currentStep)
        assertEquals(0.031623f, volume.gain(), tolerance)
    }

    // 写入带钳制，如实回答是否真的变了
    @Test
    fun `设置档位会钳制并回报变化`() {
        val volume = ExclusiveVolume()

        assertTrue(volume.setStep(EXCLUSIVE_VOLUME_DEFAULT_STEP + 1))
        assertFalse("同值写入不算变化", volume.setStep(EXCLUSIVE_VOLUME_DEFAULT_STEP + 1))
        assertTrue(volume.setStep(EXCLUSIVE_VOLUME_STEPS + 10))
        assertEquals(EXCLUSIVE_VOLUME_STEPS, volume.currentStep)
        volume.setStep(-10)
        assertEquals(0, volume.currentStep)
    }

    // 静音只归零增益，档位保留
    @Test
    fun `静音不丢失当前档位`() {
        val volume = ExclusiveVolume()
        val step = volume.currentStep

        assertTrue(volume.setMuted(true))
        assertEquals(0f, volume.gain(), tolerance)
        assertEquals(step, volume.currentStep)
        volume.setMuted(false)
        assertEquals(stepToGain(step), volume.gain(), tolerance)
    }

    // 区间内的档位交给设备，软件不再衰减
    @Test
    fun `硬件音量覆盖的档位增益为满幅`() {
        val volume = ExclusiveVolume()
        volume.setHardwareRange(HardwareVolumeRange(min = -12800, max = 0, res = 128))

        volume.setStep(EXCLUSIVE_VOLUME_STEPS)
        assertEquals(0, volume.hardwareValue())
        assertEquals(1f, volume.gain(), tolerance)

        volume.setStep(EXCLUSIVE_VOLUME_STEPS - 20)
        assertEquals(-2560, volume.hardwareValue())
        assertEquals(1f, volume.gain(), tolerance)
    }

    // 设备下限以下不再有档位，区间收窄到能表达的档
    @Test
    fun `档位区间随设备能力收窄`() {
        val volume = ExclusiveVolume()
        volume.setStep(10)

        assertTrue("低于设备下限的档位要抬到下限", volume.setHardwareRange(HardwareVolumeRange(min = -12800, max = 0, res = 128)))
        assertEquals(60, volume.currentMinStep)
        assertEquals(EXCLUSIVE_VOLUME_STEPS, volume.currentMaxStep)
        assertEquals(60, volume.currentStep)
        assertEquals(-12800, volume.hardwareValue())
        assertEquals(1f, volume.gain(), tolerance)

        assertFalse("区间外的写入被拒", volume.setStep(10))
        assertEquals(60, volume.currentStep)
    }

    // 归还设备后回到全数字衰减
    @Test
    fun `清除硬件区间后恢复数字衰减`() {
        val volume = ExclusiveVolume()
        volume.setHardwareRange(HardwareVolumeRange(min = -12800, max = 0, res = 128))
        volume.setStep(EXCLUSIVE_VOLUME_STEPS - 20)
        volume.setHardwareRange(null)

        assertEquals(stepToGain(EXCLUSIVE_VOLUME_STEPS - 20), volume.gain(), tolerance)
    }

    // 区间放宽不改动档位
    @Test
    fun `清除硬件区间后档位区间复原`() {
        val volume = ExclusiveVolume()
        volume.setHardwareRange(HardwareVolumeRange(min = -12800, max = 0, res = 128))

        assertFalse(volume.setHardwareRange(null))
        assertEquals(0, volume.currentMinStep)
        assertEquals(EXCLUSIVE_VOLUME_STEPS, volume.currentMaxStep)
    }

    // 设备步进粗于档位时取最近的档，差额由软件补足
    @Test
    fun `按设备步进量化档位`() {
        val volume = ExclusiveVolume()
        volume.setHardwareRange(HardwareVolumeRange(min = -12800, max = 0, res = 256))
        // -1.5dB 落在 -1dB 与 -2dB 之间，取更近的 -1dB
        volume.setStep(EXCLUSIVE_VOLUME_STEPS - 3)

        assertEquals(-256, volume.hardwareValue())
        assertEquals(10f.pow(-0.5f / 20f), volume.gain(), tolerance)
    }
}
