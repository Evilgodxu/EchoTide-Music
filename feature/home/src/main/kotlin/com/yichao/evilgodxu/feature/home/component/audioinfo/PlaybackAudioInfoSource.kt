package com.yichao.evilgodxu.feature.home.component.audioinfo

import android.content.Context
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.ui.observeSnapshot
import com.yichao.evilgodxu.feature.home.component.player.VolumeScale
import com.yichao.evilgodxu.feature.home.component.player.VolumeScaleController
import com.yichao.evilgodxu.feature.home.component.player.toStreamSpec
import kotlinx.coroutines.flow.Flow

// 链路读数与定时读数已由数据层状态流承载，经 observeSnapshot 转成数据流供 ViewModel 消费
internal class PlaybackAudioInfoSource(
    private val playbackState: MusicPlaybackState,
    context: Context,
) : AudioInfoSource {

    private val volumeController = VolumeScaleController(context, playbackState)

    override fun snapshot(): AudioInfoUiState = AudioInfoUiState(
        decoderName = playbackState.audioDecoderName,
        // 只认归属当前曲目与音源的源格式
        sourceSpec = playbackState.audioSignalPathFormat
            ?.takeIf { playbackState.isAudioSignalPathCurrent }
            ?.toStreamSpec(),
        decodedSpec = playbackState.audioDecodedSpec,
        outputSpec = playbackState.audioOutputSpec,
        // 独占不经应用重采样，路由切到独占后旧标记也不再成立
        appResamplingActive = !playbackState.usbExclusiveRoute && playbackState.appResamplingActive,
        usbExclusiveRoute = playbackState.usbExclusiveRoute,
        usbExclusiveClaimed = playbackState.usbExclusiveClaimed,
        bitPerfect = playbackState.bitPerfectStatus,
        volumeGainApplied = playbackState.volumeGainApplied,
        isPlaying = playbackState.isPlaying,
        isPrepared = playbackState.isPrepared,
        fault = playbackState.audioFault,
        timerRemainingMinutes = playbackState.timerRemaining,
    )

    override fun observe(): Flow<AudioInfoUiState> = observeSnapshot(playbackState.stateFlow, 
        playbackState.audioSignalState,
        playbackState.sleepTimerState,
    ) { snapshot() }

    override fun readVolumeScale(): VolumeScale = volumeController.read()

    override fun writeVolumeLevel(step: Int) {
        volumeController.write(step)
    }
}
