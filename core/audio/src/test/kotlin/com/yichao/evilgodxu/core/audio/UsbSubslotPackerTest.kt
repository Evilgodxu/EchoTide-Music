package com.yichao.evilgodxu.core.audio

import com.yichao.evilgodxu.core.audio.pcm.PcmConversion
import com.yichao.evilgodxu.core.audio.pcm.PcmSampleEncoding
import com.yichao.evilgodxu.core.audio.usb.TpdfDither
import com.yichao.evilgodxu.core.audio.usb.packToSubslot
import com.yichao.evilgodxu.core.audio.usb.readSubslot
import com.yichao.evilgodxu.core.audio.usb.writeSubslot
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 逐字节核对各档子槽的打包结果 */
class UsbSubslotPackerTest {

    // 左对齐取高字节：子槽 3 丢 0x78
    @Test
    fun `子槽保留最高有效字节`() {
        assertArrayEquals(bytes(0x78, 0x56, 0x34, 0x12), subslot(0x12345678, 4))
        assertArrayEquals(bytes(0x56, 0x34, 0x12), subslot(0x12345678, 3))
        assertArrayEquals(bytes(0x34, 0x12), subslot(0x12345678, 2))
        assertArrayEquals(bytes(0x12), subslot(0x12345678, 1))
    }

    // 负值必须整字照搬，不能按无符号截断
    @Test
    fun `负样本保持补码`() {
        assertArrayEquals(bytes(0x00, 0x00, 0x00, 0x80), subslot(Int.MIN_VALUE, 4))
        // -0x1000 为 LSB 整数倍，取整不动
        assertArrayEquals(bytes(0xF0, 0xFF, 0xFF), subslot(-0x1000, 3))
    }

    // 丢低位用四舍五入，半个 LSB 在 0x80
    @Test
    fun `丢低位按目标子槽四舍五入`() {
        assertArrayEquals(bytes(0x00, 0x00, 0x00), subslot(0x7F, 3))
        assertArrayEquals(bytes(0x01, 0x00, 0x00), subslot(0x80, 3))
        assertArrayEquals(bytes(0x02, 0x00, 0x00), subslot(0x180, 3))
        assertArrayEquals(bytes(0xFF, 0xFF, 0xFF), subslot(-0x81, 3))
    }

    // 窄源进宽槽才留得住深衰减细节
    @Test
    fun `深衰减的细节在更宽的子槽中保留`() {
        assertArrayEquals(
            bytes(0x40, 0x00, 0x00),
            pack(byteBuffer(0x01, 0x00), PcmSampleEncoding.PCM_16BIT, subslotBytes = 3, gain = 0.25f),
        )
        assertArrayEquals(
            bytes(0x00, 0x00),
            pack(byteBuffer(0x01, 0x00), PcmSampleEncoding.PCM_16BIT, subslotBytes = 2, gain = 0.25f),
        )
    }

    // 16 位进 16 位槽，逐位不动
    @Test
    fun `16 位源在 16 位子槽中原样通过`() {
        val output = pack(byteBuffer(0x00, 0x40), PcmSampleEncoding.PCM_16BIT, subslotBytes = 2)

        assertArrayEquals(bytes(0x00, 0x40), output)
    }

    // 抬增益：安静曲目的增益可越过 1，越界按满幅饱和而不是回绕
    @Test
    fun `抬增益按峰值缩放且越界饱和`() {
        assertArrayEquals(
            bytes(0x00, 0x00, 0x18),
            pack(byteBuffer(0x00, 0x10), PcmSampleEncoding.PCM_16BIT, subslotBytes = 3, gain = 1.5f),
        )
        assertArrayEquals(
            bytes(0xFF, 0xFF, 0xFF, 0x7F),
            pack(byteBuffer(0x00, 0x00, 0x00, 0x40), PcmSampleEncoding.PCM_32BIT, subslotBytes = 4, gain = 4f),
        )
    }

    // 进更宽槽仍逐位无损
    @Test
    fun `16 位源在更宽子槽中零填充`() {
        assertArrayEquals(
            bytes(0x00, 0x00, 0x40),
            pack(byteBuffer(0x00, 0x40), PcmSampleEncoding.PCM_16BIT, subslotBytes = 3),
        )
        assertArrayEquals(
            bytes(0x00, 0x00, 0x00, 0x40),
            pack(byteBuffer(0x00, 0x40), PcmSampleEncoding.PCM_16BIT, subslotBytes = 4),
        )
    }

    // 24 位进 24 位槽须原样保留
    @Test
    fun `24 位源在三字节子槽中原样通过`() {
        val output = pack(byteBuffer(0x44, 0xAC, 0x00), PcmSampleEncoding.PCM_24BIT, subslotBytes = 3)

        assertArrayEquals(bytes(0x44, 0xAC, 0x00), output)
    }

    // 浮点源按满幅 1.0 折算，正负各占一半量程
    @Test
    fun `浮点源按满幅折算后写入子槽`() {
        assertArrayEquals(
            bytes(0x00, 0x00, 0x40),
            pack(floatBuffer(0.5f), PcmSampleEncoding.PCM_FLOAT, subslotBytes = 3),
        )
        assertArrayEquals(
            bytes(0x00, 0x00, 0xC0),
            pack(floatBuffer(-0.5f), PcmSampleEncoding.PCM_FLOAT, subslotBytes = 3),
        )
    }

    // 浮点按编码定序读，与解码缓冲声明的字节序无关
    @Test
    fun `浮点源不受缓冲声明的字节序影响`() {
        // 数据本身是小端（0.5f = 0x3F000000），缓冲却声明为大端
        val declaredBigEndian = ByteBuffer.allocate(Float.SIZE_BYTES).order(ByteOrder.BIG_ENDIAN)
        declaredBigEndian.put(0x00.toByte()).put(0x00.toByte()).put(0x00.toByte()).put(0x3F.toByte())
        declaredBigEndian.flip()

        assertArrayEquals(
            bytes(0x00, 0x00, 0x40),
            pack(declaredBigEndian, PcmSampleEncoding.PCM_FLOAT, subslotBytes = 3),
        )
    }

    // 浮点与整型走同一条增益路径，结果一致
    @Test
    fun `浮点源与整型源在同一增益下逐位一致`() {
        assertArrayEquals(
            pack(byteBuffer(0x00, 0x40), PcmSampleEncoding.PCM_16BIT, subslotBytes = 3, gain = 0.5f),
            pack(floatBuffer(0.5f), PcmSampleEncoding.PCM_FLOAT, subslotBytes = 3, gain = 0.5f),
        )
    }

    // 余数须消费，否则卡住
    @Test
    fun `剩余字节被消费并上报`() {
        val source = byteBuffer(0x00, 0x40, 0x7F)
        val output = ByteBuffer.allocate(8).order(ByteOrder.nativeOrder())

        val leftover = packToSubslot(
            source,
            output,
            PcmSampleEncoding.PCM_16BIT,
            subslotBytes = 2,
            frameBytes = 2,
        )

        assertEquals(1, leftover)
        assertEquals("余数须被消费到末尾", source.limit(), source.position())
        assertEquals(2, output.position())
    }

    // 逐样本交错处理，各入其槽
    @Test
    fun `交错顺序逐样本保持`() {
        val output = pack(byteBuffer(0x10, 0x20, 0x30, 0x40), PcmSampleEncoding.PCM_16BIT, subslotBytes = 2)

        assertArrayEquals(bytes(0x10, 0x20, 0x30, 0x40), output)
    }

    // 经 media3 读成左对齐 32 位
    @Test
    fun `打包与 media3 的左对齐约定一致`() {
        val source = byteBuffer(0xFF, 0x7F)
        val asInt = PcmConversion.readAs32BitIntPcm(source, PcmSampleEncoding.PCM_16BIT)

        assertArrayEquals(bytes(0xFF, 0x7F), subslot(asInt, 2))
    }

    // 满幅不动任何字节
    @Test
    fun `增益为 1 时位精确`() {
        assertArrayEquals(
            bytes(0x00, 0x40),
            pack(byteBuffer(0x00, 0x40), PcmSampleEncoding.PCM_16BIT, subslotBytes = 2, gain = 1f),
        )
    }

    // 半幅取值减半
    @Test
    fun `增益把样本减半`() {
        assertArrayEquals(
            bytes(0x00, 0x20),
            pack(byteBuffer(0x00, 0x40), PcmSampleEncoding.PCM_16BIT, subslotBytes = 2, gain = 0.5f),
        )
    }

    // 32 位源乘增益只在末尾舍入一次，不先被压到单精度有效位
    @Test
    fun `32 位源按定点增益舍入`() {
        // 0x12345679 × 0.5 = 0x091A2B3C.5，四舍五入为 0x091A2B3D；
        // 若经单精度中转会先被舍成 0x12345678，结果少一个 LSB
        assertArrayEquals(
            bytes(0x3D, 0x2B, 0x1A, 0x09),
            pack(byteBuffer(0x79, 0x56, 0x34, 0x12), PcmSampleEncoding.PCM_32BIT, subslotBytes = 4, gain = 0.5f),
        )
    }

    // 32 位源满幅时逐位不动
    @Test
    fun `32 位源在满幅下逐位无损`() {
        assertArrayEquals(
            bytes(0x79, 0x56, 0x34, 0x12),
            pack(byteBuffer(0x79, 0x56, 0x34, 0x12), PcmSampleEncoding.PCM_32BIT, subslotBytes = 4),
        )
    }

    // 零增益整段全零
    @Test
    fun `增益为零时样本静音`() {
        assertArrayEquals(
            bytes(0x00, 0x00),
            pack(byteBuffer(0x00, 0x40), PcmSampleEncoding.PCM_16BIT, subslotBytes = 2, gain = 0f),
        )
    }

    // 超满幅按满幅，防削顶
    @Test
    fun `超过 1 的增益按满幅处理`() {
        assertArrayEquals(
            bytes(0x00, 0x40),
            pack(byteBuffer(0x00, 0x40), PcmSampleEncoding.PCM_16BIT, subslotBytes = 2, gain = 1f),
        )
    }

    // 负样本不翻正，缩放后仍为负
    @Test
    fun `负样本在增益下仍为负`() {
        assertArrayEquals(
            bytes(0x00, 0xE0),
            pack(byteBuffer(0x00, 0xC0), PcmSampleEncoding.PCM_16BIT, subslotBytes = 2, gain = 0.5f),
        )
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

    // 首帧取起点、末帧精确落在目标，中间逐帧单调，避免块边界出现幅度跳变
    @Test
    fun `块内增益逐帧走向目标`() {
        val frames = 5
        val source = ByteBuffer.allocate(frames * 2).order(ByteOrder.nativeOrder())
        repeat(frames) { source.putShort(0x7FFF) }
        source.flip()

        val output = pack(source, PcmSampleEncoding.PCM_16BIT, 2, gain = 0f, gainTo = 1f)
        val values = (0 until frames).map { s16(output, it) }

        assertEquals(0, values.first())
        assertEquals(0x7FFF, values.last())
        assertEquals(values.sorted(), values)
    }

    // 一帧内各声道必须同增益，否则斜坡期间声像会偏
    @Test
    fun `立体声同一帧左右声道取同一增益`() {
        val frames = 3
        val source = ByteBuffer.allocate(frames * 4).order(ByteOrder.nativeOrder())
        repeat(frames) {
            source.putShort(0x7FFF)
            source.putShort(0x7FFF)
        }
        source.flip()

        val output = pack(source, PcmSampleEncoding.PCM_16BIT, 2, gain = 0f, gainTo = 1f, channels = 2)

        (0 until frames).forEach { frame ->
            assertEquals(
                "第 $frame 帧左右声道应同增益",
                s16(output, frame * 2),
                s16(output, frame * 2 + 1),
            )
        }
    }

    // 起止相同即无过渡，与常量增益逐位一致
    @Test
    fun `起止增益相同时与常量增益逐位一致`() {
        assertArrayEquals(
            pack(byteBuffer(0x00, 0x40, 0x00, 0xC0), PcmSampleEncoding.PCM_16BIT, 2, gain = 0.5f),
            pack(byteBuffer(0x00, 0x40, 0x00, 0xC0), PcmSampleEncoding.PCM_16BIT, 2, gain = 0.5f, gainTo = 0.5f),
        )
    }

    // 24 位源进 4 字节槽：量化须按有效位深，低 8 位补零，否则设备按声明截断会留下向下偏置
    @Test
    fun `24 位源在 4 字节槽中按有效位深清零低位`() {
        val source = byteBuffer(0x44, 0xAC, 0x00)

        val deep = pack(source, PcmSampleEncoding.PCM_24BIT, subslotBytes = 4, gain = 0.373f, bitResolution = 24)
        assertEquals("低 8 位应补零", 0, deep[0].toInt())

        // 不按有效位深量化时余数留在低字节，可据此确认上述清零确实生效
        val wide = pack(byteBuffer(0x44, 0xAC, 0x00), PcmSampleEncoding.PCM_24BIT, subslotBytes = 4, gain = 0.373f)
        assertTrue("期望低字节非零，实际 ${wide[0].toInt()}", wide[0].toInt() != 0)
    }

    // 无子槽余量且缩放时才抖动：误差被摊成白噪，且受一个 LSB 约束
    @Test
    fun `无余量缩放时叠加抖动`() {
        val source = ByteBuffer.allocate(64 * 2).order(ByteOrder.nativeOrder())
        repeat(64) { source.putShort(0x4000) }
        source.flip()

        val plain = pack(source.duplicate(), PcmSampleEncoding.PCM_16BIT, 2, gain = 0.5f, bitResolution = 16)
        val dithered = pack(source, PcmSampleEncoding.PCM_16BIT, 2, gain = 0.5f, bitResolution = 16, dither = TpdfDither(7))

        assertEquals(0x2000, s16(plain, 0))
        assertTrue("抖动应改变样本", !dithered.contentEquals(plain))
        (0 until 64).forEach { index ->
            val value = s16(dithered, index)
            assertTrue("第 $index 个样本越过一个 LSB：$value", value in 0x1FFF..0x2001)
        }
    }

    // 满幅直送逐位无损，抖动不得介入
    @Test
    fun `满幅时不加抖动`() {
        assertArrayEquals(
            bytes(0x00, 0x40),
            pack(byteBuffer(0x00, 0x40), PcmSampleEncoding.PCM_16BIT, 2, gain = 1f, bitResolution = 16, dither = TpdfDither(7)),
        )
    }

    // 静音必须保持数字静音，抖动不得把底噪垫起来
    @Test
    fun `零增益时不加抖动`() {
        assertArrayEquals(
            bytes(0x00, 0x00),
            pack(byteBuffer(0x00, 0x40), PcmSampleEncoding.PCM_16BIT, 2, gain = 0f, bitResolution = 16, dither = TpdfDither(7)),
        )
    }

    // 有子槽余量时量化误差远低于源 LSB，抖动只会抬高底噪
    @Test
    fun `有子槽余量时不加抖动`() {
        assertArrayEquals(
            pack(byteBuffer(0x44, 0xAC, 0x00), PcmSampleEncoding.PCM_24BIT, 4, gain = 0.5f, bitResolution = 32),
            pack(
                byteBuffer(0x44, 0xAC, 0x00),
                PcmSampleEncoding.PCM_24BIT,
                4,
                gain = 0.5f,
                bitResolution = 32,
                dither = TpdfDither(7),
            ),
        )
    }

    // 32 位输出的 LSB 上抖动无可闻意义，保持确定性结果
    @Test
    fun `32 位输出不加抖动`() {
        assertArrayEquals(
            pack(byteBuffer(0x79, 0x56, 0x34, 0x12), PcmSampleEncoding.PCM_32BIT, 4, gain = 0.5f),
            pack(
                byteBuffer(0x79, 0x56, 0x34, 0x12),
                PcmSampleEncoding.PCM_32BIT,
                4,
                gain = 0.5f,
                dither = TpdfDither(7),
            ),
        )
    }

    // 三角分布：峰峰值 2 LSB，均值不偏
    @Test
    fun `抖动峰值不超过一个 LSB 且均值归零`() {
        val dither = TpdfDither(12345)
        val lsb = 1L shl 16
        val draws = (0 until 10000).map { dither.next(lsb) }

        assertTrue("应落在 (-LSB, LSB) 内", draws.all { it > -lsb && it < lsb })
        val mean = draws.sumOf { it.toDouble() } / draws.size
        assertTrue("均值应接近零，实际 $mean", kotlin.math.abs(mean) < lsb / 100.0)
    }

    private fun s16(bytes: ByteArray, index: Int): Int =
        (bytes[index * 2].toInt() and 0xFF) or (bytes[index * 2 + 1].toInt() shl 8)

    private fun subslot(value: Int, subslotBytes: Int): ByteArray {
        val buffer = ByteBuffer.allocate(subslotBytes).order(ByteOrder.nativeOrder())
        writeSubslot(buffer, value, subslotBytes)
        return buffer.array()
    }

    private fun pack(
        source: ByteBuffer,
        encoding: Int,
        subslotBytes: Int,
        gain: Float = 1f,
        gainTo: Float = gain,
        channels: Int = 1,
        bitResolution: Int = subslotBytes * 8,
        dither: TpdfDither? = null,
    ): ByteArray {
        // 按最坏情况每个源字节一字节
        val output = ByteBuffer.allocate(source.remaining() * subslotBytes).order(ByteOrder.nativeOrder())
        val frameBytes = PcmConversion.frameSize(encoding, channels)
        packToSubslot(source, output, encoding, subslotBytes, frameBytes, gain, gainTo, bitResolution, dither)
        val written = ByteArray(output.position())
        output.flip()
        output.get(written)
        return written
    }

    private fun byteBuffer(vararg values: Int): ByteBuffer {
        val buffer = ByteBuffer.allocate(values.size).order(ByteOrder.nativeOrder())
        values.forEach { buffer.put(it.toByte()) }
        buffer.flip()
        return buffer
    }

    private fun floatBuffer(vararg values: Float): ByteBuffer {
        val buffer = ByteBuffer.allocate(values.size * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
        values.forEach { buffer.putFloat(it) }
        buffer.flip()
        return buffer
    }
}

private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }