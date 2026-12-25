package com.yichao.evilgodxu.data.music.playback.pipeline

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.yichao.evilgodxu.data.music.playback.audio.AudioStreamSpec
import com.yichao.evilgodxu.data.music.playback.audio.AudioTrackOutput
import com.yichao.evilgodxu.data.music.playback.audio.PCM_CODEC_NAME
import com.yichao.evilgodxu.data.music.playback.audio.PlaybackBufferPolicy
import com.yichao.evilgodxu.data.music.playback.pcm.PcmConversion
import com.yichao.evilgodxu.data.music.playback.codec.PcmEncoding
import com.yichao.evilgodxu.data.music.playback.core.PcmOutputSink
import com.yichao.evilgodxu.log.CrashLogManager
import com.yichao.evilgodxu.utils.ignoreFailure
import java.nio.ByteBuffer

// 输出诊断日志的类名前缀
private const val LOG_TAG = "AudioTrackPcmSink"

// 平台取不到缓冲下限时的兜底帧数
private const val FALLBACK_BUFFER_FRAMES = 4096

/** 一次建轨请求：解码器的实际写出规格 */
internal data class PcmTrackSpec(
    val sampleRate: Int,
    val channelCount: Int,
    val encoding: PcmEncoding,
)

/** 写出端对平台音频轨的最小要求，真机上由 AudioTrack 实现，测试可注入内存假轨 */
internal interface PcmTrackHandle {
    val isUsable: Boolean
    val sampleRate: Int
    val channelCount: Int
    val bufferSizeInFrames: Int
    val consumedFrames: Long
    val positionUs: Long
    val underrunCount: Int

    /** 非阻塞写，返回接受字节数并推进 position */
    fun write(buffer: ByteBuffer): Int

    /** 启动轨道，返回是否成功 */
    fun start(): Boolean

    fun pause()
    fun flush()
    fun markEndOfStream(writtenFrames: Long)
    fun release()

    /** 从当前音量淡出到静音；返回斜坡是否成功启动 */
    fun fadeOut(durationMs: Int): Boolean = false

    /** 尚未出声时武装一次淡入 */
    fun armFadeIn(durationMs: Int) = Unit

    /** 撤掉残余渐变，立即回到常音量 */
    fun resetFade() = Unit

    /** 轨道消费推进、缓冲可能腾空时的回调；不支持的实现留空 */
    fun setWritableCallback(callback: (() -> Unit)?) = Unit
}

internal fun interface PcmTrackOpener {
    fun open(spec: PcmTrackSpec): PcmTrackHandle
}

/** 写出失败：错误码来自平台轨道 */
internal class PcmTrackWriteException(val errorCode: Int) :
    Exception("AudioTrack 写入失败：$errorCode")

/**
 * 共享输出（系统混音路径）的核心写出端：解码 PCM 按整块经线性增益整形后交给 AudioTrack。
 *
 * - 增益随块传入，在写出端就地施加，不依赖任何外部可变系数；
 * - 首帧起播：只有在本轮数据真正被接纳后才启动轨道，空轨或冲刷后不会先出声再停顿；
 * - 部分接纳时保留打包余量，下次调用先续写余量，再推进调用方的源缓冲；
 * - 建轨、缓冲容量与起播阈值沿用既有平台口径（[PlaybackBufferPolicy]）。
 */
internal class AudioTrackPcmSink(
    private val opener: PcmTrackOpener,
    private val onOutputStreamChanged: (AudioStreamSpec) -> Unit = {},
    /** 轨道缓冲腾空时的唤醒回调；在平台回调线程触发，只应做轻量信号 */
    private val onWritable: (() -> Unit)? = null,
    /** 共享轨道的写出编码：固定浮点，对齐平台混音精度，不随源/解码位深变化 */
    private val outputEncoding: PcmEncoding = PcmEncoding.FLOAT,
) : PcmOutputSink {

    constructor(
        audioAttributes: AudioAttributes? = null,
        audioSessionId: Int = 0,
        preferLowLatency: Boolean = true,
        onOutputStreamChanged: (AudioStreamSpec) -> Unit = {},
    ) : this(
        AndroidPcmTrackOpener(audioAttributes, audioSessionId, preferLowLatency),
        onOutputStreamChanged,
    )

    private val packer = PcmGainPacker()

    private var output: PcmTrackHandle? = null
    /** 解码器交来的源编码 */
    private var encoding: PcmEncoding? = null
    private var channelCount = 0
    private var frameBytes = 0

    private var pendingOutput: ByteBuffer? = null
    /** 冲刷后轨道停在暂停态，首个写入若零接纳须先恢复轨道再重试 */
    private var resumeAfterFlush = false
    /** 当前待写完的打包块：源起点、源帧大小与目标帧大小，用于把目标轨道已写字节换算回源进度 */
    private var pendingSourceStart = 0
    private var pendingSourceLimit = 0
    private var pendingSourceFrameBytes = 0
    private var pendingOutputFrameBytes = 0
    private var pendingOutputTotalBytes = 0
    private var pendingSourceFrames = 0
    private var writtenBytes = 0L
    private var dataSinceFlush = false
    private var playRequested = false
    private var started = false

    /** 最近一次建起的轨道已上报的实际规格，供信息面板读取 */
    var outputSpec: AudioStreamSpec? = null
        private set

    /** 平台累计欠载次数，未建轨或已释放时为 0 */
    val underrunCount: Int
        get() = output?.underrunCount ?: 0

    override fun configure(sampleRate: Int, channelCount: Int, encoding: PcmEncoding) {
        releaseOutput()
        pendingOutput = null
        writtenBytes = 0L
        dataSinceFlush = false
        started = false
        resumeAfterFlush = false
        this.encoding = encoding
        this.channelCount = channelCount
        frameBytes = outputEncoding.bytesPerSample * channelCount
        val track = opener.open(PcmTrackSpec(sampleRate, channelCount, outputEncoding))
        output = track
        onWritable?.let { callback ->
            ignoreFailure { track.setWritableCallback(callback) }
        }
        val spec = AudioStreamSpec(
            codec = PCM_CODEC_NAME,
            sampleRate = track.sampleRate.takeIf { it > 0 },
            bitWidth = outputEncoding.bytesPerSample * BITS_PER_BYTE,
            isFloat = outputEncoding == PcmEncoding.FLOAT,
            channels = track.channelCount.takeIf { it > 0 },
        )
        outputSpec = spec
        onOutputStreamChanged(spec)
    }

    override fun write(pcm: ByteBuffer, gain: Float): Int {
        val track = output ?: return 0
        if (!track.isUsable) {
            releaseOutput()
            throw IllegalStateException("输出轨道已失效")
        }
        val entryPosition = pcm.position()
        val pending = pendingOutput
        if (pending != null && pending.hasRemaining()) {
            val accepted = writeTrackResuming(track, pending)
            if (accepted > 0) {
                noteWritten(track, accepted)
                advanceSource(pcm, pending)
            }
            if (pending.hasRemaining()) return pcm.position() - entryPosition
            pendingOutput = null
        }
        if (!pcm.hasRemaining()) return pcm.position() - entryPosition
        val start = pcm.position()
        val sourceLimit = pcm.limit()
        val packed = packer.pack(pcm, checkNotNull(encoding), outputEncoding, channelCount, gain)
        if (!packed.hasRemaining()) return pcm.position() - entryPosition
        pcm.position(start)
        pendingSourceStart = start
        pendingSourceLimit = sourceLimit
        pendingSourceFrameBytes = checkNotNull(encoding).bytesPerSample * channelCount
        pendingOutputFrameBytes = outputEncoding.bytesPerSample * channelCount
        pendingOutputTotalBytes = packed.remaining()
        pendingSourceFrames = pendingOutputTotalBytes / pendingOutputFrameBytes
        val accepted = writeTrackResuming(track, packed)
        if (accepted > 0) {
            noteWritten(track, accepted)
            advanceSource(pcm, packed)
        }
        pendingOutput = packed.takeIf { it.hasRemaining() }
        return pcm.position() - entryPosition
    }

    /**
     * 冲刷后的轨道可能停在暂停态：写入既不被接纳也不报错，轨道又因没有数据而无法起播。
     * 已请求播放且尚未起播时，遇零接纳先恢复轨道再重试一次。
     */
    private fun writeTrackResuming(track: PcmTrackHandle, buffer: ByteBuffer): Int {
        val accepted = writeTrack(track, buffer)
        if (accepted > 0 || !resumeAfterFlush || !playRequested || started) return accepted
        resumeAfterFlush = false
        startTrack(track)
        return if (started) writeTrack(track, buffer) else accepted
    }

    /** 按已写入的目标帧数推进源位置；整块写完时吞掉末尾不足一帧的零头 */
    private fun advanceSource(pcm: ByteBuffer, pending: ByteBuffer) {
        val writtenOutput = pendingOutputTotalBytes - pending.remaining()
        if (writtenOutput >= pendingOutputTotalBytes) {
            pcm.position(pendingSourceLimit)
            return
        }
        val frames = minOf(pendingSourceFrames, writtenOutput / pendingOutputFrameBytes)
        pcm.position(pendingSourceStart + frames * pendingSourceFrameBytes)
    }

    override fun play() {
        playRequested = true
        val track = output ?: return
        if (dataSinceFlush && !started) startTrack(track)
    }

    override fun pause() {
        playRequested = false
        started = false
        output?.pause()
    }

    override fun flush() {
        output?.let { track ->
            track.pause()
            track.flush()
            track.resetFade()
            resumeAfterFlush = true
        }
        pendingOutput = null
        writtenBytes = 0L
        dataSinceFlush = false
        started = false
    }

    override fun beginFadeOut(durationMs: Int): Int {
        val track = output ?: return 0
        if (!track.isUsable || !started || !playRequested) return 0
        return if (track.fadeOut(durationMs)) durationMs else 0
    }

    override fun armFadeIn(durationMs: Int) {
        val track = output ?: return
        if (!track.isUsable) return
        track.armFadeIn(durationMs)
    }

    override fun clearFade() {
        output?.resetFade()
    }

    override fun positionUs(): Long = output?.positionUs ?: 0L

    override fun bufferedFrames(): Long {
        val target = output ?: return 0L
        if (frameBytes <= 0) return 0L
        val stagedBytes = writtenBytes + (pendingOutput?.remaining()?.toLong() ?: 0L)
        return (stagedBytes / frameBytes - target.consumedFrames).coerceAtLeast(0L)
    }

    override fun markEndOfStream() {
        val track = output ?: return
        if (frameBytes <= 0 || !dataSinceFlush) return
        track.markEndOfStream(writtenBytes / frameBytes)
        started = false
    }

    override fun hasPendingData(): Boolean {
        val track = output ?: return false
        if (!track.isUsable) return false
        if (pendingOutput?.hasRemaining() == true) return true
        if (frameBytes <= 0) return false
        return writtenBytes / frameBytes > track.consumedFrames
    }

    override fun close() {
        releaseOutput()
        pendingOutput = null
        dataSinceFlush = false
        started = false
        resumeAfterFlush = false
    }

    private fun writeTrack(track: PcmTrackHandle, buffer: ByteBuffer): Int {
        val accepted = try {
            track.write(buffer)
        } catch (failure: PcmTrackWriteException) {
            releaseOutput()
            throw failure
        }
        if (accepted < 0) {
            releaseOutput()
            throw PcmTrackWriteException(accepted)
        }
        return accepted
    }

    private fun noteWritten(track: PcmTrackHandle, accepted: Int) {
        writtenBytes += accepted
        if (!dataSinceFlush) {
            dataSinceFlush = true
            if (playRequested && !started) startTrack(track)
        }
    }

    private fun startTrack(track: PcmTrackHandle) {
        if (track.start()) {
            started = true
        } else {
            releaseOutput()
        }
    }

    private fun advanceSource(pcm: ByteBuffer, bytes: Int) {
        pcm.position(minOf(pcm.position() + bytes, pcm.limit()))
    }

    private fun releaseOutput() {
        output?.let { track ->
            output = null
            ignoreFailure { track.setWritableCallback(null) }
            track.release()
        }
    }

    private companion object {
        const val BITS_PER_BYTE = 8
    }
}

/** 生产建轨：按解码规格申请系统音频轨，失败时退回平台自报下限重试一次 */
internal class AndroidPcmTrackOpener(
    private val audioAttributes: AudioAttributes?,
    private val audioSessionId: Int,
    private val preferLowLatency: Boolean,
) : PcmTrackOpener {

    override fun open(spec: PcmTrackSpec): PcmTrackHandle {
        val channelMask = PcmConversion.audioTrackChannelConfig(spec.channelCount)
        if (channelMask == AudioFormat.CHANNEL_INVALID) {
            throw IllegalArgumentException("不支持的声道数：${spec.channelCount}")
        }
        val encodingInt = audioFormatEncoding(spec.encoding)
        val frameSize = spec.encoding.bytesPerSample * spec.channelCount
        val minimumBufferSize =
            AudioTrack.getMinBufferSize(spec.sampleRate, channelMask, encodingInt)
        val preferredBufferSize = if (minimumBufferSize > 0) {
            PlaybackBufferPolicy.trackBufferBytes(minimumBufferSize, frameSize, spec.sampleRate)
        } else {
            frameSize * FALLBACK_BUFFER_FRAMES
        }
        val track = buildWithFallback(
            spec = spec,
            channelMask = channelMask,
            encodingInt = encodingInt,
            preferredBufferSize = preferredBufferSize,
            platformBufferSize = minimumBufferSize,
        )
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            val state = track.state
            track.release()
            throw IllegalStateException("${spec.encoding.name} 轨道未初始化（状态 $state）")
        }
        // 起播阈值按固定时长折算，容量放大不拖慢恢复出声
        runCatching {
            track.setStartThresholdInFrames(
                PlaybackBufferPolicy.startThresholdFrames(track.bufferSizeInFrames, track.sampleRate)
            )
        }.onFailure {
            CrashLogManager.logException(LOG_TAG, "设置起播阈值失败，沿用平台初值", it)
        }
        val sampleRate = track.sampleRate.takeIf { it > 0 } ?: spec.sampleRate
        val channels = track.channelCount.takeIf { it > 0 } ?: spec.channelCount
        return AudioTrackHandle(AudioTrackOutput(track, spec.sampleRate), sampleRate, channels)
    }

    private fun buildWithFallback(
        spec: PcmTrackSpec,
        channelMask: Int,
        encodingInt: Int,
        preferredBufferSize: Int,
        platformBufferSize: Int,
    ): AudioTrack {
        val attempts = if (platformBufferSize > 0 && platformBufferSize != preferredBufferSize) {
            intArrayOf(preferredBufferSize, platformBufferSize)
        } else {
            intArrayOf(preferredBufferSize)
        }
        var failure: RuntimeException? = null
        for (bufferSize in attempts) {
            try {
                return buildTrack(spec, channelMask, encodingInt, bufferSize)
            } catch (e: RuntimeException) {
                failure = e
            }
        }
        throw IllegalStateException("${spec.encoding.name} 轨道建立失败", failure)
    }

    private fun buildTrack(
        spec: PcmTrackSpec,
        channelMask: Int,
        encodingInt: Int,
        bufferSizeInBytes: Int,
    ): AudioTrack = AudioTrack.Builder()
        .setAudioAttributes(
            audioAttributes ?: AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
        )
        .setAudioFormat(
            AudioFormat.Builder()
                .setSampleRate(spec.sampleRate)
                .setChannelMask(channelMask)
                .setEncoding(encodingInt)
                .build()
        )
        .setTransferMode(AudioTrack.MODE_STREAM)
        .setBufferSizeInBytes(bufferSizeInBytes)
        .apply {
            if (audioSessionId != 0) setSessionId(audioSessionId)
            if (preferLowLatency) setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        }
        .build()
}

/** 平台轨到 [PcmTrackHandle] 的薄适配 */
private class AudioTrackHandle(
    private val output: AudioTrackOutput,
    override val sampleRate: Int,
    override val channelCount: Int,
) : PcmTrackHandle {

    override val isUsable: Boolean get() = output.isUsable
    override val bufferSizeInFrames: Int get() = output.bufferSizeInFrames
    override val consumedFrames: Long get() = output.consumedFrameCount
    override val positionUs: Long get() = output.positionUs
    override val underrunCount: Int get() = output.underrunCount

    override fun write(buffer: ByteBuffer): Int = try {
        output.write(buffer)
    } catch (failure: AudioTrackOutput.WriteException) {
        throw PcmTrackWriteException(failure.errorCode)
    }

    override fun start(): Boolean = output.start()
    override fun pause() = output.pause()
    override fun flush() = output.flush()
    override fun markEndOfStream(writtenFrames: Long) = output.markEndOfStream(writtenFrames)
    override fun release() = output.release()
    override fun fadeOut(durationMs: Int): Boolean = output.fadeOut(durationMs)
    override fun armFadeIn(durationMs: Int) = output.armFadeIn(durationMs)
    override fun resetFade() = output.clearFade()
    override fun setWritableCallback(callback: (() -> Unit)?) = output.setWritableCallback(callback)
}
