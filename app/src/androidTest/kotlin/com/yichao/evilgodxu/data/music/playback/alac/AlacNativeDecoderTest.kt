package com.yichao.evilgodxu.data.music.playback.alac

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.data.music.playback.audio.bitDepth
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真机侧的 ALAC 验收：Kotlin 实现已移除，golden 摘要只能在这里守。
 * 期望值取自独立解码器（ffmpeg）对同一批帧的输出。
 */
@RunWith(AndroidJUnit4::class)
class AlacNativeDecoderTest {

    private val config = requireNotNull(AlacSpecificConfig.parse(COOKIE)) { "cookie 应能解析" }

    @Test
    fun `逐帧解出与参考解码器一致的 PCM`() {
        val frames = readAsset(PREFIX_FIXTURE)
        var offset = 0
        AlacNativeDecoder(config).use { decoder ->
            val out = directBuffer(config.frameLength * config.channelCount * Int.SIZE_BYTES)
            FRAME_SIZES.forEachIndexed { index, size ->
                decoder.decode(frames.copyOfRange(offset, offset + size), size)

                assertEquals(config.frameLength, decoder.sampleCount)
                val written = decoder.writePcm(out, PcmEncoding.INT32)
                assertEquals(
                    "第 $index 帧（$size 字节）解出的 PCM 与参考解码器不一致",
                    EXPECTED_DIGESTS[index],
                    sha256(out, written),
                )
                offset += size
            }
        }
        assertEquals("前缀夹具应恰好用完", frames.size, offset)
    }

    @Test
    fun `尾部不完整帧按自身样本数解码`() {
        val frame = readAsset(PARTIAL_FRAME_FIXTURE)

        AlacNativeDecoder(config).use { decoder ->
            decoder.decode(frame, frame.size)

            assertEquals("分片帧的样本数应取自位流", PARTIAL_FRAME_SAMPLES, decoder.sampleCount)
            val out = directBuffer(config.frameLength * config.channelCount * Int.SIZE_BYTES)
            val written = decoder.writePcm(out, PcmEncoding.INT32)
            assertEquals(
                "分片帧解出的 PCM 与参考解码器不一致",
                EXPECTED_PARTIAL_DIGEST,
                sha256(out, written),
            )
        }
    }

    @Test
    fun `输出编码按位宽换算且不丢样本`() {
        val frame = readAsset(PREFIX_FIXTURE).copyOf(FRAME_SIZES[0])
        val interleavedMax = config.frameLength * config.channelCount

        AlacNativeDecoder(config).use { decoder ->
            decoder.decode(frame, frame.size)
            val samples = decoder.sampleCount
            val values = samples * config.channelCount

            // 24 位输出就是源码样本本身，拿它当其余编码的参照
            val narrow24 = directBuffer(interleavedMax * 3)
            val written = decoder.writePcm(narrow24, PcmEncoding.INT24)
            assertEquals(values * 3, written)
            val packedBytes = ByteArray(written)
            val packedView = narrow24.duplicate()
            packedView.position(0)
            packedView.get(packedBytes, 0, written)
            val reference = IntArray(values) { index ->
                val raw = (packedBytes[index * 3].toInt() and 0xFF) or
                    ((packedBytes[index * 3 + 1].toInt() and 0xFF) shl 8) or
                    ((packedBytes[index * 3 + 2].toInt() and 0xFF) shl 16)
                // 取补码：24 位样本按低位解释
                (raw shl 8) shr 8
            }

            // 宽转 32 位：左移 8 位补齐
            val wide = directBuffer(interleavedMax * Int.SIZE_BYTES)
            decoder.writePcm(wide, PcmEncoding.INT32)
            val pcm32 = wide.duplicate().order(ByteOrder.nativeOrder()).asIntBuffer()
            for (index in 0 until values) {
                assertEquals(
                    "第 $index 个样本的 32 位换算不一致",
                    reference[index] shl 8,
                    pcm32.get(index),
                )
            }

            // 窄转 16 位：右移 8 位截断
            val narrow16 = directBuffer(interleavedMax * Short.SIZE_BYTES)
            decoder.writePcm(narrow16, PcmEncoding.INT16)
            val pcm16 = narrow16.duplicate().order(ByteOrder.nativeOrder()).asShortBuffer()
            for (index in 0 until values) {
                assertEquals(
                    "第 $index 个样本的 16 位截断不一致",
                    reference[index] shr 8,
                    pcm16.get(index).toInt(),
                )
            }

            // 浮点按源码位深归一化，不引入额外增益
            val floats = directBuffer(interleavedMax * Float.SIZE_BYTES)
            decoder.writePcm(floats, PcmEncoding.FLOAT)
            val pcmFloat = floats.duplicate().order(ByteOrder.nativeOrder()).asFloatBuffer()
            val scale = (1 shl (config.bitDepth - 1)).toFloat()
            for (index in 0 until values) {
                assertEquals(
                    "第 $index 个样本的浮点归一化不一致",
                    reference[index] / scale,
                    pcmFloat.get(index),
                    0f,
                )
            }
        }
    }

    @Test
    fun `非法附加位数被拒绝`() {
        val frame = readAsset(PREFIX_FIXTURE).copyOf(FRAME_SIZES[0])
        setBits(frame, FLAGS_BIT_POSITION + 1, 2, 0b11)

        AlacNativeDecoder(config).use { decoder ->
            val error = runCatching { decoder.decode(frame, frame.size) }.exceptionOrNull()
            assertTrue("非法帧头应被拒", error is IllegalArgumentException)
        }
    }

    private fun directBuffer(bytes: Int): ByteBuffer = ByteBuffer.allocateDirect(bytes)

    private fun sha256(buffer: ByteBuffer, length: Int): String {
        val bytes = ByteArray(length)
        val reader = buffer.duplicate()
        reader.position(0)
        reader.get(bytes, 0, length)
        return MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun readAsset(name: String): ByteArray =
        InstrumentationRegistry.getInstrumentation().context.assets.open("audio/$name")
            .use { it.readBytes() }

    /** 按位写入 MSB 在前，用于构造非法头 */
    private fun setBits(target: ByteArray, position: Int, count: Int, value: Int) {
        for (offset in 0 until count) {
            val bit = (value shr (count - 1 - offset)) and 1
            val index = position + offset
            val mask = 1 shl (7 - (index and 7))
            val current = target[index shr 3].toInt() and 0xFF
            target[index shr 3] = (if (bit == 1) current or mask else current and mask.inv()).toByte()
        }
    }

    private companion object {
        /** 容器下发的 ALACSpecificConfig */
        val COOKIE = hex("000010000018280a0e0200ff000060040046500000017700")

        /** 前缀夹具里逐帧的字节数，按容器样本表原样抄录 */
        val FRAME_SIZES =
            intArrayOf(8224, 8224, 8224, 8237, 8224, 8224, 12655, 16767, 15671, 15260, 15049, 15187, 16175, 17149)

        /** 各帧 32 位 PCM 的 SHA-256 期望值 */
        val EXPECTED_DIGESTS = arrayOf(
            "7a57d4e7a2eed0bef0ed78ca897abebe2f92cc14cc814ee3d07a9f8690729b45",
            "dc9eb23358622728282f53c4a8e98710c7dd83a1d672a945095d7d8329f9fc5c",
            "4bb1046071752770dbe9c7b8b6224861b2a4475c0148f33235d6994f1116c595",
            "0105df8acca6563b889d13628579b721464a045c2cda52c91f9384336c4bcc86",
            "64972e0699a1125b543038ebdf8d4afacbc1e3eeb999a7c8641ba68e1c1322de",
            "a2c3acc00804a184ffd65b6f543cddfb8124e88a03a1d0bd0f4a139c847e6089",
            "80f4fb59f113ac3113d7764b5fd846c3db48dd5324a01e8f85eba9bb48c281c4",
            "b27b32536e3a3713c4ff8dd651c73abcdd05a48a7863da4cf7fa4eece85aa100",
            "d1c4c78c09af9742fd17f624e7a15f9e08aef585a85f56f98f7a54dcf6f2afcc",
            "f10c29d23607ed1bf10b026104fa23f18b1be9f175f8a969648df5ce803d951a",
            "ffb570c3da28698967de6f90c7dd9685f7f62445232bf1aab8fbad6a6999b6bc",
            "e53606ff47c837981e3290836d8c6009986ca41dc7e0adb3a1be21398a196b39",
            "1cfb8566c3ddb00564c2a9308dad6d7470a0b4e52af3c7621816e43cbc65698d",
            "a751c9bce1fbac6d8dd211ccfedbed28a3882a22189b75ea98f0a24edd810077",
        )

        const val PREFIX_FIXTURE = "alac-frames-prefix.bin"
        const val PARTIAL_FRAME_FIXTURE = "alac-frame-partial.bin"
        const val PARTIAL_FRAME_SAMPLES = 154
        const val EXPECTED_PARTIAL_DIGEST =
            "5b45929db3579a09eca88f37ff3b86ef69cfe3af1e424aa84e11c47bd60cc86b"

        /** 标志字节起始位：3+4+12 位 */
        const val FLAGS_BIT_POSITION = 19

        fun hex(text: String): ByteArray =
            ByteArray(text.length / 2) { text.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
