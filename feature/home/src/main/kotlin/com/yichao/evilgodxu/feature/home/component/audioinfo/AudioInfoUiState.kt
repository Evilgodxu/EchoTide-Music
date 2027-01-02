package com.yichao.evilgodxu.feature.home.component.audioinfo

import androidx.compose.runtime.Immutable
import com.yichao.evilgodxu.core.audio.stream.AudioFault
import com.yichao.evilgodxu.core.audio.stream.AudioStreamSpec
import com.yichao.evilgodxu.core.audio.usb.BitPerfectStatus
import com.yichao.evilgodxu.feature.home.component.player.VolumeScale

/** 播放面板的界面快照：链路读数、定时与音量刻度，面板按此渲染 */
@Immutable
internal data class AudioInfoUiState(
    val decoderName: String? = null,
    // 归属当前曲目与音源的源格式，不符时为 null
    val sourceSpec: AudioStreamSpec? = null,
    val decodedSpec: AudioStreamSpec? = null,
    val outputSpec: AudioStreamSpec? = null,
    // 共享输出下源率与主输出率不同、由应用重采样核搬到主输出率
    val appResamplingActive: Boolean = false,
    val usbExclusiveRoute: Boolean = false,
    // 独占是否已接管设备，变更后音量刻度须重读
    val usbExclusiveClaimed: Boolean = false,
    val bitPerfect: BitPerfectStatus = BitPerfectStatus.INACTIVE,
    // 当前输出块是否已施加响度均衡增益
    val volumeGainApplied: Boolean = false,
    val isPlaying: Boolean = false,
    val isPrepared: Boolean = false,
    val fault: AudioFault = AudioFault.NONE,
    val timerRemainingMinutes: Int = 0,
    // 音量滑条刻度，创建时与打开面板时读取
    val volumeScale: VolumeScale? = null,
)
