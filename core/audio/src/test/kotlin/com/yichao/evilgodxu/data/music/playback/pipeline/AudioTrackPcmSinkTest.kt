package com.yichao.evilgodxu.data.music.playback.pipeline

import com.yichao.evilgodxu.data.music.playback.audio.AudioStreamSpec
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.ByteBuffer

/** 共享输出写出端：首帧起播、部分接纳、冲刷、排空与重建 */
class AudioTrackPcmSinkTest {

    private val tracks = mutableListOf<FakeTrack>()
    private val specs = mutableListOf<AudioStreamSpec>()
    private val sink = AudioTrackPcmSink(
        opener = { spec ->
            FakeTrack(spec).also { tracks += it }
        },
        onOutputStreamChanged = { specs += it },
    )

    private fun pcm(vararg bytes: Int): ByteBuffer =
        ByteBuffer.wrap(ByteArray(bytes.size) { bytes[it].toByte() })

    private fun configureInt16(sampleRate: Int = 44_100, channels: Int = 2) {
        sink.configure(sampleRate, channels, PcmEncoding.INT16)
    }

    private fun floatsOf(bytes: ByteArray): List<Float> =
        ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN).asFloatBuffer().let { buffer ->
            List(buffer.remaining()) { buffer.get() }
        }

    @Test
    fun `播放请求后首帧被接纳才启动轨道`() {
        configureInt16()
        val track = tracks.single()
        sink.play()
        assertEquals("空轨不得先启动", 0, track.startCount)

        val accepted = sink.write(pcm(0x00, 0x40, 0x00, 0xC0), 0.5f)
        assertEquals(4, accepted)
        assertEquals(1, track.startCount)
        assertEquals(listOf(0.25f, -0.25f), floatsOf(track.joinedWrites()))
        assertEquals(PcmEncoding.FLOAT, track.spec.encoding)
    }

    @Test
    fun `关闭增益后的浮点源按统一倍率原样写出`() {
        sink.configure(48_000, 2, PcmEncoding.FLOAT)
        val track = tracks.single()
        val source = ByteBuffer.allocate(24).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            .putFloat(0.125f).putFloat(-0.75f).putFloat(0.5f)
            .putFloat(0.25f).putFloat(-0.125f).putFloat(0.875f)
            .also { it.flip() }

        assertEquals(24, sink.write(source, 1f))

        assertEquals(listOf(0.125f, -0.75f, 0.5f, 0.25f, -0.125f, 0.875f), floatsOf(track.joinedWrites()))
        assertEquals(0, source.remaining())
    }

    @Test
    fun `未请求播放时写入只入轨不启动`() {
        configureInt16(channels = 1)
        val track = tracks.single()
        sink.write(pcm(0x00, 0x40), 1f)
        assertEquals(0, track.startCount)

        sink.play()
        assertEquals(1, track.startCount)
    }

    @Test
    fun `部分接纳保留余量下次从断点续写`() {
        configureInt16(channels = 1)
        val track = tracks.single()
        // 目标轨是浮点：单声道一帧 4 字节，每次只接纳一帧
        track.maxPerWrite = 4
        val source = pcm(0x00, 0x40, 0x00, 0xC0)

        val first = sink.write(source, 0.5f)
        assertEquals(2, first)
        assertEquals(2, source.remaining())
        assertEquals(1, track.writes.size)

        val second = sink.write(source, 0.5f)
        assertEquals(2, second)
        assertEquals(0, source.remaining())
        assertEquals(listOf(0.25f, -0.25f), floatsOf(track.joinedWrites()))
    }

    @Test
    fun `写不进时源缓冲原样保留待重试`() {
        configureInt16(channels = 1)
        val track = tracks.single()
        track.maxPerWrite = 0
        sink.play()
        val source = pcm(0x00, 0x40, 0x00, 0xC0)

        val blocked = sink.write(source, 0.5f)
        assertEquals(0, blocked)
        assertEquals(4, source.remaining())
        assertEquals(0, track.startCount)
        assertTrue(sink.hasPendingData())

        track.maxPerWrite = Int.MAX_VALUE
        val accepted = sink.write(source, 0.5f)
        assertEquals(4, accepted)
        assertEquals(0, source.remaining())
        assertEquals(listOf(0.25f, -0.25f), floatsOf(track.joinedWrites()))
        assertEquals(1, track.startCount)
    }

    @Test
    fun `冲刷清掉余量并回到首帧起播`() {
        configureInt16(channels = 1)
        val track = tracks.single()
        track.maxPerWrite = 4
        sink.play()
        sink.write(pcm(0x00, 0x40, 0x00, 0xC0), 1f)
        assertTrue(sink.hasPendingData())

        sink.flush()
        assertFalse(sink.hasPendingData())
        assertEquals(1, track.pauseCount)
        assertEquals(1, track.flushCount)
        assertEquals(0L, sink.positionUs())

        track.maxPerWrite = Int.MAX_VALUE
        val accepted = sink.write(pcm(0x00, 0x40), 1f)
        assertEquals(2, accepted)
        assertEquals("冲刷后重新写入须重新起播", 2, track.startCount)
        assertEquals(listOf(0.5f), floatsOf(track.joinedWrites().copyOfRange(4, 8)))
    }

    @Test
    fun `冲刷后暂停态写不进时先恢复轨道再重试`() {
        configureInt16(channels = 1)
        val track = tracks.single()
        track.requireStartAfterFlush = true
        sink.play()
        assertEquals(2, sink.write(pcm(0x00, 0x40), 1f))
        assertEquals(1, track.startCount)

        sink.flush()
        sink.play()
        assertEquals("冲刷后的零接纳先恢复轨道再重试", 2, sink.write(pcm(0x00, 0xC0), 1f))
        assertEquals(2, track.startCount)
        assertEquals(listOf(0.5f, -0.5f), floatsOf(track.joinedWrites()))
    }

    @Test
    fun `暂停后恢复重启轨道且不重复启动`() {
        configureInt16()
        val track = tracks.single()
        sink.play()
        sink.write(pcm(0x00, 0x40, 0x00, 0xC0), 1f)
        assertEquals(1, track.startCount)

        sink.pause()
        assertEquals(1, track.pauseCount)
        sink.play()
        assertEquals(2, track.startCount)

        sink.write(pcm(0x00, 0xC0, 0x00, 0x40), 1f)
        assertEquals("已在播的轨道写入不再启动", 2, track.startCount)
    }

    @Test
    fun `收尾按已写帧数停轨并由待播判定排空`() {
        configureInt16(channels = 2)
        val track = tracks.single()
        sink.write(pcm(0x00, 0x40, 0x00, 0xC0), 1f)
        sink.write(pcm(0x00, 0x40, 0x00, 0xC0), 1f)
        track.consumedFrames = 1
        track.positionUsValue = 1_000_000L
        assertTrue(sink.hasPendingData())
        assertEquals(1_000_000L, sink.positionUs())

        sink.markEndOfStream()
        assertEquals(2L, track.eosWrittenFrames)
        track.consumedFrames = 2
        assertFalse(sink.hasPendingData())
    }

    @Test
    fun `重新配置释放旧轨并上报实际写出规格`() {
        configureInt16(sampleRate = 44_100, channels = 2)
        val old = tracks.single()
        sink.write(pcm(0x00, 0x40, 0x00, 0xC0), 1f)

        assertEquals(
            AudioStreamSpec(codec = "PCM", sampleRate = 44_100, bitWidth = 32, isFloat = true, channels = 2),
            specs.first(),
        )

        sink.configure(48_000, 1, PcmEncoding.FLOAT)
        assertEquals(1, old.releaseCount)
        val fresh = tracks.last()
        assertEquals(48_000, fresh.spec.sampleRate)
        assertEquals(PcmEncoding.FLOAT, fresh.spec.encoding)
        assertEquals(
            AudioStreamSpec(codec = "PCM", sampleRate = 48_000, bitWidth = 32, isFloat = true, channels = 1),
            specs.last(),
        )
        assertFalse("换轨不得沿用上一条余量", sink.hasPendingData())
    }

    @Test
    fun `关闭释放轨道`() {
        configureInt16()
        val track = tracks.single()
        sink.close()
        assertEquals(1, track.releaseCount)
        assertEquals(0, sink.write(pcm(0x00, 0x40), 1f))
    }

    @Test
    fun `写入失败释放轨道并抛出错误码`() {
        configureInt16(channels = 1)
        val track = tracks.single()
        track.writeError = -3
        try {
            sink.write(pcm(0x00, 0x40), 1f)
            fail("写入失败应抛出")
        } catch (expected: PcmTrackWriteException) {
            assertEquals(-3, expected.errorCode)
        }
        assertEquals(1, track.releaseCount)
    }

    @Test
    fun `淡出仅在出声后启动且冲刷清掉残余渐变`() {
        configureInt16()
        val track = tracks.single()
        sink.play()
        assertEquals("首帧出声前无可淡出内容", 0, sink.beginFadeOut(150))

        sink.write(pcm(0x00, 0x40, 0x00, 0xC0), 1f)
        track.fadeOutResult = true
        assertEquals(150, sink.beginFadeOut(150))
        assertEquals(1, track.fadeOutCalls)
        sink.armFadeIn(220)
        assertEquals(listOf(220), track.fadeInCalls)

        sink.flush()
        assertEquals("冲刷后撤掉残余缩放", 1, track.resetFadeCount)
    }

    @Test
    fun `欠载计数取当前轨道`() {
        configureInt16()
        val track = tracks.single()
        assertEquals(0, sink.underrunCount)
        track.underrunValue = 3
        assertEquals(3, sink.underrunCount)
    }

    @Test
    fun `可写回调随建轨下发并在重建与释放时撤销`() {
        var writableCount = 0
        val sink = AudioTrackPcmSink(
            opener = { spec -> FakeTrack(spec).also { tracks += it } },
            onWritable = { writableCount++ },
        )
        sink.configure(44_100, 2, PcmEncoding.INT16)
        val track = tracks.single()
        val callback = track.registeredWritable
        assertTrue("配置后应下发可写回调", callback != null)
        callback!!.invoke()
        assertEquals(1, writableCount)

        sink.configure(48_000, 2, PcmEncoding.INT16)
        assertEquals("重建轨道先撤销旧轨回调", null, track.registeredWritable)
        val rebuilt = tracks.last()
        assertTrue(rebuilt.registeredWritable != null)

        sink.close()
        assertEquals("释放时撤销回调", null, rebuilt.registeredWritable)
    }

    @Test
    fun `未提供可写回调时不向轨道注册`() {
        configureInt16()
        assertEquals(null, tracks.single().registeredWritable)
    }

    private class FakeTrack(val spec: PcmTrackSpec) : PcmTrackHandle {
        override val sampleRate: Int = spec.sampleRate
        override val channelCount: Int = spec.channelCount
        override val bufferSizeInFrames: Int = 1024
        override var consumedFrames = 0L
        var positionUsValue = 0L
        var underrunValue = 0
        var maxPerWrite = Int.MAX_VALUE
        var writeError: Int? = null
        var usable = true
        var requireStartAfterFlush = false
        private var awaitingStart = false
        var startCount = 0
        var pauseCount = 0
        var flushCount = 0
        var releaseCount = 0
        var eosWrittenFrames: Long? = null
        var registeredWritable: (() -> Unit)? = null
        var fadeOutResult = false
        var fadeOutCalls = 0
        val fadeInCalls = mutableListOf<Int>()
        var resetFadeCount = 0
        val writes = mutableListOf<ByteArray>()

        override val isUsable: Boolean get() = usable && releaseCount == 0
        override val positionUs: Long get() = positionUsValue
        override val underrunCount: Int get() = underrunValue

        override fun write(buffer: ByteBuffer): Int {
            writeError?.let { throw PcmTrackWriteException(it) }
            if (!isUsable) return -3
            if (awaitingStart) return 0
            val count = minOf(buffer.remaining(), maxPerWrite)
            if (count <= 0) return 0
            val bytes = ByteArray(count)
            buffer.get(bytes)
            writes += bytes
            return count
        }

        override fun start(): Boolean {
            if (!isUsable) return false
            awaitingStart = false
            startCount++
            return true
        }

        override fun pause() {
            pauseCount++
        }

        override fun flush() {
            flushCount++
            awaitingStart = requireStartAfterFlush
            consumedFrames = 0
            positionUsValue = 0
        }

        override fun markEndOfStream(writtenFrames: Long) {
            eosWrittenFrames = writtenFrames
        }

        override fun release() {
            releaseCount++
        }

        override fun fadeOut(durationMs: Int): Boolean {
            fadeOutCalls++
            return fadeOutResult
        }

        override fun armFadeIn(durationMs: Int) {
            fadeInCalls += durationMs
        }

        override fun resetFade() {
            resetFadeCount++
        }

        override fun setWritableCallback(callback: (() -> Unit)?) {
            registeredWritable = callback
        }

        fun joinedWrites(): ByteArray {
            val total = writes.sumOf { it.size }
            val out = ByteArray(total)
            var offset = 0
            for (chunk in writes) {
                chunk.copyInto(out, offset)
                offset += chunk.size
            }
            return out
        }
    }
}
