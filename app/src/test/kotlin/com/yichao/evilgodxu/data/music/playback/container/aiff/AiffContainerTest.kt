package com.yichao.evilgodxu.data.music.playback.container.aiff

import com.yichao.evilgodxu.data.music.playback.container.AiffCompression
import com.yichao.evilgodxu.data.music.playback.container.AiffCompressedStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.AiffFixtures
import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.MemorySource
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.PcmSampleFormat
import com.yichao.evilgodxu.data.music.playback.container.PcmStreamFormat
import com.yichao.evilgodxu.data.music.playback.container.packetCapacityOf
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class AiffContainerTest {

    @Test
    fun `AIFF 的 PCM16 单声道按包缓冲容量整帧切块并给出连续时间戳`() {
        val payload = ByteArray(16_000) { (it % 251).toByte() }
        val bytes = AiffFixtures.aiff(
            AiffFixtures.commChunk(channels = 1, sampleFrames = 8_000, sampleRate = 8_000, bitsPerSample = 16),
            AiffFixtures.ssndChunk(payload),
        )
        val source = MemorySource(bytes)
        val demuxer = checkNotNull(AiffContainer.open(source))
        val format = demuxer.info.format as PcmStreamFormat

        assertEquals(PcmSampleFormat.Signed16, format.sampleFormat)
        assertTrue(format.bigEndian)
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
    fun `采样率按 80 位扩展精度读取`() {
        listOf(8_000, 44_100, 48_000, 96_000, 192_000, 768_000).forEach { rate ->
            val bytes = AiffFixtures.aiff(
                AiffFixtures.commChunk(channels = 2, sampleFrames = 1, sampleRate = rate, bitsPerSample = 24),
                AiffFixtures.ssndChunk(ByteArray(6)),
            )
            val format = checkNotNull(AiffContainer.open(MemorySource(bytes))).info.format as PcmStreamFormat
            assertEquals("采样率 $rate", rate, format.sampleRate)
            assertEquals(PcmSampleFormat.Signed24, format.sampleFormat)
        }
    }

    @Test
    fun `AIFF-C 各压缩类型映射到对应样本格式与字节序`() {
        val sowt = aifcFormat(compression = "sowt", bits = 16)
        assertEquals(PcmSampleFormat.Signed16, sowt.sampleFormat)
        assertFalse(sowt.bigEndian)

        val none = aifcFormat(compression = "NONE", bits = 24)
        assertEquals(PcmSampleFormat.Signed24, none.sampleFormat)
        assertTrue(none.bigEndian)

        val twos = aifcFormat(compression = "twos", bits = 32)
        assertEquals(PcmSampleFormat.Signed32, twos.sampleFormat)
        assertTrue(twos.bigEndian)

        val float32 = aifcFormat(compression = "fl32", bits = 32)
        assertEquals(PcmSampleFormat.Float32, float32.sampleFormat)
        assertTrue(float32.bigEndian)

        val float64 = aifcFormat(compression = "FL64", bits = 64)
        assertEquals(PcmSampleFormat.Float64, float64.sampleFormat)
        assertTrue(float64.bigEndian)

        val in24 = aifcFormat(compression = "in24", bits = 24)
        assertEquals(PcmSampleFormat.Signed24, in24.sampleFormat)
    }

    @Test
    fun `AIFF 的 8 位样本为有符号整型`() {
        val bytes = AiffFixtures.aiff(
            AiffFixtures.commChunk(channels = 1, sampleFrames = 4, bitsPerSample = 8),
            AiffFixtures.ssndChunk(ByteArray(4)),
        )
        val format = checkNotNull(AiffContainer.open(MemorySource(bytes))).info.format as PcmStreamFormat
        assertEquals(PcmSampleFormat.Signed8, format.sampleFormat)
        assertTrue(format.bigEndian)
    }

    @Test
    fun `未知块与奇数块按偶数字节对齐跳过，SSND 偏移跳过头部空白`() {
        val audio = byteArrayOf(0x11, 0x22, 0x33, 0x44)
        val bytes = AiffFixtures.aiff(
            AiffFixtures.chunk("JUNK", ByteArray(5)),
            AiffFixtures.textChunk("NAME", "odd"),
            AiffFixtures.commChunk(channels = 2, sampleFrames = 1, sampleRate = 48_000, bitsPerSample = 16),
            AiffFixtures.ssndChunk(audio, offset = 4),
            AiffFixtures.chunk("ID3 ", ByteArray(5)),
        )
        val demuxer = checkNotNull(AiffContainer.open(MemorySource(bytes)))
        val format = demuxer.info.format as PcmStreamFormat
        assertEquals(2, format.channelCount)
        assertArrayEquals(audio, readAll(demuxer, 64))
    }

    @Test
    fun `声明帧数大于实际时截断，为 0 时按实际长度`() {
        val audio = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val overDeclared = AiffFixtures.aiff(
            AiffFixtures.commChunk(channels = 1, sampleFrames = 100, bitsPerSample = 16),
            AiffFixtures.ssndChunk(audio),
        )
        val demuxer = checkNotNull(AiffContainer.open(MemorySource(overDeclared)))
        assertEquals(8L, demuxer.info.dataLengthBytes)
        assertEquals(83L, demuxer.info.durationUs)

        val zeroDeclared = AiffFixtures.aiff(
            AiffFixtures.commChunk(channels = 1, sampleFrames = 0, bitsPerSample = 16),
            AiffFixtures.ssndChunk(audio),
        )
        assertEquals(8L, checkNotNull(AiffContainer.open(MemorySource(zeroDeclared))).info.dataLengthBytes)
    }

    @Test
    fun `不支持的压缩类型不接管且保留数据源`() {
        val bytes = AiffFixtures.aifc(
            AiffFixtures.commChunk(channels = 1, sampleFrames = 16, bitsPerSample = 16, compression = "QDM2"),
            AiffFixtures.ssndChunk(ByteArray(32)),
        )
        val source = MemorySource(bytes)
        assertNull(AiffContainer.open(source))
        assertFalse(source.closed)
    }

    @Test
    fun `AIFF-C 的 ulaw 与 alaw 按帧交付码流`() {
        val ulawAudio = ByteArray(20) { (it * 13 + 7).toByte() }
        val ulawBytes = AiffFixtures.aifc(
            AiffFixtures.commChunk(channels = 2, sampleFrames = 10, bitsPerSample = 8, compression = "ulaw"),
            AiffFixtures.ssndChunk(ulawAudio),
        )
        val ulawDemuxer = checkNotNull(AiffContainer.open(MemorySource(ulawBytes)))
        val ulawFormat = ulawDemuxer.info.format as AiffCompressedStreamFormat
        assertEquals(AiffCompression.Ulaw, ulawFormat.compression)
        assertEquals(20L, ulawDemuxer.info.dataLengthBytes)
        assertEquals(208L, ulawDemuxer.info.durationUs)
        assertArrayEquals(ulawAudio, readAll(ulawDemuxer, 6))

        val alawAudio = ByteArray(8) { (it * 29 + 3).toByte() }
        val alawBytes = AiffFixtures.aifc(
            AiffFixtures.commChunk(channels = 1, sampleFrames = 8, bitsPerSample = 8, compression = "alaw"),
            AiffFixtures.ssndChunk(alawAudio),
        )
        val alawDemuxer = checkNotNull(AiffContainer.open(MemorySource(alawBytes)))
        assertEquals(AiffCompression.Alaw, (alawDemuxer.info.format as AiffCompressedStreamFormat).compression)
        assertArrayEquals(alawAudio, readAll(alawDemuxer, 64))
    }

    @Test
    fun `AIFF-C 的 ima4 按 64 帧整包交付并支持定位到包起点`() {
        // 立体声每包 68 字节：声道交错排列，每声道 34 字节
        val packets = ByteArray(68 * 2) { ((it * 11 + 5) and 0xFF).toByte() }
        val bytes = AiffFixtures.aifc(
            AiffFixtures.commChunk(channels = 2, sampleFrames = 70, bitsPerSample = 16, compression = "ima4"),
            AiffFixtures.ssndChunk(packets),
        )
        val demuxer = checkNotNull(AiffContainer.open(MemorySource(bytes)))
        val format = demuxer.info.format as AiffCompressedStreamFormat
        assertEquals(AiffCompression.Ima4, format.compression)
        assertEquals(68, packetCapacityOf(format))
        assertEquals(70L * 1_000_000L / 48_000L, demuxer.info.durationUs)
        assertEquals(128 - 70, demuxer.info.encoderPaddingSamples)

        val packetBuffer = PacketBuffer(ByteBuffer.allocateDirect(packetCapacityOf(format)))
        assertEquals(DemuxRead.Packet, demuxer.read(packetBuffer))
        assertEquals(0L, packetBuffer.timeUs)
        assertEquals(64L * 1_000_000L / 48_000L, packetBuffer.durationUs)
        assertArrayEquals(packets.copyOfRange(0, 68), drainPayload(packetBuffer))
        assertEquals(DemuxRead.Packet, demuxer.read(packetBuffer))
        assertEquals(64L * 1_000_000L / 48_000L, packetBuffer.timeUs)
        assertEquals(6L * 1_000_000L / 48_000L, packetBuffer.durationUs)
        assertArrayEquals(packets.copyOfRange(68, 136), drainPayload(packetBuffer))
        assertEquals(DemuxRead.EndOfStream, demuxer.read(packetBuffer))

        val target = demuxer.seek(64L * 1_000_000L / 48_000L)
        assertEquals(68L, target.byteOffset - demuxer.info.dataStartOffset)
        assertTrue(target.exact)
        assertEquals(DemuxRead.Packet, demuxer.read(packetBuffer))
        assertEquals(64L * 1_000_000L / 48_000L, packetBuffer.timeUs)

        val end = demuxer.seek(Long.MAX_VALUE)
        assertEquals(demuxer.info.dataStartOffset + 136, end.byteOffset)
        assertEquals(DemuxRead.EndOfStream, demuxer.read(packetBuffer))
    }

    @Test
    fun `结构损坏的 AIFF 抛出明确容器异常`() {
        val ssndBeforeComm = AiffFixtures.aiff(
            AiffFixtures.ssndChunk(ByteArray(16)),
            AiffFixtures.commChunk(channels = 1, sampleFrames = 8, bitsPerSample = 16),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            AiffContainer.open(MemorySource(ssndBeforeComm))
        }

        val noSsnd = AiffFixtures.aiff(
            AiffFixtures.commChunk(channels = 1, sampleFrames = 8, bitsPerSample = 16),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            AiffContainer.open(MemorySource(noSsnd))
        }

        val shortComm = AiffFixtures.aiff(
            AiffFixtures.chunk("COMM", ByteArray(10)),
            AiffFixtures.ssndChunk(ByteArray(16)),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            AiffContainer.open(MemorySource(shortComm))
        }

        val zeroRate = AiffFixtures.aiff(
            AiffFixtures.chunk(
                "COMM",
                byteArrayOf(0, 1, 0, 0, 0, 1, 0, 16) + ByteArray(10),
            ),
            AiffFixtures.ssndChunk(ByteArray(2)),
        )
        assertThrows(DemuxException.MalformedContainer::class.java) {
            AiffContainer.open(MemorySource(zeroRate))
        }
    }

    @Test
    fun `数据源短读仍可完整交付`() {
        val payload = ByteArray(2_000) { (it % 239).toByte() }
        val bytes = AiffFixtures.aiff(
            AiffFixtures.commChunk(channels = 2, sampleFrames = 500, bitsPerSample = 16),
            AiffFixtures.ssndChunk(payload),
        )
        val demuxer = checkNotNull(AiffContainer.open(MemorySource(bytes, maxRead = 3)))
        assertArrayEquals(payload, readAll(demuxer, 512))
    }

    @Test
    fun `非 AIFF 或过短输入返回 null`() {
        val wav = "RIFF\u0000\u0000\u0000\u0000WAVEfmt ".toByteArray(Charsets.ISO_8859_1)
        val wavSource = MemorySource(wav)
        assertNull(AiffContainer.open(wavSource))
        assertFalse(wavSource.closed)

        assertNull(AiffContainer.open(MemorySource(ByteArray(4))))
        assertNull(AiffContainer.open(MemorySource("FORM\u0000\u0000\u0000\u0000WAVE".toByteArray())))
    }

    private fun aifcFormat(compression: String, bits: Int): PcmStreamFormat {
        val bytes = AiffFixtures.aifc(
            AiffFixtures.commChunk(
                channels = 1,
                sampleFrames = 1,
                sampleRate = 48_000,
                bitsPerSample = bits,
                compression = compression,
            ),
            AiffFixtures.ssndChunk(ByteArray(bits / 8)),
        )
        return checkNotNull(AiffContainer.open(MemorySource(bytes))).info.format as PcmStreamFormat
    }

    private fun drainPayload(buffer: PacketBuffer): ByteArray {
        val out = ByteArray(buffer.payload.remaining())
        buffer.payload.get(out)
        return out
    }

    private fun readAll(demuxer: AudioDemuxer, capacity: Int): ByteArray {
        val packet = PacketBuffer(ByteBuffer.allocateDirect(capacity))
        val out = ByteArrayOutputStream()
        while (demuxer.read(packet) == DemuxRead.Packet) {
            val chunk = ByteArray(packet.payload.remaining())
            packet.payload.get(chunk)
            out.write(chunk)
        }
        return out.toByteArray()
    }
}