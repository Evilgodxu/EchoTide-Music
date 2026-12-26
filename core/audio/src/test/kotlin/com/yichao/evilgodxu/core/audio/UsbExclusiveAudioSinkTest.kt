package com.yichao.evilgodxu.core.audio

import com.yichao.evilgodxu.core.audio.pcm.PcmSampleEncoding
import com.yichao.evilgodxu.core.audio.usb.sourceBitDepthOf
import org.junit.Assert.assertEquals
import org.junit.Test

/** 位深取值直接决定设备筛选 */
class UsbExclusiveAudioSinkTest {

    @Test
    fun `整型编码一一对应`() {
        assertEquals(8, sourceBitDepthOf(PcmSampleEncoding.PCM_8BIT))
        assertEquals(16, sourceBitDepthOf(PcmSampleEncoding.PCM_16BIT))
        assertEquals(24, sourceBitDepthOf(PcmSampleEncoding.PCM_24BIT))
        assertEquals(32, sourceBitDepthOf(PcmSampleEncoding.PCM_32BIT))
    }

    // 浮点按 24 位，取 32 或 16 都错
    @Test
    fun `浮点按 24 位计`() {
        assertEquals(24, sourceBitDepthOf(PcmSampleEncoding.PCM_FLOAT))
    }

    // 非线性编码判 0，退回平台路径
    @Test
    fun `非线性编码没有位深`() {
        assertEquals(0, sourceBitDepthOf(0))
        assertEquals(0, sourceBitDepthOf(0x10000001))
    }
}