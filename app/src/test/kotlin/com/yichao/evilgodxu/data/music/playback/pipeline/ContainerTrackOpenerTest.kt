package com.yichao.evilgodxu.data.music.playback.pipeline

import com.yichao.evilgodxu.data.music.playback.codec.InProcessDecoder
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.container.AacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AudioStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.ContainerOpener
import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.FlacStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.Mp3StreamFormat
import com.yichao.evilgodxu.data.music.playback.container.OpusStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.PcmStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.container.VorbisStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.packetCapacityOf
import com.yichao.evilgodxu.data.music.playback.core.DecoderAssembly
import com.yichao.evilgodxu.data.music.playback.core.TimelineEntry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

/** 适配层：按条目开容器、装配解码器与失败清理 */
class ContainerTrackOpenerTest {

    private val entry = TimelineEntry(mediaId = "1", sourceKey = "file:///music/1")

    private class TrackingBytesSource(bytes: ByteArray) : RandomAccessSource {
        private val data = bytes.copyOf()
        override val size: Long = data.size.toLong()
        var closed = false

        override fun read(offset: Long, target: ByteBuffer, length: Int): Int {
            if (closed) throw IllegalStateException("源已关闭")
            if (offset >= size) return 0
            val count = minOf(length.toLong(), size - offset, target.remaining().toLong()).toInt()
            if (count <= 0) return 0
            target.put(data, offset.toInt(), count)
            return count
        }

        override fun close() {
            closed = true
        }
    }

    private class StubDecoder : InProcessDecoder {
        var closed = false
        override val channelCount: Int = 2
        override val sampleRate: Int = 44_100
        override val sampleCount: Int = 0
        override fun decode(data: ByteArray, length: Int) = Unit
        override fun frameByteCount(encoding: PcmEncoding): Int = 0
        override fun writePcm(out: ByteBuffer, encoding: PcmEncoding): Int = 0
        override fun close() {
            closed = true
        }
    }

    private class RecordingFactory : ContainerDecoderFactory {
        val formats = mutableListOf<AudioStreamFormat>()
        val decoder = StubDecoder()

        override fun create(format: AudioStreamFormat): DecoderAssembly? {
            formats += format
            return DecoderAssembly(decoder, PcmEncoding.INT16)
        }
    }

    private fun fixture(name: String): ByteArray = File("src/test/resources/audio/$name").readBytes()

    private fun openFixture(name: String, factory: ContainerDecoderFactory): Pair<TrackingBytesSource, com.yichao.evilgodxu.data.music.playback.core.OpenedTrack> {
        val source = TrackingBytesSource(fixture(name))
        val opener = ContainerTrackOpener(openSource = { source }, decoderFactory = factory)
        return source to runBlocking { opener.open(entry) }
    }

    @Test
    fun `本地 FLAC 夹具识别为 FLAC 并按源规格装配解码器`() {
        val factory = RecordingFactory()
        val (source, track) = openFixture("sample.flac", factory)
        val format = track.demuxer.info.format
        assertTrue(format is FlacStreamFormat)
        assertTrue(factory.formats.single() === format)
        assertSame(factory.decoder, track.decoder)
        assertEquals(PcmEncoding.INT16, track.outputEncoding)
        assertEquals(packetCapacityOf(format), track.packetCapacity)
        assertFalse(source.closed)

        val packet = PacketBuffer(ByteBuffer.allocate(track.packetCapacity))
        assertEquals(DemuxRead.Packet, track.demuxer.read(packet))
        assertTrue(packet.payload.remaining() > 0)

        track.close()
        assertTrue(factory.decoder.closed)
        assertTrue(source.closed)
    }

    @Test
    fun `MP4 M4A 夹具识别为 AAC 规格`() {
        val factory = RecordingFactory()
        val (_, track) = openFixture("sample.m4a", factory)
        assertTrue(track.demuxer.info.format is AacStreamFormat)
        track.close()
    }

    @Test
    fun `OGG Opus 夹具识别为 Opus 规格`() {
        val factory = RecordingFactory()
        val (_, track) = openFixture("sample.opus", factory)
        assertTrue(track.demuxer.info.format is OpusStreamFormat)
        track.close()
    }

    @Test
    fun `OGG Vorbis 夹具识别为 Vorbis 规格并交工厂决定是否接管`() {
        val factory = RecordingFactory()
        val (_, track) = openFixture("sample.ogg", factory)
        assertTrue(track.demuxer.info.format is VorbisStreamFormat)
        track.close()
    }

    @Test
    fun `WAV 夹具识别为 PCM 规格`() {
        val factory = RecordingFactory()
        val (_, track) = openFixture("sample.wav", factory)
        assertTrue(track.demuxer.info.format is PcmStreamFormat)
        track.close()
    }

    @Test
    fun `MP3 夹具识别为 MP3 规格`() {
        val factory = RecordingFactory()
        val (_, track) = openFixture("mp3-m1-44100-joint-cbr128.mp3", factory)
        assertTrue(track.demuxer.info.format is Mp3StreamFormat)
        track.close()
    }

    @Test
    fun `没有容器接管时抛不支持并关闭数据源`() {
        val source = TrackingBytesSource(ByteArray(4096) { 0x5A })
        val opener = ContainerTrackOpener(openSource = { source }, decoderFactory = RecordingFactory())
        try {
            runBlocking { opener.open(entry) }
            fail("应抛出不支持异常")
        } catch (expected: DemuxException.UnsupportedContainer) {
            assertTrue(expected.message.orEmpty().isNotEmpty())
        }
        assertTrue(source.closed)
    }

    @Test
    fun `解码器工厂不接管时关闭已打开的条目并抛不支持`() {
        val source = TrackingBytesSource(fixture("sample.flac"))
        val opener = ContainerTrackOpener(
            openSource = { source },
            decoderFactory = ContainerDecoderFactory { null },
        )
        try {
            runBlocking { opener.open(entry) }
            fail("应抛出不支持异常")
        } catch (expected: DemuxException.UnsupportedContainer) {
            assertTrue(expected.message.orEmpty().contains("解码器"))
        }
        assertTrue(source.closed)
    }

    @Test
    fun `容器判定畸形时关闭数据源并透传异常`() {
        val source = TrackingBytesSource(fixture("sample.m4a"))
        val opener = ContainerTrackOpener(
            openSource = { source },
            decoderFactory = RecordingFactory(),
            containers = listOf(ContainerOpener { throw DemuxException.MalformedContainer("容器头损坏") }),
        )
        try {
            runBlocking { opener.open(entry) }
            fail("应透传畸形异常")
        } catch (expected: DemuxException.MalformedContainer) {
            assertEquals("容器头损坏", expected.message)
        }
        assertTrue(source.closed)
    }

    @Test
    fun `前一个容器不接管时继续尝试后续容器`() {
        val source = TrackingBytesSource(fixture("sample.wav"))
        val factory = RecordingFactory()
        val attempts = mutableListOf<String>()
        val opener = ContainerTrackOpener(
            openSource = { source },
            decoderFactory = factory,
            containers = listOf(
                ContainerOpener { attempts += "first"; null },
                ContainerOpener { attempts += "second"; com.yichao.evilgodxu.data.music.playback.container.wav.WavContainer.open(it) },
            ),
        )
        val track = runBlocking { opener.open(entry) }
        assertEquals(listOf("first", "second"), attempts)
        assertTrue(track.demuxer.info.format is PcmStreamFormat)
        assertFalse(source.closed)
        track.close()
        assertTrue(source.closed)
    }
}