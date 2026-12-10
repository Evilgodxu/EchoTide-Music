package com.yichao.evilgodxu.data.music.playback.flac

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** STREAMINFO 解析：容器下发什么就取什么，越界一律判为不支持 */
class FlacSpecificConfigTest {

    @Test
    fun `裸 STREAMINFO 解析出编码参数`() {
        val config = requireNotNull(FlacSpecificConfig.parse(STREAMINFO)) { "应能解析" }

        assertEquals(44100, config.sampleRate)
        assertEquals(2, config.channelCount)
        assertEquals(16, config.bitsPerSample)
        assertEquals(4096, config.maxBlockSize)
        assertEquals(243074L, config.totalSamples)
    }

    @Test
    fun `带元数据块头与 fLaC 标记也能解析`() {
        val framed = ByteArray(4) { 0 } + STREAMINFO
        framed[0] = 0x80.toByte() // 最后一个元数据块，类型 0
        framed[3] = STREAMINFO.size.toByte()

        val withHeader = requireNotNull(FlacSpecificConfig.parse(framed)) { "带块头应能解析" }
        assertEquals(44100, withHeader.sampleRate)

        val withMagic = requireNotNull(FlacSpecificConfig.parse("fLaC".toByteArray() + framed)) {
            "带 fLaC 标记应能解析"
        }
        assertEquals(2, withMagic.channelCount)
    }

    @Test
    fun `长度不足或字段越界判为不支持`() {
        assertNull("长度不足应判为不支持", FlacSpecificConfig.parse(STREAMINFO.copyOf(20)))
        assertNull("空数据应判为不支持", FlacSpecificConfig.parse(ByteArray(0)))

        // 采样率清零
        val noRate = STREAMINFO.copyOf().also { for (index in 10..12) it[index] = 0 }
        assertNull("采样率为 0 应判为不支持", FlacSpecificConfig.parse(noRate))

        // 位深置为 0
        // 位深在 packed 的第 36..40 位，落在偏移 12、13 两个字节里
        val noDepth = STREAMINFO.copyOf().also { it[12] = 0; it[13] = 0 }
        assertNull("位深为 0 应判为不支持", FlacSpecificConfig.parse(noDepth))

        // 块长清零
        val noBlock = STREAMINFO.copyOf().also { it[2] = 0; it[3] = 0 }
        assertNull("块长为 0 应判为不支持", FlacSpecificConfig.parse(noBlock))
    }

    private companion object {
        /** 取自官方一致性测试集 11 号文件的 STREAMINFO */
        val STREAMINFO: ByteArray =
            "100010000007fd002da30ac442f00003b582861b910f1c38d426a6531bf5f9ea38c8"
                .chunked(2)
                .map { it.toInt(16).toByte() }
                .toByteArray()
    }
}
