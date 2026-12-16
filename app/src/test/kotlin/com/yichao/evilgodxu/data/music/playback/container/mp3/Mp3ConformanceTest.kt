package com.yichao.evilgodxu.data.music.playback.container.mp3

import androidx.media3.extractor.mp3.Mp3Extractor
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.MemorySource
import com.yichao.evilgodxu.data.music.playback.container.Mp3StreamFormat
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.media3Extract
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Mp3ConformanceTest {

    @Test
    fun `真实 MP3 夹具逐帧载荷时间戳时长与裁剪参数和 Media3 一致`() {
        for (name in FIXTURES) {
            assertConforms(name)
        }
    }

    @Test
    fun `截断尾帧不完整字节不交付且完整帧仍与 Media3 时间戳一致`() {
        val name = "mp3-truncated.mp3"
        val bytes = File("src/test/resources/audio/$name").readBytes()
        val oracle = media3Extract({ Mp3Extractor() }, bytes)
        val demuxer = checkNotNull(Mp3Container.open(MemorySource(bytes)))
        val packet = PacketBuffer(ByteBuffer.allocateDirect(4_096))
        val collected = ByteArrayOutputStream()
        val times = mutableListOf<Long>()
        while (true) {
            if (demuxer.read(packet) == DemuxRead.EndOfStream) break
            times += packet.timeUs
            val chunk = ByteArray(packet.payload.remaining())
            packet.payload.get(chunk)
            collected.write(chunk)
        }
        val complete = collected.toByteArray()

        assertEquals(oracle.sampleTimes, times)
        assertTrue("截断字节应比完整帧交付多出尾帧零头", oracle.samples.size > complete.size)
        assertArrayEquals(oracle.samples.copyOf(complete.size), complete)
    }

    private fun assertConforms(name: String) {
        val bytes = File("src/test/resources/audio/$name").readBytes()
        val oracle = media3Extract({ Mp3Extractor() }, bytes)
        val demuxer = checkNotNull(Mp3Container.open(MemorySource(bytes)))
        val format = demuxer.info.format as Mp3StreamFormat

        assertEquals(name, oracle.sampleRate, format.sampleRate)
        assertEquals(name, oracle.channelCount, format.channelCount)
        assertEquals(name, oracle.encoderDelay, format.encoderDelay)
        assertEquals(name, oracle.encoderPadding, format.encoderPadding)
        assertEquals(name, oracle.durationUs, demuxer.info.durationUs)

        val packet = PacketBuffer(ByteBuffer.allocateDirect(4_096))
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

    private companion object {
        val FIXTURES = listOf(
            "mp3-gapless.mp3",
            "mp3-m1-32000-mono-cbr32.mp3",
            "mp3-m1-44100-bass-transient.mp3",
            "mp3-m1-44100-joint-cbr128.mp3",
            "mp3-m1-44100-transients.mp3",
            "mp3-m1-44100-vbr-v6.mp3",
            "mp3-m1-48000-stereo-cbr320.mp3",
            "mp3-m2-22050-stereo-cbr64.mp3",
            "mp3-m2-24000-mono-cbr48.mp3",
            "mp3-m25-11025-stereo-cbr32.mp3",
            "mp3-m25-8000-mono-cbr16.mp3",
        )
    }
}
