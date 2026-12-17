package com.yichao.evilgodxu.data.music.analysis

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.data.music.playback.aiff.AiffCompressedDecoder
import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.container.AiffCompressedStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AiffCompression
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.PcmSampleFormat
import com.yichao.evilgodxu.data.music.playback.container.PcmStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.aiff.AiffContainer
import com.yichao.evilgodxu.data.music.playback.container.packetCapacityOf
import com.yichao.evilgodxu.data.music.playback.pcm.PcmNativeDecoder
import com.yichao.evilgodxu.data.music.playback.pipeline.FileRandomAccessSource
import com.yichao.evilgodxu.data.music.playback.pipeline.PcmPacketDecoder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 原生 PCM/AIFF-C 解码核与 Kotlin 参考实现逐字节对照。
 *
 * 对同一夹具、同一写出编码，两边解出并写出的 PCM 必须完全一致；IMA4 参考实现一次只吃
 * 一个 68 字节单元，这里按单元逐个喂并拼出参考结果，再与原生一次吃整包的结果比对，
 * 同时覆盖跨包预测器状态与合批边界。
 */
@RunWith(AndroidJUnit4::class)
class NativePcmDecoderEquivalenceTest {

    @Test
    fun `AIFF 与 AIFC 原生解码输出与参考实现逐字节一致`() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixtures = listOf(
            "40-AIFF-8bit.aiff",
            "41-AIFF-16bit.aiff",
            "42-AIFF-24bit.aiff",
            "43-AIFF-32bit.aiff",
            "44-AIFC-sowt16.aifc",
            "45-AIFC-fl32.aifc",
            "46-AIFC-fl64.aifc",
            "47-AIFC-ulaw.aifc",
            "48-AIFC-alaw.aifc",
            "49-AIFC-ima4.aifc",
        )
        for (name in fixtures) {
            val file = File(context.getExternalFilesDir(null), "bench/$name")
            assertTrue("缺少夹具 ${file.absolutePath}", file.isFile)
            compareFixture(file)
        }
    }

    private fun compareFixture(file: File) {
        val source = FileRandomAccessSource(file)
        val demuxer = AiffContainer.open(source)
        assertTrue("${file.name} 打不开", demuxer != null)
        demuxer!!
        try {
            val format = demuxer.info.format
            val encodings = when (format) {
                is PcmStreamFormat -> listOf(productionEncoding(format), PcmEncoding.FLOAT).distinct()
                is AiffCompressedStreamFormat -> listOf(PcmEncoding.INT16, PcmEncoding.FLOAT)
                else -> error("未知 AIFF 格式：${format::class.simpleName}")
            }
            for (encoding in encodings) {
                compareEncoding(file, encoding)
            }
        } finally {
            demuxer.close()
        }
    }

    private fun compareEncoding(file: File, encoding: PcmEncoding) {
        val source = FileRandomAccessSource(file)
        val demuxer = AiffContainer.open(source) ?: error("打不开 ${file.name}")
        val format = demuxer.info.format
        val capacity = packetCapacityOf(format)
        val packetBuffer = ByteBuffer.allocateDirect(capacity)
        val packet = PacketBuffer(packetBuffer)
        val native: InProcessDecoder
        val reference: InProcessDecoder
        val isIma4: Boolean
        when (format) {
            is PcmStreamFormat -> {
                native = PcmNativeDecoder.forLinear(format)
                reference = PcmPacketDecoder(format)
                isIma4 = false
            }
            is AiffCompressedStreamFormat -> {
                native = PcmNativeDecoder.forCompressed(format)
                reference = AiffCompressedDecoder(format)
                isIma4 = format.compression == AiffCompression.Ima4
            }
            else -> error("未知格式")
        }
        try {
            var frames = 0L
            while (frames < MAX_FRAMES) {
                if (demuxer.read(packet) != DemuxRead.Packet) break
                val size = packetBuffer.remaining()
                if (size <= 0) continue
                val input = ByteArray(size)
                packetBuffer.get(input, 0, size)
                native.decode(input, size)
                val nativeCount = native.sampleCount
                val nativeBytes = native.frameByteCount(encoding)
                val nativeOut = ByteBuffer.allocateDirect(nativeBytes).order(ByteOrder.LITTLE_ENDIAN)
                val written = native.writePcm(nativeOut, encoding)
                assertEquals("${file.name} $encoding 写出字节数", nativeBytes, written)

                val referenceBytes: ByteArray
                if (isIma4) {
                    val channels = format.channelCount
                    val unitBytes = AiffCompression.IMA4_CHANNEL_BLOCK_BYTES * channels
                    val units = size / unitBytes
                    val unitFrameBytes = AiffCompression.Ima4.framesPerUnit * channels *
                        encoding.bytesPerSample
                    val referenceOut = ByteBuffer.allocateDirect(units * unitFrameBytes)
                        .order(ByteOrder.LITTLE_ENDIAN)
                    for (unit in 0 until units) {
                        val unitInput = input.copyOfRange(unit * unitBytes, (unit + 1) * unitBytes)
                        reference.decode(unitInput, unitInput.size)
                        reference.writePcm(referenceOut, encoding)
                    }
                    referenceBytes = bytesOf(referenceOut, units * unitFrameBytes)
                } else {
                    reference.decode(input, size)
                    val count = reference.frameByteCount(encoding)
                    val referenceOut = ByteBuffer.allocateDirect(count).order(ByteOrder.LITTLE_ENDIAN)
                    reference.writePcm(referenceOut, encoding)
                    referenceBytes = bytesOf(referenceOut, count)
                }
                val nativeBytesOut = bytesOf(nativeOut, nativeBytes)
                assertArrayEquals("${file.name} $encoding 首差包 offset=$frames", referenceBytes, nativeBytesOut)
                frames += nativeCount
            }
            assertTrue("${file.name} $encoding 未比对到足够帧数：$frames", frames > 0)
        } finally {
            native.close()
            reference.close()
            demuxer.close()
        }
    }

    private fun productionEncoding(format: PcmStreamFormat): PcmEncoding = when (format.sampleFormat) {
        PcmSampleFormat.Unsigned8, PcmSampleFormat.Signed8, PcmSampleFormat.Signed16 -> PcmEncoding.INT16
        PcmSampleFormat.Signed24 -> PcmEncoding.INT24
        PcmSampleFormat.Signed32 -> PcmEncoding.INT32
        PcmSampleFormat.Float32, PcmSampleFormat.Float64 -> PcmEncoding.FLOAT
    }

    private fun bytesOf(buffer: ByteBuffer, size: Int): ByteArray {
        val view = buffer.duplicate()
        view.position(0)
        val out = ByteArray(size)
        view.get(out, 0, size)
        return out
    }

    private companion object {
        // 255 秒夹具只核前 400k 帧（约 8.3 秒），足够跨过多个 IMA4 合批包与预测器状态更新
        const val MAX_FRAMES = 400_000L
    }
}