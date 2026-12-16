package com.yichao.evilgodxu.data.music.playback.container.flac

import androidx.media3.common.C
import androidx.media3.extractor.flac.FlacExtractor
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.FlacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.MemorySource
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.media3Extract
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class FlacConformanceTest {

    @Test
    fun `真实 FLAC 样本逐帧载荷与时间戳和 Media3 一致`() {
        for (name in FIXTURES) {
            assertConforms(name, bufferCapacity = 64 * 1024)
        }
    }

    private fun assertConforms(name: String, bufferCapacity: Int) {
        val bytes = File("src/test/resources/audio/$name").readBytes()
        val oracle = media3Extract({ FlacExtractor() }, bytes)
        val demuxer = checkNotNull(FlacContainer.open(MemorySource(bytes)))
        val format = demuxer.info.format as FlacStreamFormat

        assertEquals(name, oracle.pcmEncoding, pcmEncodingOf(format.bitsPerSample))
        assertEquals(name, oracle.sampleRate, format.sampleRate)
        assertEquals(name, oracle.channelCount, format.channelCount)
        assertEquals(name, oracle.durationUs, demuxer.info.durationUs)

        val packet = PacketBuffer(ByteBuffer.allocateDirect(bufferCapacity))
        val collected = ByteArrayOutputStream()
        val times = mutableListOf<Long>()
        while (true) {
            if (demuxer.read(packet) == DemuxRead.EndOfStream) break
            times += packet.timeUs
            val chunk = ByteArray(packet.payload.remaining())
            packet.payload.get(chunk)
            collected.write(chunk)
        }
        assertEquals(name, oracle.sampleTimes, times)
        assertArrayEquals(name, oracle.samples, collected.toByteArray())
    }

    private fun pcmEncodingOf(bitsPerSample: Int): Int? = when (bitsPerSample) {
        8 -> C.ENCODING_PCM_8BIT
        16 -> C.ENCODING_PCM_16BIT
        24 -> C.ENCODING_PCM_24BIT
        32 -> C.ENCODING_PCM_32BIT
        else -> null
    }

    private companion object {
        val FIXTURES = listOf(
            "sample.flac",
            "flac-constant-mono16.flac",
            "flac-fixed1-impulse-mono16.flac",
            "flac-stereo32-midside.flac",
            "conformance-lpc.flac",
        )
    }
}
