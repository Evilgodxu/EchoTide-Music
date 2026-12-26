package com.yichao.evilgodxu.core.audio.pipeline

import com.yichao.evilgodxu.core.audio.codec.PcmEncoding
import com.yichao.evilgodxu.core.audio.engine.PcmOutputSink
import com.yichao.evilgodxu.core.audio.pcm.PcmSampleEncoding
import com.yichao.evilgodxu.core.audio.resample.PcmSampleResampler
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 共享输出采样率对齐装饰器：直通条件、重采样接线、部分接纳、冲刷与收尾排空 */
class SharedResamplingSinkTest {

    private val inner = FakeInner()
    private val created = mutableListOf<CreatedResampler>()
    private val resamplingEvents = mutableListOf<Boolean>()
    private var target: Int? = 48_000
    private var enabled = true
    private var nextResampler: (Int, Int, Int, Int) -> FakeResampler = { _, _, channels, encoding ->
        FakeResampler(channels, inputFrameBytes(channels, encoding))
    }
    private var throwOnCreate = false

    private val sink = SharedResamplingSink(
        inner = inner,
        targetSampleRate = { target },
        enabled = { enabled },
        resamplerFactory = { inputRate, outputRate, channels, encoding ->
            if (throwOnCreate) throw IllegalStateException("建不起来")
            nextResampler(inputRate, outputRate, channels, encoding).also {
                created += CreatedResampler(inputRate, outputRate, channels, encoding, it)
            }
        },
        onResamplingChanged = { active -> resamplingEvents += active },
    )

    @Test
    fun `目标率等于源率时原样透传`() {
        sink.configure(48_000, 2, PcmEncoding.INT16)

        assertEquals(Triple(48_000, 2, PcmEncoding.INT16), inner.activeSpec)
        assertTrue("相同采样率不得建重采样器", created.isEmpty())

        val source = int16Pcm(0x4000, -0x4000, 0x2000, -0x2000)
        val expected = ByteArray(source.remaining()).also { source.duplicate().get(it) }
        assertEquals(8, sink.write(source, 0.5f))
        assertEquals(8, inner.writes.sumOf { it.size })
        assertEquals(expected.toList(), inner.joined().toList())
        assertEquals(0.5f, inner.lastGain)
        assertFalse(sink.hasPendingData())

        sink.markEndOfStream()
        assertEquals(1, inner.eosCount)
    }

    @Test
    fun `读不到目标率时直通`() {
        target = null
        sink.configure(44_100, 2, PcmEncoding.INT24)

        assertEquals(Triple(44_100, 2, PcmEncoding.INT24), inner.activeSpec)
        assertTrue(created.isEmpty())
    }

    @Test
    fun `开关关闭时直通`() {
        enabled = false
        sink.configure(44_100, 2, PcmEncoding.INT16)

        assertEquals(Triple(44_100, 2, PcmEncoding.INT16), inner.activeSpec)
        assertTrue(created.isEmpty())
    }

    @Test
    fun `目标率比例表过大时直通`() {
        target = 191_999
        sink.configure(44_100, 2, PcmEncoding.INT16)

        assertEquals(Triple(44_100, 2, PcmEncoding.INT16), inner.activeSpec)
        assertTrue(created.isEmpty())
    }

    @Test
    fun `采样率不同时按目标率建浮点轨并保持源位深进核`() {
        sink.configure(44_100, 2, PcmEncoding.INT24)

        assertEquals(Triple(48_000, 2, PcmEncoding.FLOAT), inner.activeSpec)
        val resampler = created.single()
        assertEquals(44_100, resampler.inputRate)
        assertEquals(48_000, resampler.outputRate)
        assertEquals(2, resampler.channels)
        assertEquals(PcmSampleEncoding.PCM_24BIT, resampler.encoding)
        assertEquals(1, resampler.resampler.resetCount)

        val source = ByteBuffer.allocateDirect(4 * 6).order(ByteOrder.LITTLE_ENDIAN).also {
            repeat(24) { index -> it.put(if (index % 2 == 0) 0x10 else 0xF0.toByte()) }
            it.flip()
        }
        assertEquals(24, sink.write(source, 0.5f))
        assertEquals(0, source.remaining())
        assertEquals(listOf(4), resampler.resampler.processedFrames)
        assertEquals(0.5f, inner.lastGain)
        assertEquals(FLOAT_OUTPUT_4_FRAMES.toList(), floatsOf(inner.joined()).toList())
    }

    @Test
    fun `部分接纳按比例推进源缓冲余量续写且不重复重采样`() {
        sink.configure(44_100, 2, PcmEncoding.INT16)
        val resampler = created.single().resampler
        inner.acceptLimit = 8
        val source = int16Pcm(0x1000, 0x2000, 0x3000, 0x4000, 0x5000, 0x6000, 0x7000, 0x7800)

        val first = sink.write(source, 1f)
        assertEquals("4 帧源里先放行 2 帧输出", 4, first)
        assertEquals(12, source.remaining())
        assertEquals(listOf(4), resampler.processedFrames)
        assertEquals(8, inner.writes.sumOf { it.size })

        inner.acceptLimit = Int.MAX_VALUE
        val second = sink.write(source, 1f)
        assertEquals(12, second)
        assertEquals(0, source.remaining())
        assertEquals("余量续写不得再次重采样", listOf(4), resampler.processedFrames)
        assertEquals(32, inner.writes.sumOf { it.size })
    }

    @Test
    fun `写不进时源缓冲保留重试从余量续写`() {
        sink.configure(44_100, 2, PcmEncoding.INT16)
        val resampler = created.single().resampler
        inner.acceptLimit = 0
        val source = fourFramesInt16()

        assertEquals(0, sink.write(source, 1f))
        assertEquals(16, source.remaining())
        assertTrue(sink.hasPendingData())
        assertEquals(listOf(4), resampler.processedFrames)

        inner.acceptLimit = Int.MAX_VALUE
        assertEquals(16, sink.write(source, 1f))
        assertEquals(0, source.remaining())
        assertEquals(listOf(4), resampler.processedFrames)
        assertEquals(FLOAT_OUTPUT_4_FRAMES.toList(), floatsOf(inner.joined()).toList())
    }

    @Test
    fun `冲刷复位重采样器并丢掉未送出的余量`() {
        sink.configure(44_100, 2, PcmEncoding.INT16)
        val resampler = created.single().resampler
        inner.acceptLimit = 8
        val first = fourFramesInt16()
        assertEquals(4, sink.write(first, 1f))
        assertTrue(sink.hasPendingData())

        sink.flush()
        assertEquals(1, inner.flushCount)
        assertEquals("冲刷清历史与相位", 2, resampler.resetCount)
        assertFalse(sink.hasPendingData())
        assertEquals(8, inner.writes.sumOf { it.size })

        inner.acceptLimit = Int.MAX_VALUE
        val second = fourFramesInt16()
        assertEquals(16, sink.write(second, 1f))
        assertEquals(0, second.remaining())
        assertEquals(listOf(4, 4), resampler.processedFrames)
        assertEquals(8 + 32, inner.writes.sumOf { it.size })
    }

    @Test
    fun `曲末先排空余量与重采样尾巴再标记结束`() {
        sink.configure(44_100, 2, PcmEncoding.INT16)
        val resampler = created.single().resampler
        resampler.drainFrames = 2
        assertEquals(16, sink.write(fourFramesInt16(), 1f))

        inner.acceptLimit = 4
        sink.markEndOfStream()
        assertEquals("尾巴未送完不得标记结束", 0, inner.eosCount)
        assertTrue(sink.hasPendingData())

        inner.acceptLimit = Int.MAX_VALUE
        sink.markEndOfStream()
        assertEquals(1, inner.eosCount)
        assertEquals(1, resampler.drainCount)
        val tailFloats = floatsOf(inner.joined()).drop(8)
        assertEquals(listOf(0.75f, -0.75f, 0.75f, -0.75f), tailFloats)
        assertFalse(sink.hasPendingData())
    }

    @Test
    fun `bufferedFrames 折算回源采样率帧`() {
        sink.configure(44_100, 2, PcmEncoding.INT16)
        inner.bufferedFramesValue = 4_800
        assertEquals(4_410L, sink.bufferedFrames())

        inner.acceptLimit = 0
        sink.write(fourFramesInt16(), 1f)
        assertEquals("未送出的 4 帧目标输出也计入再折算", 4_413L, sink.bufferedFrames())
    }

    @Test
    fun `直通时 bufferedFrames 与位置原样转发`() {
        sink.configure(48_000, 2, PcmEncoding.INT16)
        inner.bufferedFramesValue = 960
        inner.positionUsValue = 12_345L

        assertEquals(960L, sink.bufferedFrames())
        assertEquals(12_345L, sink.positionUs())
    }

    @Test
    fun `重采样器建立失败时退回源规格直通`() {
        throwOnCreate = true
        sink.configure(44_100, 2, PcmEncoding.INT16)

        assertEquals(Triple(44_100, 2, PcmEncoding.INT16), inner.activeSpec)
        val source = int16Pcm(0x1000, 0x2000)
        assertEquals(4, sink.write(source, 1f))
        assertEquals(4, inner.writes.sumOf { it.size })
    }

    @Test
    fun `目标采样率建轨失败时退回源规格直通`() {
        inner.failRates += 48_000
        sink.configure(44_100, 2, PcmEncoding.INT16)

        assertEquals(Triple(44_100, 2, PcmEncoding.INT16), inner.activeSpec)
        assertEquals(1, created.single().resampler.closeCount)
        val source = int16Pcm(0x1000, 0x2000)
        assertEquals(4, sink.write(source, 1f))
        assertEquals(4, inner.writes.sumOf { it.size })
    }

    @Test
    fun `同参数重配复用重采样器并清空历史`() {
        sink.configure(44_100, 2, PcmEncoding.INT16)
        val resampler = created.single().resampler

        sink.configure(44_100, 2, PcmEncoding.INT16)

        assertEquals("同参数只建一次", 1, created.size)
        assertEquals(2, resampler.resetCount)
        assertEquals(0, resampler.closeCount)

        sink.configure(48_000, 2, PcmEncoding.INT16)
        assertEquals(1, resampler.closeCount)
        assertEquals(Triple(48_000, 2, PcmEncoding.INT16), inner.activeSpec)
    }

    @Test
    fun `播放控制与位置查询透传给内层`() {
        sink.configure(44_100, 2, PcmEncoding.INT16)
        inner.positionUsValue = 777L
        inner.fadeOutResult = 120

        sink.play()
        sink.pause()
        assertEquals(120, sink.beginFadeOut(120))
        sink.armFadeIn(200)
        sink.clearFade()
        assertEquals(listOf(200), inner.fadeInValues)
        assertEquals(777L, sink.positionUs())
        assertEquals(1, inner.playCount)
        assertEquals(1, inner.pauseCount)
        assertEquals(1, inner.clearFadeCount)

        sink.close()
        assertEquals(1, inner.closeCount)
        assertEquals(1, created.single().resampler.closeCount)
    }

    @Test
    fun `重采样接管只在状态切换时通报`() {
        sink.configure(44_100, 2, PcmEncoding.INT16)
        assertEquals(listOf(true), resamplingEvents)

        sink.configure(44_100, 2, PcmEncoding.INT16)
        assertEquals("同路径重配不重复通报", listOf(true), resamplingEvents)

        sink.configure(48_000, 2, PcmEncoding.INT16)
        assertEquals(listOf(true, false), resamplingEvents)

        target = null
        sink.configure(44_100, 2, PcmEncoding.INT16)
        assertEquals("直通之间切换不重复通报", listOf(true, false), resamplingEvents)

        target = 48_000
        sink.configure(44_100, 2, PcmEncoding.INT16)
        assertEquals(listOf(true, false, true), resamplingEvents)

        sink.close()
        assertEquals("关闭后回落直通", listOf(true, false, true, false), resamplingEvents)
    }

    @Test
    fun `回退直通不通报接管`() {
        throwOnCreate = true
        sink.configure(44_100, 2, PcmEncoding.INT16)
        assertTrue(resamplingEvents.isEmpty())

        throwOnCreate = false
        inner.failRates += 48_000
        sink.configure(44_100, 2, PcmEncoding.INT16)
        assertTrue(resamplingEvents.isEmpty())
    }

    private data class CreatedResampler(
        val inputRate: Int,
        val outputRate: Int,
        val channels: Int,
        val encoding: Int,
        val resampler: FakeResampler,
    )

    /** 与输入帧 1:1 的假重采样器：输出固定浮点图案，便于断言接线与记账 */
    private class FakeResampler(
        private val channels: Int,
        private val inputFrameBytes: Int,
    ) : PcmSampleResampler {
        var resetCount = 0
        var closeCount = 0
        var drainCount = 0
        var drainFrames = 0
        val processedFrames = mutableListOf<Int>()

        override fun process(input: ByteBuffer): ByteBuffer {
            val frames = input.remaining() / inputFrameBytes
            input.position(input.limit())
            processedFrames += frames
            return doubleBuffer(frames) { frame, channel ->
                FLOAT_OUTPUT_4_FRAMES[(frame * channels + channel) % FLOAT_OUTPUT_4_FRAMES.size].toDouble()
            }
        }

        override fun drain(): ByteBuffer {
            drainCount++
            return doubleBuffer(drainFrames) { _, channel -> if (channel == 0) 0.75 else -0.75 }
        }

        override fun reset() {
            resetCount++
        }

        override fun close() {
            closeCount++
        }

        private fun doubleBuffer(frames: Int, value: (Int, Int) -> Double): ByteBuffer {
            val buffer = ByteBuffer.allocateDirect(frames * channels * 8).order(ByteOrder.LITTLE_ENDIAN)
            for (frame in 0 until frames) {
                for (channel in 0 until channels) buffer.putDouble(value(frame, channel))
            }
            buffer.flip()
            return buffer
        }
    }

    private class FakeInner : PcmOutputSink {
        val configures = mutableListOf<Triple<Int, Int, PcmEncoding>>()
        var activeSpec: Triple<Int, Int, PcmEncoding>? = null
        val failRates = mutableSetOf<Int>()
        var acceptLimit = Int.MAX_VALUE
        var bufferedFramesValue = 0L
        var positionUsValue = 0L
        var eosCount = 0
        var flushCount = 0
        var playCount = 0
        var pauseCount = 0
        var fadeOutResult = 0
        var clearFadeCount = 0
        var closeCount = 0
        var lastGain: Float? = null
        var pendingValue = false
        val fadeInValues = mutableListOf<Int>()
        val writes = mutableListOf<ByteArray>()

        override fun configure(sampleRate: Int, channelCount: Int, encoding: PcmEncoding) {
            configures += Triple(sampleRate, channelCount, encoding)
            if (sampleRate in failRates) throw IllegalStateException("目标率建轨失败")
            activeSpec = Triple(sampleRate, channelCount, encoding)
        }

        override fun write(pcm: ByteBuffer, gain: Float): Int {
            lastGain = gain
            val count = minOf(pcm.remaining(), acceptLimit)
            if (count <= 0) return 0
            val bytes = ByteArray(count)
            pcm.get(bytes)
            writes += bytes
            return count
        }

        override fun play() {
            playCount++
        }

        override fun pause() {
            pauseCount++
        }

        override fun flush() {
            flushCount++
        }

        override fun beginFadeOut(durationMs: Int): Int = fadeOutResult

        override fun armFadeIn(durationMs: Int) {
            fadeInValues += durationMs
        }

        override fun clearFade() {
            clearFadeCount++
        }

        override fun positionUs(): Long = positionUsValue

        override fun bufferedFrames(): Long = bufferedFramesValue

        override fun markEndOfStream() {
            eosCount++
        }

        override fun hasPendingData(): Boolean = pendingValue

        override fun close() {
            closeCount++
        }

        fun joined(): ByteArray {
            val out = ByteArray(writes.sumOf { it.size })
            var offset = 0
            for (chunk in writes) {
                chunk.copyInto(out, offset)
                offset += chunk.size
            }
            return out
        }
    }

    private companion object {
        /** 假重采样器 4 帧双声道输出图案 */
        val FLOAT_OUTPUT_4_FRAMES = floatArrayOf(0.25f, -0.5f, 0.25f, -0.5f, 0.25f, -0.5f, 0.25f, -0.5f)

        fun inputFrameBytes(channels: Int, encoding: Int): Int = when (encoding) {
            PcmSampleEncoding.PCM_16BIT -> 2 * channels
            PcmSampleEncoding.PCM_24BIT -> 3 * channels
            PcmSampleEncoding.PCM_32BIT, PcmSampleEncoding.PCM_FLOAT -> 4 * channels
            else -> error("不支持的编码：$encoding")
        }

        /** 4 帧双声道 16 位 PCM（16 字节） */
        fun fourFramesInt16(): ByteBuffer = int16Pcm(
            0x1000, -0x1000, 0x2000, -0x2000, 0x3000, -0x3000, 0x4000, -0x4000,
        )

        fun int16Pcm(vararg values: Int): ByteBuffer {
            val buffer = ByteBuffer.allocateDirect(values.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (value in values) buffer.putShort(value.toShort())
            buffer.flip()
            return buffer
        }

        fun floatsOf(bytes: ByteArray): List<Float> {
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            return List(buffer.remaining()) { buffer.get() }
        }
    }
}