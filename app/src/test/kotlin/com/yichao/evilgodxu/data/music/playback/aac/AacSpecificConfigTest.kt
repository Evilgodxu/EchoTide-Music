package com.yichao.evilgodxu.data.music.playback.aac

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** ASC/esds 两种 csd 形态的纯逻辑解析。 */
class AacSpecificConfigTest {

    @Test
    fun `裸 ASC 解析为 LC 参数`() {
        val asc = byteArrayOf(0x11, 0x88.toByte())
        val config = requireNotNull(AacSpecificConfig.parse(asc))
        assertEquals(48000, config.sampleRate)
        assertEquals(1, config.channelCount)
    }

    @Test
    fun `esds 盒能取出 DecoderSpecificInfo`() {
        val esds = byteArrayOf(
            0x03, 0x19, 0x00, 0x00, 0x00,
            0x04, 0x11, 0x40, 0x15, 0x00, 0x00, 0x00,
            0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
            0x05, 0x02, 0x11, 0x88.toByte(),
        )
        val config = requireNotNull(AacSpecificConfig.parse(esds))
        assertEquals(48000, config.sampleRate)
        assertEquals(1, config.channelCount)
    }

    @Test
    fun `非 LC 的 ASC 不被接管`() {
        val asc = byteArrayOf(0x2B.toByte(), 0x11, 0x88.toByte())
        assertNull(AacSpecificConfig.parse(asc))
    }
}
