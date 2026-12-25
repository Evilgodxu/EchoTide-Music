package com.yichao.evilgodxu.data.music.playback.pipeline

import com.yichao.evilgodxu.data.music.playback.audio.AudioStreamSpec
import com.yichao.evilgodxu.data.music.playback.pcm.PcmConversion
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.resample.PcmSampleResampler
import com.yichao.evilgodxu.data.music.playback.usb.BitPerfectReason
import com.yichao.evilgodxu.data.music.playback.usb.BitPerfectStatus
import com.yichao.evilgodxu.data.music.playback.usb.ClockVerification
import com.yichao.evilgodxu.data.music.playback.usb.ClockVerificationMethod
import com.yichao.evilgodxu.data.music.playback.usb.UsbAudioOutputFormat
import com.yichao.evilgodxu.data.music.playback.usb.UsbAudioSyncType
import com.yichao.evilgodxu.data.music.playback.usb.UsbExclusiveSession
import com.yichao.evilgodxu.data.music.playback.usb.UsbIsoOutput
import com.yichao.evilgodxu.data.music.playback.usb.UsbIsoStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** USB 独占写出端：档位选择、增益打包、部分接纳、冲刷、重建与收尾排空 */
class UsbExclusivePcmSinkTest {

    private val streams = mutableListOf<FakeStream>()
    private val specs = mutableListOf<AudioStreamSpec>()
    private val prepared = mutableListOf<Pair<UsbAudioOutputFormat, Int>>()
    private var idleCount = 0
    private var session: UsbExclusiveSession? = FakeSession()
    private var streamFactory: () -> FakeStream? = { FakeStream() }

    private val sink = UsbExclusivePcmSink(
        session = { session },
        openStream = { _, _, _ -> streamFactory()?.also { streams += it } },
        onOutputStreamChanged = { specs += it },
    )

    private inner class FakeSession(
        private val rates: List<Int> = listOf(44_100, 48_000),
    ) : UsbExclusiveSession {
        override val formats: List<UsbAudioOutputFormat> = listOf(
            format(subslotBytes = 2, bitResolution = 16),
            format(subslotBytes = 3, bitResolution = 24),
        )
        override val fileDescriptor: Int = 7
        var clock: ClockVerification = ClockVerification.NONE
        override val clockVerification: ClockVerification
            get() = clock
        override fun declaredSampleRates(): List<Int> = rates
        override fun prepareStream(format: UsbAudioOutputFormat, sampleRate: Int): Boolean {
            prepared += format to sampleRate
            return true
        }
        override fun idle() {
            idleCount++
        }
    }

    private inner class FakeStream : UsbIsoStream {
        override val sampleRate: Int = 48_000
        override val subslotBytes: Int = 3
        override val bufferFrames: Int = 960
        override val capacityFrames: Int = 1920

        var maxFramesPerWrite = Int.MAX_VALUE
        var terminateOnWrite = false
        var framesPlayed = 0L
        var lostFrames = 0L
        var shortPackets = 0L
        var zeroPackets = 0L
        var failedUrbs = 0L
        var transportUnverified = false
        var payloadVerified = true
        var payloadConstantMs = 0L
        var lastPaused = false
        var drainCount = 0
        var flushCount = 0
        var stopCount = 0
        var closeCount = 0
        var fadeSettles = 0
        var settleSilenceMs = -1
        val events = mutableListOf<String>()
        var pausedTransitions = mutableListOf<Boolean>()
        val bytes = ByteArray(0).toMutableList()

        override fun write(pcm: ByteBuffer, frames: Int, waitBudgetMs: Int): Int {
            if (terminateOnWrite) {
                terminateOnWrite = false
                return -1
            }
            val accepted = minOf(frames, maxFramesPerWrite)
            val frameBytes = 2 * 3
            repeat(accepted * frameBytes) { bytes += pcm.get() }
            return accepted
        }

        override fun drain() {
            drainCount++
        }

        override fun flushRing() {
            flushCount++
            events += "flush"
            // 与原生实现一致：作废环内余量并清零已送出帧计数
            framesPlayed = 0L
        }

        override fun setPaused(paused: Boolean) {
            this.lastPaused = paused
            events += if (paused) "pause" else "resume"
            pausedTransitions += paused
        }

        override fun stop() {
            stopCount++
            events += "stop"
        }

        override fun fadeOutAndSettle(silenceMs: Int, timeoutMs: Int) {
            fadeSettles++
            settleSilenceMs = silenceMs
            events += "fadeSettle"
        }

        override fun stats(): UsbIsoOutput.Stats = UsbIsoOutput.Stats(
            framesPlayed = framesPlayed,
            underruns = 0,
            lostFrames = lostFrames,
            shortPackets = shortPackets,
            zeroPackets = zeroPackets,
            failedUrbs = failedUrbs,
            transportUnverified = transportUnverified,
            payloadVerified = payloadVerified,
            payloadConstantMs = payloadConstantMs,
        )

        override fun close() {
            closeCount++
            events += "close"
        }

        fun output(): ByteArray = bytes.toByteArray()
    }

    private fun format(subslotBytes: Int, bitResolution: Int): UsbAudioOutputFormat =
        UsbAudioOutputFormat(
            interfaceNumber = 1,
            altSetting = 1,
            endpointAddress = 0x01,
            maxPacketBytes = 192,
            interval = 1,
            syncType = UsbAudioSyncType.ASYNCHRONOUS,
            feedbackEndpoint = 0x82,
            feedbackMaxPacketBytes = 3,
            formatTag = 1,
            channels = 2,
            subslotBytes = subslotBytes,
            bitResolution = bitResolution,
            continuousRates = false,
            minRate = 0,
            maxRate = 0,
            rates = listOf(44_100, 48_000),
            rateControlOnEndpoint = false,
            clockId = 1,
            terminalLink = 1,
        )

    /** 小端 16 位立体声 PCM，按帧交替给左右样本 */
    private fun int16Pcm(vararg frames: Pair<Int, Int>): ByteBuffer {
        val buffer = ByteBuffer.allocate(frames.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        frames.forEach { (left, right) ->
            buffer.putShort(left.toShort())
            buffer.putShort(right.toShort())
        }
        buffer.flip()
        return buffer
    }

    private fun configureInt16(sampleRate: Int = 48_000) {
        sink.configure(sampleRate, 2, PcmEncoding.INT16)
    }

    @Test
    fun `软件音量衰减时选比源位深大的最小位深并回报写出规格`() {
        configureInt16()
        val plan = prepared.single()
        assertEquals(24, plan.first.bitResolution)
        assertEquals(3, plan.first.subslotBytes)
        assertEquals(48_000, plan.second)
        assertEquals(
            AudioStreamSpec(
                codec = "PCM",
                sampleRate = 48_000,
                bitWidth = 24,
                isFloat = false,
                channels = 2,
            ),
            specs.single(),
        )
    }

    @Test
    fun `首块按传入增益打包成设备子槽并推进源缓冲`() {
        configureInt16()
        val stream = streams.single()
        val source = int16Pcm(16384 to -16384)

        val accepted = sink.write(source, 0.5f)

        assertEquals(4, accepted)
        assertEquals(0, source.remaining())
        assertArrayEquals(
            byteArrayOf(
                0x00, 0x00, 0x20, 0x00, 0x00, 0xE0.toByte(),
            ),
            stream.output(),
        )
    }

    @Test
    fun `块内增益从上一块末线性斜坡到新目标`() {
        configureInt16()
        val stream = streams.single()
        sink.write(int16Pcm(16384 to 16384), 0.5f)

        sink.write(int16Pcm(16384 to 16384, 16384 to 16384), 0.75f)

        // 第二块两帧增益分别落在 0.5 与 0.75
        assertArrayEquals(
            byteArrayOf(
                0x00, 0x00, 0x20, 0x00, 0x00, 0x20,
                0x00, 0x00, 0x30, 0x00, 0x00, 0x30,
            ),
            stream.output().copyOfRange(6, 18),
        )
    }

    @Test
    fun `部分接纳保留余量下次从断点续写`() {
        configureInt16()
        val stream = streams.single()
        stream.maxFramesPerWrite = 1
        val source = int16Pcm(16384 to -16384, 8192 to -8192)

        val first = sink.write(source, 0.5f)
        assertEquals(4, first)
        assertEquals(4, source.remaining())
        assertTrue(sink.hasPendingData())

        stream.maxFramesPerWrite = Int.MAX_VALUE
        val second = sink.write(source, 0.5f)
        assertEquals(4, second)
        assertEquals(0, source.remaining())
        assertEquals(12, stream.output().size)
        // 不重复写第一帧
        assertArrayEquals(
            byteArrayOf(0x00, 0x00, 0x10, 0x00, 0x00, 0xF0.toByte()),
            stream.output().copyOfRange(6, 12),
        )
    }

    @Test
    fun `写不进时源缓冲原样保留待重试`() {
        configureInt16()
        val stream = streams.single()
        stream.maxFramesPerWrite = 0
        val source = int16Pcm(16384 to -16384)

        val blocked = sink.write(source, 0.5f)
        assertEquals(0, blocked)
        assertEquals(4, source.remaining())
        assertTrue(sink.hasPendingData())

        stream.maxFramesPerWrite = Int.MAX_VALUE
        assertEquals(4, sink.write(source, 0.5f))
        assertEquals(0, source.remaining())
        assertArrayEquals(
            byteArrayOf(0x00, 0x00, 0x20, 0x00, 0x00, 0xE0.toByte()),
            stream.output(),
        )
    }

    @Test
    fun `冲刷清余量并让下一块从目标增益直接起步`() {
        configureInt16()
        val stream = streams.single()
        stream.maxFramesPerWrite = 1
        sink.write(int16Pcm(16384 to 16384, 16384 to 16384), 0.5f)
        sink.flush()
        assertFalse(sink.hasPendingData())
        assertEquals(1, stream.flushCount)
        assertEquals(0L, sink.positionUs())

        stream.maxFramesPerWrite = Int.MAX_VALUE
        val source = int16Pcm(16384 to 16384, 16384 to 16384)
        sink.write(source, 0.25f)
        assertArrayEquals(
            byteArrayOf(
                0x00, 0x00, 0x10, 0x00, 0x00, 0x10,
                0x00, 0x00, 0x10, 0x00, 0x00, 0x10,
            ),
            stream.output().copyOfRange(6, 18),
        )
    }

    @Test
    fun `冲刷先压出淡出尾巴再清环并恢复送流`() {
        configureInt16()
        val stream = streams.single()
        sink.write(int16Pcm(16384 to 16384), 1f)
        stream.events.clear()

        sink.flush()

        assertEquals(listOf("pause", "flush", "resume"), stream.events)
    }

    @Test
    fun `暂停保留待播量恢复后继续送流`() {
        configureInt16()
        val stream = streams.single()
        sink.pause()
        assertTrue(stream.lastPaused)
        sink.write(int16Pcm(16384 to -16384), 1f)
        assertTrue(sink.hasPendingData())

        sink.play()
        assertFalse(stream.lastPaused)
        assertEquals(listOf(true, false), stream.pausedTransitions.takeLast(2))
    }

    @Test
    fun `同档位重配复用现有流不重建`() {
        configureInt16()
        val stream = streams.single()

        configureInt16()

        assertEquals(1, streams.size)
        assertEquals(1, prepared.size)
        assertEquals(0, stream.closeCount)
    }

    @Test
    fun `同档位换曲复用流时丢弃上一曲余量且进度从零重计`() {
        configureInt16()
        val stream = streams.single()
        // 上一曲写出并已送出若干帧
        sink.write(int16Pcm(16384 to 16384, 16384 to 16384), 0.5f)
        stream.framesPlayed = 2L
        assertEquals(PcmConversion.sampleCountToDurationUs(2L, 48_000), sink.positionUs())

        // 下一曲同档位：复用同一条流，但帧计数与进度必须归零
        configureInt16()
        assertEquals(1, streams.size)
        assertEquals(1, stream.flushCount)
        assertEquals(0L, sink.positionUs())
        assertFalse(sink.hasPendingData())

        // 新曲进度只按自己写出的帧计，不再叠上一曲的累计
        stream.framesPlayed = 0L
        sink.write(int16Pcm(16384 to 16384), 0.5f)
        stream.framesPlayed = 1L
        // 进度快照有 5ms 复用间隔，这里不要求立刻反映 1 帧，只要不超过本曲已写出的 1 帧
        assertTrue(sink.positionUs() <= PcmConversion.sampleCountToDurationUs(1L, 48_000))
    }

    @Test
    fun `换档位或采样率时拆流重建`() {
        configureInt16(48_000)
        val first = streams.single()

        configureInt16(44_100)

        assertEquals(2, streams.size)
        assertEquals(2, prepared.size)
        assertEquals(1, first.stopCount)
        assertEquals(1, first.closeCount)
        assertEquals(1, first.fadeSettles)
        assertTrue(first.settleSilenceMs > 0)
        assertEquals(listOf("fadeSettle", "stop", "close"), first.events.takeLast(3))
    }

    @Test
    fun `收尾排空后转静音保持且不再有待播数据`() {
        configureInt16()
        val stream = streams.single()
        sink.write(int16Pcm(16384 to -16384), 1f)

        sink.markEndOfStream()

        assertEquals(1, stream.drainCount)
        assertTrue(stream.lastPaused)
        assertEquals(0, stream.closeCount)
        assertFalse(sink.hasPendingData())
        // 重复收尾不重复排空
        sink.markEndOfStream()
        assertEquals(1, stream.drainCount)
    }

    @Test
    fun `流已终止时拆流并抛错`() {
        configureInt16()
        val stream = streams.single()
        stream.terminateOnWrite = true

        try {
            sink.write(int16Pcm(16384 to -16384), 1f)
            fail("应当抛出写出失败")
        } catch (_: IllegalStateException) {
        }
        assertEquals(1, stream.stopCount)
        assertEquals(1, stream.closeCount)
    }

    @Test
    fun `无独占会话或设备接不下时配置失败`() {
        session = null
        try {
            configureInt16()
            fail("无会话应当配置失败")
        } catch (_: IllegalStateException) {
        }

        session = object : UsbExclusiveSession {
            override val formats: List<UsbAudioOutputFormat> = emptyList()
            override val fileDescriptor: Int = 7
            override fun declaredSampleRates(): List<Int> = emptyList()
            override fun prepareStream(format: UsbAudioOutputFormat, sampleRate: Int): Boolean = false
            override fun idle() = Unit
        }
        try {
            configureInt16()
            fail("无可用档位应当配置失败")
        } catch (_: IllegalStateException) {
        }
    }

    @Test
    fun `关闭时拆流并交还零带宽`() {
        configureInt16()
        val stream = streams.single()

        sink.close()

        assertEquals(1, stream.stopCount)
        assertEquals(1, stream.closeCount)
        assertEquals(1, idleCount)
    }

    @Test
    fun `硬件接管音量后不乘应用倍率，但仍按设备子槽打包`() {
        var appVolumeReads = 0
        val native = UsbExclusivePcmSink(
            session = { FakeSession() },
            appVolume = { appVolumeReads++; null },
            openStream = { _, _, _ -> FakeStream().also { streams += it } },
        )
        native.configure(48_000, 2, PcmEncoding.INT16)
        val source = int16Pcm(16384 to -16384)

        assertEquals(4, native.write(source, 1f))

        assertEquals(1, appVolumeReads)
        assertEquals(0, source.remaining())
        assertArrayEquals(
            byteArrayOf(0x00, 0x00, 0x40, 0x00, 0x00, 0xC0.toByte()),
            streams.single().output(),
        )
    }

    @Test
    fun `硬件接管音量但启用响度均衡时抬一档位深`() {
        val native = UsbExclusivePcmSink(
            session = { FakeSession() },
            appVolume = { null },
            hardwareVolumeControlled = { true },
            softwareGainActive = { true },
            openStream = { _, _, _ -> FakeStream().also { streams += it } },
        )

        native.configure(48_000, 2, PcmEncoding.INT16)

        assertEquals(24, prepared.single().first.bitResolution)
    }

    private class FakeResampler : PcmSampleResampler {
        var resetCount = 0
        var closeCount = 0

        override fun process(input: ByteBuffer): ByteBuffer {
            input.position(input.limit())
            return ByteBuffer.allocateDirect(0)
        }

        override fun drain(): ByteBuffer = ByteBuffer.allocateDirect(0)

        override fun reset() {
            resetCount++
        }

        override fun close() {
            closeCount++
        }
    }

    @Test
    fun `同输出档位不同源采样率复用流并正确重置重采样器`() {
        val created = mutableListOf<FakeResampler>()
        val localSession = FakeSession(rates = listOf(48_000))
        val local = UsbExclusivePcmSink(
            session = { localSession },
            openStream = { _, _, _ -> FakeStream().also { streams += it } },
            onOutputStreamChanged = { specs += it },
            resamplerFactory = { inputRate, outputRate, _, _ ->
                assertEquals(44_100, inputRate)
                assertEquals(48_000, outputRate)
                FakeResampler().also { created += it }
            },
        )

        // 44.1k 源落到设备唯一档位 48k，需要重采样
        local.configure(44_100, 2, PcmEncoding.INT16)
        val stream = streams.single()
        val firstResampler = created.single()
        assertEquals(1, firstResampler.resetCount)

        // 同源采样率重配：流复用，重采样器复用但历史必须清空
        local.configure(44_100, 2, PcmEncoding.INT16)
        assertEquals(1, streams.size)
        assertEquals(1, prepared.size)
        assertEquals(1, created.size)
        assertEquals(2, firstResampler.resetCount)

        // 切到 48k 源：设备档位不变，流仍复用，重采样器释放
        local.configure(48_000, 2, PcmEncoding.INT16)
        assertEquals(1, streams.size)
        assertEquals(1, prepared.size)
        assertEquals(0, stream.closeCount)
        assertEquals(1, firstResampler.closeCount)
        assertEquals(2, stream.flushCount)

        // 再切回 44.1k：仍复用同一流，只新建重采样器并重置
        local.configure(44_100, 2, PcmEncoding.INT16)
        assertEquals(1, streams.size)
        assertEquals(1, prepared.size)
        assertEquals(2, created.size)
        assertEquals(1, created.last().resetCount)
        assertEquals(0, stream.closeCount)
        assertEquals(3, stream.flushCount)
    }

    @Test
    fun `硬件接管音量时曲目增益与淡入仍由软件施加`() {
        val native = UsbExclusivePcmSink(
            session = { FakeSession() },
            appVolume = { null },
            openStream = { _, _, _ -> FakeStream().also { streams += it } },
        )
        native.configure(48_000, 2, PcmEncoding.INT16)

        assertEquals(4, native.write(int16Pcm(16384 to -16384), 0.5f))

        assertArrayEquals(
            byteArrayOf(0x00, 0x00, 0x20, 0x00, 0x00, 0xE0.toByte()),
            streams.single().output(),
        )
    }

    private fun verifiedClock(sampleRate: Int = 48_000) = ClockVerification(
        attempted = true,
        writeAcknowledged = true,
        verified = true,
        requestedRate = sampleRate,
        reportedRate = sampleRate,
        method = ClockVerificationMethod.CONTROL_READBACK,
    )

    private fun statusSink(
        appVolume: () -> Float? = { 1f },
        connect: (FakeSession, FakeStream) -> Unit = { _, _ -> },
    ): Pair<UsbExclusivePcmSink, MutableList<BitPerfectStatus>> {
        val statuses = mutableListOf<BitPerfectStatus>()
        val fakeSession = FakeSession()
        val fakeStream = FakeStream()
        connect(fakeSession, fakeStream)
        val statusSink = UsbExclusivePcmSink(
            session = { fakeSession },
            appVolume = appVolume,
            openStream = { _, _, _ -> fakeStream },
            onBitPerfectStatusChanged = { statuses += it },
        )
        return statusSink to statuses
    }

    @Test
    fun `时钟与负载核验通过且无处理时位完美成立`() {
        val (statusSink, statuses) = statusSink(connect = { session, _ ->
            session.clock = verifiedClock()
        })

        statusSink.configure(48_000, 2, PcmEncoding.INT16)

        val status = statuses.last()
        assertTrue(status.verified)
        assertEquals(BitPerfectReason.NONE, status.reason)
        assertEquals(verifiedClock(), status.clock)
        assertTrue(status.payloadAudit.verified)
        assertTrue(status.transportLoss.lossless)
    }

    @Test
    fun `时钟未核验时位完美不成立`() {
        val (statusSink, statuses) = statusSink()

        statusSink.configure(48_000, 2, PcmEncoding.INT16)

        val status = statuses.last()
        assertFalse(status.verified)
        assertEquals(BitPerfectReason.CLOCK_UNVERIFIED, status.reason)
    }

    @Test
    fun `响度均衡或转场增益写入后位完美转为增益阻断`() {
        val (statusSink, statuses) = statusSink(connect = { session, _ ->
            session.clock = verifiedClock()
        })
        statusSink.configure(48_000, 2, PcmEncoding.INT16)

        statusSink.write(int16Pcm(16384 to -16384), 0.5f)

        val status = statuses.last()
        assertFalse(status.verified)
        assertEquals(BitPerfectReason.GAIN_APPLIED, status.reason)
    }

    @Test
    fun `软件数字音量生效时位完美转报软件音量阻断`() {
        val (statusSink, statuses) = statusSink(
            appVolume = { 0.5f },
            connect = { session, _ -> session.clock = verifiedClock() },
        )
        statusSink.configure(48_000, 2, PcmEncoding.INT16)

        statusSink.write(int16Pcm(16384 to -16384), 1f)

        val status = statuses.last()
        assertFalse(status.verified)
        assertEquals(BitPerfectReason.SOFTWARE_VOLUME, status.reason)
    }

    @Test
    fun `传输丢失后位完美不成立并透出丢失统计`() {
        val (statusSink, statuses) = statusSink(connect = { session, stream ->
            session.clock = verifiedClock()
            stream.lostFrames = 12
            stream.shortPackets = 1
            stream.zeroPackets = 2
            stream.failedUrbs = 1
            stream.transportUnverified = true
        })

        statusSink.configure(48_000, 2, PcmEncoding.INT16)

        val status = statuses.last()
        assertFalse(status.verified)
        assertEquals(BitPerfectReason.TRANSPORT_LOSS, status.reason)
        assertEquals(12L, status.transportLoss.lostFrames)
        assertEquals(1L, status.transportLoss.shortPackets)
        assertEquals(2L, status.transportLoss.zeroPackets)
        assertEquals(1L, status.transportLoss.failedUrbs)
    }

    @Test
    fun `负载审计未通过时位完美不成立并记录恒定秒数`() {
        val (statusSink, statuses) = statusSink(connect = { session, stream ->
            session.clock = verifiedClock()
            stream.payloadVerified = false
            stream.payloadConstantMs = 2_500
        })

        statusSink.configure(48_000, 2, PcmEncoding.INT16)

        val status = statuses.last()
        assertFalse(status.verified)
        assertEquals(BitPerfectReason.PAYLOAD_AUDIT, status.reason)
        assertFalse(status.payloadAudit.verified)
        assertEquals(2L, status.payloadAudit.constantSeconds)
    }
}
