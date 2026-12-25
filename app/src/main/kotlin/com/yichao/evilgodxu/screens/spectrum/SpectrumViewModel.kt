package com.yichao.evilgodxu.screens.spectrum

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.data.music.analysis.Spectrogram
import com.yichao.evilgodxu.data.music.analysis.SpectrogramDecoder
import com.yichao.evilgodxu.data.music.playback.format.TrackAudioInfoReader
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.playback.AudioSignalPathFormat
import com.yichao.evilgodxu.data.music.playback.state.MusicPlaybackState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// 曲目容器头与文件体积，用于频谱页信息条
internal data class SpectrumTrackInfo(
    val signalFormat: AudioSignalPathFormat? = null,
    val sizeBytes: Long = 0L,
)

/** 频谱页平台能力出口：容器头读取与整曲解码 */
internal interface SpectrumEnvironment {
    suspend fun readTrackInfo(track: MusicTrack): SpectrumTrackInfo

    suspend fun decode(track: MusicTrack, onProgress: (Float) -> Unit): Spectrogram?
}

internal class AndroidSpectrumEnvironment(private val context: Context) : SpectrumEnvironment {
    override suspend fun readTrackInfo(track: MusicTrack): SpectrumTrackInfo = withContext(Dispatchers.IO) {
        SpectrumTrackInfo(
            signalFormat = TrackAudioInfoReader.readIdleFormat(context, track),
            sizeBytes = TrackAudioInfoReader.readFileSize(context, track) ?: 0L,
        )
    }

    override suspend fun decode(track: MusicTrack, onProgress: (Float) -> Unit): Spectrogram? =
        withContext(Dispatchers.Default) {
            SpectrogramDecoder.decode(track, onProgress)
        }
}

// 进入即全曲分析，随作用域取消
class SpectrumViewModel internal constructor(
    application: Application,
    targetTrack: MusicTrack?,
    private val environment: SpectrumEnvironment,
) : AndroidViewModel(application) {

    constructor(
        application: Application,
        playbackState: MusicPlaybackState,
        trackId: Long,
    ) : this(
        application = application,
        targetTrack = playbackState.playlist.firstOrNull { it.id == trackId }
            ?: playbackState.libraryTracks.firstOrNull { it.id == trackId },
        environment = AndroidSpectrumEnvironment(application),
    )

    private val _uiState = MutableStateFlow(SpectrumUiState())
    val uiState: StateFlow<SpectrumUiState> = _uiState.asStateFlow()

    init {
        if (targetTrack == null || !targetTrack.isLocalAudioSource) {
            // 不可分析：结束加载态
            _uiState.update { it.copy(analyzing = false) }
        } else {
            _uiState.update {
                it.copy(title = targetTrack.title, artist = targetTrack.artist, durationMs = targetTrack.duration)
            }
            loadTrackInfo(targetTrack)
            analyse(targetTrack)
        }
    }

    // 读容器头与元数据，与分析并行
    private fun loadTrackInfo(track: MusicTrack) {
        viewModelScope.launch {
            val info = environment.readTrackInfo(track)
            _uiState.update { it.copy(signalFormat = info.signalFormat, sizeBytes = info.sizeBytes) }
        }
    }

    // 整曲解码成时频矩阵；空即不可分析
    private fun analyse(track: MusicTrack) {
        viewModelScope.launch {
            val spectrogram = environment.decode(track) { progress ->
                _uiState.update { it.copy(progress = progress) }
            }
            _uiState.update { it.copy(analyzing = false, spectrogram = spectrogram) }
        }
    }
}
