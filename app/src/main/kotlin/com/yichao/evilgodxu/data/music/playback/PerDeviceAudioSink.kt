package com.yichao.evilgodxu.data.music.playback

import android.media.AudioTrack
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.AuxEffectInfo
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.audio.AudioCapabilities
import androidx.media3.exoplayer.audio.AudioOffloadSupport
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import java.nio.ByteBuffer

/**
 * 平台输出：以 32 位浮点写出，保留解码精度。
 *
 * 非 USB 独占一律走这里；独占接管后由 [com.yichao.evilgodxu.data.music.playback.usb.UsbOutputSink] 让位。
 * 本类只做回调转接：把建轨编码、音轨与解码格式报给状态层，供信息面板与延迟采样取用。
 */
@OptIn(UnstableApi::class)
class PerDeviceAudioSink(
    /** 变体变更回调：是否以浮点写出 */
    private val onOutputVariantChanged: (Boolean) -> Unit = {},
    /** 写出编码回调，null 为无音频轨 */
    private val onOutputEncodingChanged: (Int?) -> Unit = {},
    /** 输出速率回调，null 为无音频轨；取轨道自报值 */
    private val onOutputStreamRateChanged: (Int?) -> Unit = {},
    /** 音频轨回调，释放时 null；延迟只能从轨道取 */
    private val onAudioTrackChanged: (AudioTrack?) -> Unit = {},
    /** 解码格式回调；须在 configure 开头上报，早于建轨 */
    private val onDecodedFormatChanged: (Int, Int, Int) -> Unit = { _, _, _ -> },
) : AudioSink {

    /** 写出编码固定为浮点，与能力申报同口径 */
    private val sink = PcmAudioSink(C.ENCODING_PCM_FLOAT, preferLowLatency = { true })

    /** 渲染器回调出口，未接管时为静默实现 */
    private var rendererListener: AudioSink.Listener = SILENT_LISTENER

    /** 自建轨以来是否请求过释放，用于过滤迟到的释放事件 */
    private var outputReleaseRequested = false

    init {
        sink.setListener(
            OutputEncodingListener(
                delegate = { rendererListener },
                onOutputEncodingChanged = { encoding ->
                    outputReleaseRequested = false
                    onOutputEncodingChanged(encoding)
                    reportAudioTrack()
                },
                onOutputReleased = {
                    // 仅认请求过释放的迟到事件
                    if (outputReleaseRequested) {
                        outputReleaseRequested = false
                        onOutputEncodingChanged(null)
                        onAudioTrackChanged(null)
                        onOutputStreamRateChanged(null)
                    }
                },
            )
        )
    }

    /** 上报音频轨与速率，两者同生同灭 */
    private fun reportAudioTrack() {
        val track = sink.currentAudioTrack
        onAudioTrackChanged(track)
        onOutputStreamRateChanged(track?.sampleRate?.takeIf { it > 0 })
    }

    /** 已写入音频轨帧数，null 为无音频轨 */
    fun writtenOutputFrames(): Long? = sink.writtenOutputFrames

    override fun setListener(listener: AudioSink.Listener) {
        rendererListener = listener
    }

    override fun setPlayerId(playerId: PlayerId?) = sink.setPlayerId(playerId)

    override fun setClock(clock: Clock) = sink.setClock(clock)

    override fun supportsFormat(format: Format): Boolean = sink.supportsFormat(format)

    override fun getFormatSupport(format: Format): Int = sink.getFormatSupport(format)

    override fun getFormatOffloadSupport(format: Format): AudioOffloadSupport =
        sink.getFormatOffloadSupport(format)

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        val format = audioSinkConfig.format
        // 先上报再建轨，属性才生效；轨道在下次写入时才建
        onDecodedFormatChanged(format.sampleRate, format.channelCount, format.pcmEncoding)
        onOutputVariantChanged(true)
        sink.configure(audioSinkConfig)
    }

    override fun handleBuffer(
        buffer: ByteBuffer,
        presentationTimeUs: Long,
        encodedAccessUnitCount: Int,
    ): Boolean = sink.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)

    override fun play() = sink.play()

    override fun pause() = sink.pause()

    // 轨道异步释放，故在此登记释放请求；建轨会撤销它
    override fun flush() {
        outputReleaseRequested = true
        sink.flush()
    }

    override fun playToEndOfStream() = sink.playToEndOfStream()

    override fun handleDiscontinuity() = sink.handleDiscontinuity()

    override fun isEnded(): Boolean = sink.isEnded

    override fun hasPendingData(): Boolean = sink.hasPendingData()

    override fun getCurrentPositionUs(sourceEnded: Boolean): Long =
        sink.getCurrentPositionUs(sourceEnded)

    override fun getAudioTrackBufferSizeUs(): Long = sink.getAudioTrackBufferSizeUs()

    override fun getAudioCapabilities(): AudioCapabilities? = sink.audioCapabilities

    override fun getAudioAttributes(): AudioAttributes? = sink.audioAttributes

    override fun getSkipSilenceEnabled(): Boolean = sink.skipSilenceEnabled

    // 不支持变速，保持默认参数
    override fun getPlaybackParameters(): PlaybackParameters = PlaybackParameters.DEFAULT

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) = Unit

    override fun setSkipSilenceEnabled(skipSilenceEnabled: Boolean) =
        sink.setSkipSilenceEnabled(skipSilenceEnabled)

    override fun setAudioAttributes(audioAttributes: AudioAttributes) =
        sink.setAudioAttributes(audioAttributes)

    override fun setAudioSessionId(audioSessionId: Int) = sink.setAudioSessionId(audioSessionId)

    override fun setAuxEffectInfo(auxEffectInfo: AuxEffectInfo) =
        sink.setAuxEffectInfo(auxEffectInfo)

    override fun setVirtualDeviceId(virtualDeviceId: Int) = sink.setVirtualDeviceId(virtualDeviceId)

    override fun setOutputStreamOffsetUs(outputStreamOffsetUs: Long) =
        sink.setOutputStreamOffsetUs(outputStreamOffsetUs)

    override fun setVolume(volume: Float) = sink.setVolume(volume)

    override fun enableTunnelingV21() = sink.enableTunnelingV21()

    override fun disableTunneling() = sink.disableTunneling()

    override fun setOffloadMode(offloadMode: Int) = sink.setOffloadMode(offloadMode)

    override fun setOffloadDelayPadding(delayInFrames: Int, paddingInFrames: Int) =
        sink.setOffloadDelayPadding(delayInFrames, paddingInFrames)

    override fun setAudioOutputProvider(audioOutputProvider: AudioOutputProvider) =
        sink.setAudioOutputProvider(audioOutputProvider)

    override fun reset() {
        // reset 只作废资源，不动起停意图
        outputReleaseRequested = true
        sink.reset()
    }

    override fun release() {
        sink.release()
    }

    private companion object {
        /** 静默出口，事件不外泄 */
        val SILENT_LISTENER = object : AudioSink.Listener {
            override fun onPositionDiscontinuity() = Unit

            override fun onUnderrun(
                bufferSize: Int,
                bufferSizeMs: Long,
                elapsedSinceLastFeedMs: Long,
            ) = Unit

            override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) = Unit
        }
    }
}

/** 回调转接：截取建轨/释放编码，其余透传 */
@OptIn(UnstableApi::class)
private class OutputEncodingListener(
    private val delegate: () -> AudioSink.Listener,
    private val onOutputEncodingChanged: (Int?) -> Unit,
    private val onOutputReleased: () -> Unit,
) : AudioSink.Listener {

    override fun onAudioTrackInitialized(audioTrackConfig: AudioSink.AudioTrackConfig) {
        onOutputEncodingChanged(audioTrackConfig.encoding)
        delegate().onAudioTrackInitialized(audioTrackConfig)
    }

    override fun onAudioTrackReleased(audioTrackConfig: AudioSink.AudioTrackConfig) {
        onOutputReleased()
        delegate().onAudioTrackReleased(audioTrackConfig)
    }

    override fun onPositionDiscontinuity() = delegate().onPositionDiscontinuity()

    override fun onPositionAdvancing(playbackPositionUs: Long) =
        delegate().onPositionAdvancing(playbackPositionUs)

    override fun onUnderrun(bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) =
        delegate().onUnderrun(bufferSize, bufferSizeMs, elapsedSinceLastFeedMs)

    override fun onSkipSilenceEnabledChanged(skipSilenceEnabled: Boolean) =
        delegate().onSkipSilenceEnabledChanged(skipSilenceEnabled)

    override fun onOffloadBufferEmptying() = delegate().onOffloadBufferEmptying()

    override fun onOffloadBufferFull() = delegate().onOffloadBufferFull()

    override fun onAudioSinkError(audioSinkError: Exception) =
        delegate().onAudioSinkError(audioSinkError)

    override fun onAudioCapabilitiesChanged() = delegate().onAudioCapabilitiesChanged()

    override fun onSilenceSkipped() = delegate().onSilenceSkipped()

    override fun onAudioSessionIdChanged(audioSessionId: Int) =
        delegate().onAudioSessionIdChanged(audioSessionId)
}
