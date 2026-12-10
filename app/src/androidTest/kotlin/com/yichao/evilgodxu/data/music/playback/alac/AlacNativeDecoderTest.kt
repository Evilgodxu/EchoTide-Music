package com.yichao.evilgodxu.data.music.playback.alac

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 真机侧的原生核验收：同一批真实帧必须解出与 Kotlin 实现逐字节相同的 PCM。
 * 期望摘要与 AlacDecoderCoreTest 同源，那里验的是算法，这里验的是 JNI 边界与指令实现。
 */
@RunWith(AndroidJUnit4::class)
class AlacNativeDecoderTest {

    private val config = requireNotNull(AlacSpecificConfig.parse(COOKIE)) { "cookie 应能解析" }

    @Test
    fun `原生核逐帧解出与参考解码器一致的 PCM`() {
        val frames = readAsset(PREFIX_FIXTURE)
        var offset = 0
        AlacNativeDecoder(config).use { decoder ->
            FRAME_SIZES.forEachIndexed { index, size ->
                decoder.decode(frames.copyOfRange(offset, offset + size), size)

                assertEquals(config.frameLength, decoder.sampleCount)
                assertEquals(
                    "第 $index 帧（$size 字节）解出的 PCM 与参考解码器不一致",
                    EXPECTED_DIGESTS[index],
                    sha256(encodePcm(decoder, AlacOutputEncoding.INT32)),
                )
                offset += size
            }
        }
        assertEquals("前缀夹具应恰好用完", frames.size, offset)
    }

    @Test
    fun `原生核与 Kotlin 实现逐样本一致`() {
        val frames = readAsset(PREFIX_FIXTURE)
        var offset = 0
        AlacNativeDecoder(config).use { native ->
            val reference = AlacFrameDecoder(config)
            FRAME_SIZES.forEachIndexed { index, size ->
                val frame = frames.copyOfRange(offset, offset + size)
                native.decode(frame, size)
                reference.decode(frame, size)

                assertEquals("第 $index 帧样本数不一致", reference.sampleCount, native.sampleCount)
                reference.channels.forEachIndexed { channel, samples ->
                    assertArrayEquals(
                        "第 $index 帧第 $channel 声道不一致",
                        samples.copyOf(reference.sampleCount),
                        native.channels[channel].copyOf(native.sampleCount),
                    )
                }
                offset += size
            }
        }
    }

    @Test
    fun `原生核解出尾部不完整帧`() {
        val frame = readAsset(PARTIAL_FRAME_FIXTURE)

        AlacNativeDecoder(config).use { decoder ->
            decoder.decode(frame, frame.size)

            assertEquals("分片帧的样本数应取自位流", PARTIAL_FRAME_SAMPLES, decoder.sampleCount)
            assertEquals(
                "分片帧解出的 PCM 与参考解码器不一致",
                EXPECTED_PARTIAL_DIGEST,
                sha256(encodePcm(decoder, AlacOutputEncoding.INT32)),
            )
        }
    }

    @Test
    fun `原生核拒绝非法附加位数`() {
        val frame = readAsset(PREFIX_FIXTURE).copyOf(FRAME_SIZES[0])
        setBits(frame, FLAGS_BIT_POSITION + 1, 2, 0b11)

        AlacNativeDecoder(config).use { decoder ->
            val error = runCatching { decoder.decode(frame, frame.size) }.exceptionOrNull()
            assertEquals(IllegalArgumentException::class.java, error?.javaClass)
        }
    }

    private fun encodePcm(decoder: AlacCoreDecoder, encoding: AlacOutputEncoding): ByteArray {
        val bytes = AlacPcmEncoder.frameByteCount(decoder.sampleCount, decoder.channelCount, encoding)
        val buffer = ByteBuffer.allocate(bytes).order(ByteOrder.nativeOrder())
        AlacPcmEncoder.encode(
            channels = decoder.channels,
            sampleCount = decoder.sampleCount,
            channelCount = decoder.channelCount,
            bitDepth = config.bitDepth,
            encoding = encoding,
            out = buffer,
        )
        return buffer.array()
    }

    private fun readAsset(name: String): ByteArray {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        return assets.open("audio/$name").use { it.readBytes() }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }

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

        /** 各帧 32 位 PCM 的 SHA-256 期望值，与 AlacDecoderCoreTest 同源 */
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
