package com.yichao.evilgodxu.feature.home.component.audioinfo

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.ui.observeSnapshot
import com.yichao.evilgodxu.feature.home.component.player.VolumeScale
import com.yichao.evilgodxu.feature.home.component.player.VolumeScaleController
import com.yichao.evilgodxu.feature.home.component.player.toStreamSpec
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

// 系统媒体音量变化仅在进程内广播，用字面量避开非公开常量
private const val SYSTEM_VOLUME_CHANGED_ACTION = "android.media.VOLUME_CHANGED_ACTION"

// 链路读数与定时读数已由数据层状态流承载，经 observeSnapshot 转成数据流供 ViewModel 消费
internal class PlaybackAudioInfoSource(
    private val playbackState: MusicPlaybackState,
    context: Context,
) : AudioInfoSource {

    private val appContext = context.applicationContext
    private val volumeController = VolumeScaleController(appContext, playbackState)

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

    // 系统音量没有公开监听接口，平台以广播通知变化；独占音量由服务推进链路状态序号
    override fun observeVolumeChanges(): Flow<Unit> = merge(
        systemVolumeChanges(),
        exclusiveVolumeChanges(),
    )

    private fun systemVolumeChanges(): Flow<Unit> = callbackFlow {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                trySend(Unit)
            }
        }
        ContextCompat.registerReceiver(
            appContext,
            receiver,
            IntentFilter(SYSTEM_VOLUME_CHANGED_ACTION),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        awaitClose { appContext.unregisterReceiver(receiver) }
    }

    private fun exclusiveVolumeChanges(): Flow<Unit> = playbackState.audioSignalState
        .map { it.usbExclusiveClaimed to it.exclusiveVolumeRevision }
        .distinctUntilChanged()
        .map { }

    override fun readVolumeScale(): VolumeScale = volumeController.read()

    override fun writeVolumeLevel(step: Int) {
        volumeController.write(step)
    }
}
