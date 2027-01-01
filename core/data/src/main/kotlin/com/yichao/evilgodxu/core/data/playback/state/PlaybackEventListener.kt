package com.yichao.evilgodxu.core.data.playback.state

import android.content.Context
import com.yichao.evilgodxu.core.audio.engine.EntryChangeReason
import com.yichao.evilgodxu.core.audio.stream.AudioFault
import com.yichao.evilgodxu.core.audio.stream.audioFaultOf
import com.yichao.evilgodxu.core.audio.stream.bitDepth
import com.yichao.evilgodxu.core.common.R as CommonR
import com.yichao.evilgodxu.core.data.R
import com.yichao.evilgodxu.core.data.panel.retryQualityPlayback
import com.yichao.evilgodxu.core.data.playback.engine.EngineAudioTrackInfo
import com.yichao.evilgodxu.core.data.playback.engine.EnginePlaybackState
import com.yichao.evilgodxu.core.data.playback.format.TrackAudioInfoReader
import com.yichao.evilgodxu.core.data.playback.format.formatDisplayName
import com.yichao.evilgodxu.core.model.AudioSignalPathFormat
import com.yichao.evilgodxu.core.model.TrackSwitchKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * 引擎事件到状态的迁移：切曲、插队、定时关闭等。
 * 自然接续（引擎播完当前项推进）与手动装/选/替换走不同收尾。
 */
fun handleCurrentEntryChanged(
    state: MusicPlaybackState,
    mediaId: String?,
    reason: EntryChangeReason,
) {
    // 换曲后歌词进度不再适用
    state.lyricTimeline.invalidate()
    // 新曲按无异常起算，上一曲的断点不再代表现役链路
    state.audioFault = AudioFault.NONE
    val natural = reason == EntryChangeReason.NATURAL
    // 自然播完计一次完整播放；手动切歌不计
    // 须先记录，此刻 currentTrack 仍是上一首
    if (natural) {
        state.currentTrack?.id?.let { state.recordPlayed(it) }
    }
    if (natural && state.sleepTimer.stopAfterCurrentTrack) {
        // 定时关闭：本曲自然结束即停止
        state.sleepTimer.complete(songFinished = true)
        return
    }
    // 自然切换时消费插队队首，其后按列表顺延
    if (natural && state.playNext.tracks.isNotEmpty()) {
        val queued = state.playNext.consumeFirst() ?: return
        state.syncPlayNextHold()
        val queuedIndex = state.playlist.indexOfFirst { it.id == queued.id }
        if (queuedIndex >= 0) {
            state.playbackScope.launch {
                playTrackAt(
                    state.appContext,
                    state,
                    queuedIndex,
                    clearQueue = false,
                    switchKind = TrackSwitchKind.Next,
                )
            }
            return
        }
    }
    // 待接入队列接管自然接续，避免续播旧来源
    val pendingStart = state.pendingQueueStartIndex
    if (pendingStart != null && state.playlist.isNotEmpty() && natural) {
        state.pendingQueueStartIndex = null
        state.playbackScope.launch {
            playTrackAt(
                state.appContext,
                state,
                pendingStart.coerceIn(0, state.playlist.size - 1),
                clearQueue = false,
                switchKind = TrackSwitchKind.Next,
            )
        }
        return
    }
    val id = mediaId?.toLongOrNull() ?: return
    val index = state.playlist.indexOfFirst { it.id == id }
    if (index >= 0) {
        // 续播锚点：仅归属曲目上消费，避免旧源回调抢先
        val resumePos = if (state.resumeAnchorTrackId == id) {
            state.resumeAnchorPosition.also {
                state.resumeAnchorPosition = -1L
                state.resumeAnchorTrackId = -1L
            }
        } else {
            -1L
        }
        // 播放器自行接续须补记切换类型
        if (state.currentTrack?.id != id) state.beginTrackSwitch(TrackSwitchKind.Next)
        // 自动接续也须起播前落定源位深
        state.recordSourceBitDepthBeforePlayback(state.playlist[index])
        state.currentIndex = index
        state.currentTrack = state.playlist[index]
        // 无缝接续时引擎停在 READY，不会重发状态回调；就绪按引擎现状落定
        state.isPrepared = state.nativeEngine?.playbackState == EnginePlaybackState.READY
        state.currentPosition = if (resumePos > 0L) resumePos else 0L
        state.duration = if (resumePos > 0L) state.playlist[index].duration else 0L
        // 复位进度单调基准
        state.progress.resetMonotonicBaseline()
        // 立即持久化 URI，供冷启动恢复
        state.persistState()
        // 落盘封面与取色，冷启动首帧出图
        state.artworkCache.cacheCurrentCoverAndColor(state.playlist[index])
        // 预读新曲源格式，避免信息条空白
        state.refreshIdleTrackFormatInfo(state.appContext)
        // 预读下一曲容器头：自动接续时配置期就要定档
        val nextIndex = state.nextIndex()
        state.playlist.getOrNull(nextIndex)?.let(state::preloadSourceFormat)
    }
    // 清理未播放的在线曲，避免常驻列表
    state.playlistRemoval.cleanupIdleOnlineTracks()
    // 从引擎校正当前曲目
    state.syncPlaybackState()
}

/** 曲末暂停后的接管：记一次完整播放并消费插队队首 */
fun handleEndOfMediaItem(state: MusicPlaybackState) {
    // 自然播完计一次完整播放
    state.currentTrack?.id?.let { state.recordPlayed(it) }
    if (state.sleepTimer.stopAfterCurrentTrack) {
        state.sleepTimer.complete(songFinished = true)
        return
    }
    val queued = state.playNext.consumeFirst()
    // 先撤下曲末暂停，下一首无缝接续
    state.syncPlayNextHold()
    if (queued == null) {
        state.nativeEngine?.setPlayWhenReady(true)
        return
    }
    val queuedIndex = state.playlist.indexOfFirst { it.id == queued.id }
    if (queuedIndex < 0) {
        state.nativeEngine?.setPlayWhenReady(true)
        return
    }
    state.playbackScope.launch {
        playTrackAt(
            state.appContext,
            state,
            queuedIndex,
            clearQueue = false,
            switchKind = TrackSwitchKind.Next,
        )
    }
}

fun handlePlaybackStateChanged(state: MusicPlaybackState, playbackState: EnginePlaybackState) {
    val engine = state.nativeEngine ?: return
    when (playbackState) {
        EnginePlaybackState.READY -> {
            state.isPrepared = true
            state.progress.ensureTicker()
            state.searchPanel.onPlaybackReady()
            state.syncPlaybackState()
            if (engine.playWhenReady) state.isPlaying = true
        }
        EnginePlaybackState.ENDED -> {
            state.isPlaying = false
            state.currentPosition = state.duration
            // 无切歌回调时兜底计入完整播放，不重复
            state.currentTrack?.id?.let { state.recordPlayed(it) }
            if (state.suppressAutoNext) {
                state.suppressAutoNext = false
                return
            }
            if (state.sleepTimer.stopAfterCurrentTrack) {
                // 定时关闭：曲目播毕停止播放
                state.sleepTimer.complete(songFinished = true)
                return
            }
            val next = state.autoNextIndex()
            if (next >= 0) {
                state.playbackScope.launch {
                    playTrackAt(
                        state.appContext,
                        state,
                        next,
                        clearQueue = false,
                        switchKind = TrackSwitchKind.Next,
                    )
                }
            }
        }
        // 缓冲中无需处理，由 READY/ENDED 驱动
        EnginePlaybackState.BUFFERING -> Unit
        // 拆流即清读：解码器与流规格只对应现役链路
        EnginePlaybackState.IDLE -> state.clearChainReadings()
    }
}

/** 引擎失败：解码/解复用/输出异常经会话上报，先按试播档位重试再收尾 */
fun handlePlayerError(state: MusicPlaybackState, error: Throwable) {
    // 试播逐档：仍有未尝试的档位时换档续试，全部档位不可用才收尾判失败
    if (shouldRetryQualityPlayback(state)) {
        state.searchPanel.qualityRetryJob = state.playbackScope.launch {
            if (!retryQualityPlayback(state)) finishPlaybackFailure(state, error)
        }
        return
    }
    finishPlaybackFailure(state, error)
}

// 仅当前试播曲目自身失败才换档，已切歌则按普通失败处理
private fun shouldRetryQualityPlayback(state: MusicPlaybackState): Boolean {
    if (state.searchPanel.qualityAttempt == null) return false
    val pendingId = state.pendingQualityPlayTrackId ?: return false
    if (state.currentTrack?.id != pendingId) return false
    // 续档解析进行中，重复的失败回调不再触发
    return state.searchPanel.qualityRetryJob?.isActive != true
}

// 播放失败收尾：移除试播曲目、写入失败文案并停表
private fun finishPlaybackFailure(state: MusicPlaybackState, error: Throwable) {
    // 试播失败：移除试播曲目并保留对话框
    state.searchPanel.onPlaybackFailed(state.appContext.getString(CommonR.string.music_panel_quality_failed))
        ?.let(state::removeTrack)
    // 写入可展示的失败文案
    state.errorMsg = state.appContext.getString(R.string.music_panel_play_failed)
    // 面板据此指明断在哪一环
    state.audioFault = audioFaultOf(error)
    state.isPlaying = false
    state.isPrepared = false
    state.progress.stopTicker()
    state.searchPanel.onPlaybackAborted()
    state.suppressAutoNext = true
    state.nativeEngine?.stop()
}

/** 音频轨信息迁移：解码格式、解码器归属与源格式落到播放状态 */
fun handleTracksChanged(
    context: Context,
    audioTrack: EngineAudioTrackInfo?,
    state: MusicPlaybackState,
) {
    val selectedFormat = audioTrack?.selectedFormat
    // 无选中项时取 0 号轨编码，说明不出声原因
    val audioMime = selectedFormat?.mimeType ?: audioTrack?.firstTrackMimeType
    val format = selectedFormat
    // 用引擎回报的当前项定位曲目，避免归属错位
    val currentTrack = audioTrack?.currentToken?.toLongOrNull()
        ?.let { mediaId -> state.playlist.firstOrNull { it.id == mediaId } }
        ?: state.currentTrack
    // 轨未被选中时说明不出声的原因；整组缺失时不动
    if (audioTrack != null && selectedFormat == null && audioMime != null) {
        // 无解码器时不报错，改由错误横幅告知
        val formatName = TrackAudioInfoReader.mimeToFormatName(audioMime) ?: audioMime
        state.errorMsg = context.getString(
            R.string.music_panel_decode_unsupported,
            formatName,
        )
        // 上一曲的解码器名不再对应现役链路
        state.audioDecoderName = null
        state.audioFault = AudioFault.DECODE
    }
    // 本地文件优先用容器头给出的实际码流名，AIFF-C/OGG 等扩展名只说得出容器
    val container = currentTrack?.takeIf { it.isLocalAudioSource }
        ?.let { TrackAudioInfoReader.readContainerFormat(context, it) }
    val fileFormat = container?.codecName
        ?: format?.let { f -> formatDisplayName(currentTrack?.path, f.mimeType) }
    if (format != null) {
        // 采样率/声道取解码实际值，缺失留空
        val decodedSampleRate = format.sampleRate.takeIf { it > 0 }
        // 优先沿用源位深/声道，归属含音源 URI
        val sourceFormat = state.audioSignalPathFormat
            .takeIf {
                state.audioSignalPathTrackId == currentTrack?.id &&
                    state.audioSignalPathSourceUri == currentTrack?.audioUri
            }
        // 容器头为当前源文件的权威值，缺失时才回退链路已记的源位深/声道
        val bitDepth = container?.bitDepth ?: sourceFormat?.bitDepth
        val channels = container?.channels ?: sourceFormat?.channels ?: format.channelCount.takeIf { it > 0 }
        state.audioSignalPathFormat = AudioSignalPathFormat(
            format = fileFormat,
            sampleRate = decodedSampleRate,
            outputRate = decodedSampleRate,
            bitDepth = bitDepth,
            channels = channels,
            // bitrate 单位 bps；VBR 取均值
            bitrate = maxOf(format.bitrate, format.averageBitrate)
                .takeIf { it > 0 }
                ?.let { it / 1000 },
        )
        state.audioSignalPathTrackId = currentTrack?.id
        state.audioSignalPathSourceUri = currentTrack?.audioUri
    }
    // 未给出比特率时异步读取回填（FLAC/VBR 常见）
    if (state.audioSignalPathFormat?.bitrate == null) {
        val track = currentTrack
        state.playbackScope.launch(Dispatchers.IO) {
            if (track != null && track.isLocalAudioSource &&
                state.audioSignalPathTrackId == track.id &&
                state.audioSignalPathSourceUri == track.audioUri
            ) {
                TrackAudioInfoReader.readBitrateKbps(context, track)?.let { bitrate ->
                    if (state.audioSignalPathFormat?.bitrate == null) {
                        state.audioSignalPathFormat = state.audioSignalPathFormat?.copy(bitrate = bitrate)
                    }
                }
            }
        }
    }
}
