package com.yichao.evilgodxu.data.music.metadata

import org.junit.Assert.assertNull
import org.junit.Test

/** FLAC 元数据块写入的长度上限保护 */
class FlacTagPlanTest {

    @Test
    fun `超出 24 位块长上限的封面写入失败而非截断`() {
        val source = "fLaC".toByteArray(Charsets.US_ASCII) +
            byteArrayOf(0x80.toByte(), 0x00, 0x00, 34) +
            ByteArray(34)
        val cover = ByteArray(0x100_0000)
        assertNull(
            FlacTagPlan.plan(
                ByteArrayTagSource(source),
                TrackTagFields.EMPTY,
                cover = cover,
                removeCover = false,
            ),
        )
    }
}
