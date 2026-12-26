package com.yichao.evilgodxu.core.audio

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yichao.evilgodxu.core.audio.analysis.FlacFrameWindow
import com.yichao.evilgodxu.core.audio.analysis.FlacStreamHeader
import com.yichao.evilgodxu.core.audio.codec.PcmEncoding
import com.yichao.evilgodxu.core.audio.flac.FlacNativeDecoder
import com.yichao.evilgodxu.core.audio.flac.FlacSpecificConfig
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 自研解复用与容器逐帧必须解出同一份 PCM。
 *
 * 频谱分析对裸 FLAC 不再走 MediaExtractor 的逐帧 advance，改由解码核自己报帧长前进；
 * 两条路径只要有一帧错位，后面整首歌都会挪位，所以按整段字节比对。
 */
@RunWith(AndroidJUnit4::class)
class FlacDemuxEquivalenceTest {

    @Test
    fun `自研解复用与容器逐帧解出相同 PCM`() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.getExternalFilesDir(null), FIXTURE)
        assertTrue("缺少夹具 ${file.absolutePath}", file.isFile)

        val extractor = MediaExtractor()
        val config: FlacSpecificConfig
        try {
            extractor.setDataSource(file.absolutePath)
            val index = (0 until extractor.trackCount).first { i ->
                extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)
                    .orEmpty().startsWith("audio/")
            }
            val format = extractor.getTrackFormat(index)
            val csd = format.getByteBuffer("csd-0")!!
            val bytes = ByteArray(csd.remaining()).also { csd.duplicate().get(it) }
            config = FlacSpecificConfig.parse(bytes) ?: error("csd-0 不是 FLAC STREAMINFO")
            extractor.selectTrack(index)

            val byExtractor = decodeByExtractor(extractor, config)
            val byWindow = decodeByWindow(file, config)

            assertEquals("帧数不一致", byExtractor.frames, byWindow.frames)
            assertEquals("样本数不一致", byExtractor.samples, byWindow.samples)
            assertArrayEquals("PCM 字节不一致", byExtractor.pcm, byWindow.pcm)
        } finally {
            extractor.release()
        }
    }

    /** 容器路径：与改造前的分析路径同一套逐帧读法 */
    private fun decodeByExtractor(extractor: MediaExtractor, config: FlacSpecificConfig): Decoded {
        val output = PcmAccumulator()
        FlacNativeDecoder(config).use { decoder ->
            var frame = ByteArray(INITIAL_FRAME_BYTES)
            while (true) {
                val size = extractor.sampleSize.toInt()
                if (size < 0) break
                if (size > frame.size) frame = ByteArray(size)
                if (extractor.readSampleData(ByteBuffer.wrap(frame), 0) < 0) break
                decoder.decodeSkippingCorrupt(frame, size)
                output.append(decoder)
                extractor.advance()
            }
        }
        return output.build()
    }

    /** 自研路径：按窗口喂文件，靠核报出的帧长前进 */
    private fun decodeByWindow(file: File, config: FlacSpecificConfig): Decoded {
        val output = PcmAccumulator()
        FlacNativeDecoder(config).use { decoder ->
            FileInputStream(file).use { input ->
                val firstFrame = FlacStreamHeader.seekFirstFrame(input)
                if (firstFrame < 0) input.channel.position(0)
                val window = FlacFrameWindow(input)
                var resync = firstFrame < 0
                while (true) {
                    if (window.available == 0 && !window.refill()) break
                    if (resync) {
                        val status = decoder.tryDecodeResynced(
                            window.buffer,
                            window.start,
                            window.available,
                        )
                        if (status > 0) {
                            window.consume(decoder.skippedBytes + decoder.consumedBytes)
                            resync = false
                        } else {
                            window.consume(window.available)
                            if (!window.refill()) break
                            continue
                        }
                    } else {
                        val status = decoder.tryDecode(window.buffer, window.start, window.available)
                        if (status > 0) {
                            window.consume(decoder.consumedBytes)
                        } else if (status == STREAM_TRUNCATED && !window.eof) {
                            if (window.available == window.buffer.size && !window.grow()) break
                            if (!window.refill()) break
                            continue
                        } else {
                            resync = true
                            continue
                        }
                    }
                    output.append(decoder)
                }
            }
        }
        return output.build()
    }

    private class PcmAccumulator {
        private var out = ByteArray(INITIAL_PCM_BYTES)
        private var size = 0
        // 写出走直接缓冲，native 只认 GetDirectBufferAddress
        private var direct: ByteBuffer =
            ByteBuffer.allocateDirect(INITIAL_PCM_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        var frames = 0
            private set
        var samples = 0L
            private set

        fun append(decoder: FlacNativeDecoder) {
            val byteCount = decoder.frameByteCount(PcmEncoding.FLOAT)
            if (byteCount <= 0) return
            if (direct.capacity() < byteCount) {
                direct = ByteBuffer.allocateDirect(byteCount).order(ByteOrder.LITTLE_ENDIAN)
            }
            if (size + byteCount > out.size) {
                out = out.copyOf(maxOf(out.size * 2, size + byteCount))
            }
            direct.clear()
            val written = decoder.writePcm(direct, PcmEncoding.FLOAT)
            if (written != byteCount) error("写入 $written 字节，预期 $byteCount")
            direct.clear()
            direct.get(out, size, byteCount)
            size += byteCount
            frames++
            samples += decoder.sampleCount
        }

        fun build() = Decoded(pcm = out.copyOf(size), frames = frames, samples = samples)
    }

    private data class Decoded(val pcm: ByteArray, val frames: Int, val samples: Long)

    private companion object {
        const val FIXTURE = "bench/tone-120s.flac"
        const val INITIAL_FRAME_BYTES = 64 * 1024
        const val INITIAL_PCM_BYTES = 1 shl 20
        const val STREAM_TRUNCATED = -2
    }
}