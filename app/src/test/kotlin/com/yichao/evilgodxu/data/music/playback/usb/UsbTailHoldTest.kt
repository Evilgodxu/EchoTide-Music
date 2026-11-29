package com.yichao.evilgodxu.data.music.playback.usb

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** 曲末滞留区：留住的量决定淡出长度，交出的量必须按序不缺 */
class UsbTailHoldTest {

    // 不足滞留量的先不交
    @Test
    fun `存量不足滞留量时不交出`() {
        val hold = UsbTailHold(holdBytes = 100)

        hold.append(ByteBuffer.wrap(bytes(60)))

        assertEquals(60, hold.heldBytes)
        assertEquals(0, hold.readyBytes)
    }

    // 交出的是前缀，最后一段留在手里
    @Test
    fun `超出滞留量的部分才交出`() {
        val hold = UsbTailHold(holdBytes = 100)

        hold.append(ByteBuffer.wrap(bytes(250)))

        assertEquals(250, hold.heldBytes)
        assertEquals(150, hold.readyBytes)
        assertArrayEquals(ByteArray(150), read(hold.readyView()))
    }

    // 写出一部分后，余量仍留在前缀位置
    @Test
    fun `交出一部分后余量顶到最前`() {
        val hold = UsbTailHold(holdBytes = 100)
        hold.append(ByteBuffer.wrap(bytes(300)))

        hold.consume(80)

        assertEquals(220, hold.heldBytes)
        assertEquals(120, hold.readyBytes)
    }

    // 逐块并入后，交出的顺序与并入顺序一致
    @Test
    fun `按并入顺序交出不丢不重`() {
        val hold = UsbTailHold(holdBytes = 4)
        val seen = mutableListOf<Byte>()

        listOf(byteArrayOf(1, 2, 3, 4, 5, 6), byteArrayOf(7, 8), byteArrayOf(9, 10, 11, 12)).forEach { block ->
            hold.append(ByteBuffer.wrap(block))
            val view = hold.readyView()
            seen += read(view).toList()
            hold.consume(view.limit())
        }
        seen += read(hold.takeAll()).toList()

        assertEquals((1..12).map { it.toByte() }, seen)
        assertEquals(0, hold.heldBytes)
    }

    // 曲末取出全部并清空
    @Test
    fun `取全部后存量归零`() {
        val hold = UsbTailHold(holdBytes = 100)
        hold.append(ByteBuffer.wrap(bytes(90)))

        val all = hold.takeAll()

        assertEquals(90, all.remaining())
        assertEquals(0, hold.heldBytes)
        assertEquals(0, hold.readyBytes)
    }

    // 容量不够时扩容，已写出的内容不丢
    @Test
    fun `超过初始容量时扩容且内容不丢`() {
        val hold = UsbTailHold(holdBytes = 100_000)
        val block = bytes(80_000)
        repeat(4) { hold.append(ByteBuffer.wrap(block)) }

        assertEquals(320_000, hold.heldBytes)
        assertEquals(220_000, hold.readyBytes)
    }

    // 滞留量为 0 即不滞留，写入立刻可交
    @Test
    fun `滞留量为零时全部立刻交出`() {
        val hold = UsbTailHold(holdBytes = 0)

        hold.append(ByteBuffer.wrap(bytes(48)))

        assertEquals(48, hold.readyBytes)
    }

    // 打通读写：左对齐的值在 2/3/4 字节子槽上都原样读回
    @Test
    fun `子槽读出与写入互逆`() {
        listOf(Int.MIN_VALUE, 0x12340000, -0x04000000).forEach { value ->
            listOf(2, 3, 4).forEach { width ->
                val packed = ByteBuffer.allocate(width).order(ByteOrder.nativeOrder())
                writeSubslot(packed, value, width)
                packed.flip()

                assertEquals("值 $value / 子槽 $width 字节", value, readSubslot(packed, width))
            }
        }
    }

    private fun bytes(count: Int): ByteArray = ByteArray(count)

    private fun read(view: ByteBuffer): ByteArray =
        ByteArray(view.remaining()).also { view.get(it) }
}
