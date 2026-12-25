package com.yichao.evilgodxu.data.music.playback.opus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class OpusSpecificConfigTest {

    @Test
    fun `单声道映射族为零`() {
        val config = OpusSpecificConfig.parse(head(channelCount = 1))
        assertNotNull(config)
        assertEquals(1, config!!.channelCount)
        assertEquals(312, config.preSkip)
        assertEquals(0, config.mappingFamily)
    }

    @Test
    fun `立体声输出增益按有符号十六位读出`() {
        val config = OpusSpecificConfig.parse(head(channelCount = 2, outputGain = 0xFF9C))
        assertNotNull(config)
        assertEquals(2, config!!.channelCount)
        assertEquals(-100, config.outputGainQ8)
    }

    @Test
    fun `映射族一恒等映射可解`() {
        val config = OpusSpecificConfig.parse(
            head(channelCount = 2, mappingFamily = 1).copyOf(23).also {
                it[19] = 1
                it[20] = 1
                it[21] = 0
                it[22] = 1
            },
        )
        assertNotNull(config)
        assertEquals(1, config!!.mappingFamily)
        assertEquals(1, config.streamCount)
    }

    @Test
    fun `映射族一非恒等映射拒绝`() {
        val csd = head(channelCount = 2, mappingFamily = 1).copyOf(23)
        csd[19] = 1
        csd[20] = 1
        csd[21] = 1
        csd[22] = 0
        assertNull(OpusSpecificConfig.parse(csd))
    }

    @Test
    fun `通道数超过二拒绝`() {
        assertNull(OpusSpecificConfig.parse(head(channelCount = 3)))
    }

    @Test
    fun `魔数不对拒绝`() {
        val csd = head(channelCount = 1)
        csd[0] = 'X'.code.toByte()
        assertNull(OpusSpecificConfig.parse(csd))
    }

    @Test
    fun `长度不足拒绝`() {
        assertNull(OpusSpecificConfig.parse(ByteArray(18)))
    }

    @Test
    fun `版本高四位非零拒绝`() {
        val csd = head(channelCount = 1)
        csd[8] = 0x10
        assertNull(OpusSpecificConfig.parse(csd))
    }

    @Test
    fun `未知映射族拒绝`() {
        assertNull(OpusSpecificConfig.parse(head(channelCount = 1, mappingFamily = 2)))
    }

    private fun head(
        channelCount: Int,
        outputGain: Int = 0,
        mappingFamily: Int = 0,
    ): ByteArray = ByteArray(19).also { csd ->
        "OpusHead".forEachIndexed { index, char -> csd[index] = char.code.toByte() }
        csd[8] = 1.toByte()
        csd[9] = channelCount.toByte()
        csd[10] = 0x38.toByte()
        csd[11] = 0x01
        csd[12] = 0x80.toByte()
        csd[13] = 0xBB.toByte()
        csd[16] = outputGain.toByte()
        csd[17] = (outputGain shr 8).toByte()
        csd[18] = mappingFamily.toByte()
    }
}
