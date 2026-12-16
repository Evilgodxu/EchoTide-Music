package com.yichao.evilgodxu.data.music.playback.container.wav

import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.AudioTime
import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.MemorySource
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.PcmSampleFormat
import com.yichao.evilgodxu.data.music.playback.container.PcmStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.WavFixtures
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WavContainerTest {

    @Test
    fun `PCM16 单声道按包缓冲容量整帧切块并给出连续时间戳`() {
        val payload = ByteArray(16_000) { (it % 251).toByte() }
        val wav = WavFixtures.riff(
            "fmt " to WavFixtures.fmtChunk(1, 1, 8_000, 16),
            "data" to payload,
        )
        val source = MemorySource(wav)
        val demuxer = checkNotNull(WavContainer.open(source))
        val format = demuxer.info.format as PcmStreamFormat

        assertEquals(PcmSampleFormat.Signed16, format.sampleFormat)
        assertEquals(8_000, format.sampleRate)
        assertEquals(1, format.channelCount)
        assertEquals(payload.size.toLong(), demuxer.info.dataLengthBytes)
        assertEquals(1_000_000L, demuxer.info.durationUs)

        val packet = PacketBuffer(ByteBuffer.allocateDirect(1_000))
        val collected = ByteArrayOutputStream()
        val times = mutableListOf<Long>()
        val durations = mutableListOf<Long>()
        while (true) {
            if (demuxer.read(packet) == DemuxRead.EndOfStream) break
            assertTrue(packet.isKeyframe)
            times += packet.timeUs
            durations += packet.durationUs
            val chunk = ByteArray(packet.payload.remaining())
            packet.payload.get(chunk)
            collected.write(chunk)
        }

        assertArrayEquals(payload, collected.toByteArray())
        assertEquals(16, times.size)
        assertEquals(0L, times.first())
        assertEquals(62_500L, times[1])
        assertEquals(937_500L, times.last())
        assertEquals(62_500L, durations.last())
        assertEquals(DemuxRead.EndOfStream, demuxer.read(packet))
        assertEquals(0, packet.payload.remaining())

        demuxer.close()
        assertTrue(source.closed)
    }

    @Test
    fun `未知块与奇数块按偶数字节对齐跳过`() {
        val payload = byteArrayOf(0x11, 0x22, 0x33, 0x44)
        val wav = WavFixtures.riff(
            "JUNK" to ByteArray(5),
            "fmt " to WavFixtures.fmtChunk(1, 2, 48_000, 16),
            "LIST" to "INFOISFT\u0000".toByteArray(Charsets.ISO_8859_1),
            "data" to payload,
        )
        val demuxer = checkNotNull(WavContainer.open(MemorySource(wav)))
        val format = demuxer.info.format as PcmStreamFormat

        assertEquals(2, format.channelCount)
        assertEquals(48_000, format.sampleRate)
        assertEquals(payload.size.toLong(), demuxer.info.dataLengthBytes)
        assertArrayEquals(payload, readAll(demuxer, 64))
    }

    @Test
    fun `EXTENSIBLE 容器按子格式识别 32 位与 64 位浮点`() {
        val payload32 = ByteArray(16) { 0x40 }
        val wav32 = WavFixtures.riff(
            "fmt " to WavFixtures.fmtChunk(
                WavFixtures.WAVE_FORMAT_EXTENSIBLE,
                2,
                96_000,
                32,
                WavFixtures.FLOAT_SUB_FORMAT,
            ),
            "data" to payload32,
        )
        val demuxer32 = checkNotNull(WavContainer.open(MemorySource(wav32)))
        val format32 = demuxer32.info.format as PcmStreamFormat
        assertEquals(PcmSampleFormat.Float32, format32.sampleFormat)
        assertEquals(2, format32.channelCount)
        assertEquals(96_000, format32.sampleRate)
        // 两帧 @96kHz ≈ 20.8μs
        assertEquals(20L, demuxer32.info.durationUs)
        assertArrayEquals(payload32, readAll(demuxer32, 64))

        val wav64 = WavFixtures.riff(
            "fmt " to WavFixtures.fmtChunk(
                WavFixtures.WAVE_FORMAT_EXTENSIBLE,
                1,
                48_000,
                64,
                WavFixtures.FLOAT_SUB_FORMAT,
            ),
            "data" to ByteArray(16),
        )
        val format64 = checkNotNull(WavContainer.open(MemorySource(wav64))).info.format as PcmStreamFormat
        assertEquals(PcmSampleFormat.Float64, format64.sampleFormat)
        assertEquals(8, format64.frameSize)
    }

    @Test
    fun `压缩变体不接管且保留数据源`() {
        val alaw = WavFixtures.riff(
            "fmt " to WavFixtures.fmtChunk(6, 1, 8_000, 8),
            "data" to ByteArray(16),
        )
        val source = MemorySource(alaw)

        assertNull(WavContainer.open(source))
        assertFalse(source.closed)
    }

    @Test
    fun `data 长度虚高按实际剩余计且尾帧零头丢弃`() {
        val payload = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9)
        val wav = WavFixtures.riffWithDeclaredDataSize(
            WavFixtures.fmtChunk(1, 1, 44_100, 16),
            payload,
            0xFFFF_FFFFL,
        )
        val demuxer = checkNotNull(WavContainer.open(MemorySource(wav)))

        assertEquals(8L, demuxer.info.dataLengthBytes)
        assertEquals(AudioTime.samplesToDurationUs(4, 44_100), demuxer.info.durationUs)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8), readAll(demuxer, 64))
    }

    @Test
    fun `data 声明为 0 时按实际剩余字节计`() {
        val payload = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val wav = WavFixtures.riffWithDeclaredDataSize(
            WavFixtures.fmtChunk(1, 2, 44_100, 16),
            payload,
            0L,
        )
        val demuxer = checkNotNull(WavContainer.open(MemorySource(wav)))

        assertEquals(8L, demuxer.info.dataLengthBytes)
        assertArrayEquals(payload, readAll(demuxer, 64))
    }

    @Test
    fun `seek 按帧边界落点并可从新位置继续出包`() {
        val payload = ByteArray(16_000) { (it % 241).toByte() }
        val wav = WavFixtures.riff(
            "fmt " to WavFixtures.fmtChunk(1, 1, 8_000, 16),
            "data" to payload,
        )
        val demuxer = checkNotNull(WavContainer.open(MemorySource(wav)))
        val dataStart = demuxer.info.dataStartOffset
        val packet = PacketBuffer(ByteBuffer.allocateDirect(1_000))

        val exact = demuxer.seek(500_000L)
        assertEquals(500_000L, exact.timeUs)
        assertEquals(dataStart + 8_000L, exact.byteOffset)
        assertTrue(exact.exact)

        val unaligned = demuxer.seek(1L)
        assertEquals(125L, unaligned.timeUs)
        assertEquals(dataStart + 2L, unaligned.byteOffset)
        assertFalse(unaligned.exact)

        val negative = demuxer.seek(-10L)
        assertEquals(0L, negative.timeUs)
        assertEquals(dataStart, negative.byteOffset)
        assertTrue(negative.exact)

        val end = demuxer.seek(2_000_000L)
        assertEquals(1_000_000L, end.timeUs)
        assertEquals(dataStart + 16_000L, end.byteOffset)
        assertEquals(DemuxRead.EndOfStream, demuxer.read(packet))

        demuxer.seek(500_000L)
        assertEquals(DemuxRead.Packet, demuxer.read(packet))
        assertEquals(500_000L, packet.timeUs)
        val first = ByteArray(packet.payload.remaining())
        packet.payload.get(first)
        assertArrayEquals(payload.copyOfRange(8_000, 8_000 + first.size), first)
    }

    @Test
    fun `短读数据源仍完整交付容器头与载荷`() {
        val payload = ByteArray(4_098) { (it % 199).toByte() }
        val wav = WavFixtures.riff(
            "fmt " to WavFixtures.fmtChunk(1, 2, 44_100, 24),
            "data" to payload,
        )
        val demuxer = checkNotNull(WavContainer.open(MemorySource(wav, maxRead = 3)))

        assertArrayEquals(payload, readAll(demuxer, 1_024))
    }

    @Test
    fun `包缓冲容量不足一帧时拒绝读取`() {
        val wav = WavFixtures.riff(
            "fmt " to WavFixtures.fmtChunk(1, 2, 44_100, 24),
            "data" to ByteArray(24),
        )
        val demuxer = checkNotNull(WavContainer.open(MemorySource(wav)))
        val tooSmall = PacketBuffer(ByteBuffer.allocateDirect(5))

        assertThrows(IllegalArgumentException::class.java) { demuxer.read(tooSmall) }
    }

    @Test
    fun `结构损坏的 WAV 抛出明确容器异常`() {
        val payload = byteArrayOf(1, 2, 3, 4)
        val dataBeforeFmt = WavFixtures.riff(
            "data" to payload,
            "fmt " to WavFixtures.fmtChunk(1, 1, 8_000, 16),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            WavContainer.open(MemorySource(dataBeforeFmt))
        }

        val shortFmt = WavFixtures.riffWithBody(
            "WAVE".toByteArray(Charsets.ISO_8859_1) +
                "fmt ".toByteArray(Charsets.ISO_8859_1) +
                WavFixtures.le32(10) +
                ByteArray(10),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            WavContainer.open(MemorySource(shortFmt))
        }

        val truncatedChunk = WavFixtures.riffWithBody(
            "WAVE".toByteArray(Charsets.ISO_8859_1) +
                "fmt ".toByteArray(Charsets.ISO_8859_1),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            WavContainer.open(MemorySource(truncatedChunk))
        }

        val fmtOverruns = WavFixtures.riffWithBody(
            "WAVE".toByteArray(Charsets.ISO_8859_1) +
                "fmt ".toByteArray(Charsets.ISO_8859_1) +
                WavFixtures.le32(40) +
                WavFixtures.fmtChunk(1, 1, 8_000, 16),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            WavContainer.open(MemorySource(fmtOverruns))
        }

        val noDataChunk = WavFixtures.riff(
            "fmt " to WavFixtures.fmtChunk(1, 1, 8_000, 16),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            WavContainer.open(MemorySource(noDataChunk))
        }
    }

    @Test
    fun `非 WAV 或过短输入返回 null`() {
        assertNull(WavContainer.open(MemorySource(ByteArray(4))))
        assertNull(WavContainer.open(MemorySource(ByteArray(12))))
        assertNull(WavContainer.open(MemorySource(ByteArray(64) { 0x55 })))
    }

    private fun readAll(
        demuxer: AudioDemuxer,
        capacity: Int,
    ): ByteArray {
        val packet = PacketBuffer(ByteBuffer.allocateDirect(capacity))
        val out = ByteArrayOutputStream()
        while (true) {
            if (demuxer.read(packet) == DemuxRead.EndOfStream) break
            val bytes = ByteArray(packet.payload.remaining())
            packet.payload.get(bytes)
            out.write(bytes)
        }
        return out.toByteArray()
    }
}
