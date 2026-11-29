package com.yichao.evilgodxu.data.music.playback.usb

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Test

/** 位深取值直接决定设备筛选 */
class UsbExclusiveAudioSinkTest {

    @Test
    fun `整型编码一一对应`() {
        assertEquals(8, sourceBitDepthOf(C.ENCODING_PCM_8BIT))
        assertEquals(16, sourceBitDepthOf(C.ENCODING_PCM_16BIT))
        assertEquals(24, sourceBitDepthOf(C.ENCODING_PCM_24BIT))
        assertEquals(32, sourceBitDepthOf(C.ENCODING_PCM_32BIT))
    }

    // 浮点按 24 位，取 32 或 16 都错
    @Test
    fun `浮点按 24 位计`() {
        assertEquals(24, sourceBitDepthOf(C.ENCODING_PCM_FLOAT))
    }

    // 非线性编码判 0，退回平台路径
    @Test
    fun `非线性编码没有位深`() {
        assertEquals(0, sourceBitDepthOf(C.ENCODING_INVALID))
        assertEquals(0, sourceBitDepthOf(C.ENCODING_AAC_LC))
    }

    // 只算环内，已取走不计
    @Test
    fun `驻留只计仍在环形缓冲中的部分`() {
        assertEquals(3528, ringResidentFrames(writtenFrames = 3528, sentFrames = 0, bufferFrames = 3528))
        assertEquals(705, ringResidentFrames(writtenFrames = 4233, sentFrames = 3528, bufferFrames = 3528))
        assertEquals(0, ringResidentFrames(writtenFrames = 3528, sentFrames = 3528, bufferFrames = 3528))
    }

    // 快照滞后时按容量封顶
    @Test
    fun `驻留量以容量为上限`() {
        assertEquals(3528, ringResidentFrames(writtenFrames = 5000, sentFrames = 1000, bufferFrames = 3528))
    }

    // 负值压成 0，不报给界面
    @Test
    fun `驻留量不会为负`() {
        assertEquals(0, ringResidentFrames(writtenFrames = 100, sentFrames = 400, bufferFrames = 3528))
    }
}
