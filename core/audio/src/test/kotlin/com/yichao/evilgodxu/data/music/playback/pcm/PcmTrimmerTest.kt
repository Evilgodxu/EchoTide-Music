package com.yichao.evilgodxu.data.music.playback.pcm
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** 首尾裁剪的纯逻辑：起裁按输入帧丢弃，尾裁滞留到曲末再定去留。 */
class PcmTrimmerTest {

    /** 立体声 16 位，一帧 4 字节 */
    private val frameSize = 4

    @Test
    fun `没有延迟与填充时原样返回入参`() {
        val trimmer = PcmTrimmer(frameSize, encoderDelay = 0, encoderPadding = 0)
        val source = bytes(0, 16)

        val trimmed = trimmer.trim(source)

        assertSame(source, trimmed)
        assertEquals(16, trimmed.remaining())
        assertNull(trimmer.onEndOfStream())
    }

    @Test
    fun `起裁跨块时先丢满延迟字节再交出剩余`() {
        val trimmer = PcmTrimmer(frameSize, encoderDelay = 3, encoderPadding = 0)
        // 第一块只有两帧，延迟还没丢完
        val first = trimmer.trim(bytes(0, 8))
        assertEquals(0, first.remaining())

        // 第二块补掉最后一帧延迟，后面三帧照常交出
        val second = trimmer.trim(bytes(8, 24))
        assertEquals(12, second.remaining())
        assertEquals(12, second.get().toInt())
    }

    @Test
    fun `尾裁滞留的填充在曲末整块丢弃`() {
        val trimmer = PcmTrimmer(frameSize, encoderDelay = 0, encoderPadding = 2)
        // 六帧输入，后两帧进滞留区，只有前四帧播出
        val trimmed = trimmer.trim(bytes(0, 24))
        assertEquals(16, trimmed.remaining())

        assertNull(trimmer.onEndOfStream())
    }

    @Test
    fun `曲末丢弃前先冲刷时后续滞留照常播出`() {
        val trimmer = PcmTrimmer(frameSize, encoderDelay = 0, encoderPadding = 2)
        // 冲刷丢弃旧滞留并作废尾裁
        trimmer.flush()

        val trimmed = trimmer.trim(bytes(0, 16))
        assertEquals(8, trimmed.remaining())

        val released = trimmer.onEndOfStream()

        assertEquals(8, requireNotNull(released).remaining())
        assertEquals(8, released.get().toInt())
    }

    @Test
    fun `起裁与尾裁同时生效时按字节顺序拼出`() {
        val trimmer = PcmTrimmer(frameSize, encoderDelay = 1, encoderPadding = 1)
        // 八帧：首帧丢弃，末帧进滞留区，中间六帧按序播出
        val trimmed = trimmer.trim(bytes(0, 32))

        assertEquals(24, trimmed.remaining())
        val actual = ByteArray(24).also { trimmed.get(it) }
        assertArrayEquals(ByteArray(24) { (4 + it).toByte() }, actual)
    }

    @Test
    fun `块小于滞留容量时整块留在滞留区`() {
        val trimmer = PcmTrimmer(frameSize, encoderDelay = 0, encoderPadding = 4)
        assertEquals(0, trimmer.trim(bytes(0, 8)).remaining())

        // 滞留区已满，后续多出的字节按序推出
        val trimmed = trimmer.trim(bytes(8, 20))
        assertEquals(4, trimmed.remaining())
        assertEquals(0, trimmed.get().toInt())
    }

    private fun bytes(from: Int, to: Int): ByteBuffer {
        val data = ByteArray(to - from) { (from + it).toByte() }
        return ByteBuffer.allocateDirect(data.size).put(data).also { it.flip() }
    }
}
