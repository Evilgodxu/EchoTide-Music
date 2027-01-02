package com.yichao.evilgodxu.core.data.playback.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.yichao.evilgodxu.core.audio.stream.AudioFault
import com.yichao.evilgodxu.core.audio.stream.AudioStreamSpec
import com.yichao.evilgodxu.core.audio.stream.ExclusiveVolumeScale
import com.yichao.evilgodxu.core.audio.stream.bitDepth
import com.yichao.evilgodxu.core.audio.usb.BitPerfectStatus
import com.yichao.evilgodxu.core.audio.usb.forRoute
import com.yichao.evilgodxu.core.data.playback.format.TrackAudioInfoReader
import com.yichao.evilgodxu.core.model.AudioOutputDevice
import com.yichao.evilgodxu.core.model.AudioSignalPathFormat
import com.yichao.evilgodxu.core.model.MusicTrack
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 播放链路读数：源格式、现役解码器与写出规格、独占成色与异常归属、输出设备条件 */
data class AudioSignalState(
    val audioSignalPathFormat: AudioSignalPathFormat? = null,
    val audioSignalPathTrackId: Long? = null,
    val audioSignalPathSourceUri: String? = null,
    val audioDecoderName: String? = null,
    val audioDecodedSpec: AudioStreamSpec? = null,
    val reportedOutputSpec: AudioStreamSpec? = null,
    val audioFault: AudioFault = AudioFault.NONE,
    val usbExclusiveRoute: Boolean = false,
    val usbExclusiveClaimed: Boolean = false,
    val usbBitPerfectStatus: BitPerfectStatus = BitPerfectStatus.INACTIVE,
    /** 共享输出下是否由应用重采样核搬到主输出采样率 */
    val appResamplingActive: Boolean = false,
    /** 当前输出块是否施加了非满幅响度均衡增益 */
    val volumeGainApplied: Boolean = false,
    val bluetoothOutputConnected: Boolean = false,
    val platformOutputSampleRate: Int? = null,
    /** 独占自持音量档位或刻度区间变化序号，供界面重读刻度 */
    val exclusiveVolumeRevision: Long = 0,
)

/**
 * 播放链路状态：源格式、现役解码器与写出规格、独占成色与异常归属。
 * 只服务格式展示、面板读数与路由判定。
 */
class AudioSignalPathState(
    private val scope: () -> CoroutineScope,
    private val context: () -> Context?,
    private val currentTrack: () -> MusicTrack?,
) {

    private val mutableState = MutableStateFlow(AudioSignalState())

    /** 链路读数变化流，供观察方订阅 */
    val state: StateFlow<AudioSignalState> = mutableState.asStateFlow()

    var audioSignalPathFormat: AudioSignalPathFormat?
        get() = mutableState.value.audioSignalPathFormat
        set(value) { mutableState.update { it.copy(audioSignalPathFormat = value) } }

    // 格式信息所属曲目
    var audioSignalPathTrackId: Long?
        get() = mutableState.value.audioSignalPathTrackId
        set(value) { mutableState.update { it.copy(audioSignalPathTrackId = value) } }

    // 格式所属音源 URI；换源时 ID 不变，须一并判定
    var audioSignalPathSourceUri: String?
        get() = mutableState.value.audioSignalPathSourceUri
        set(value) { mutableState.update { it.copy(audioSignalPathSourceUri = value) } }

    /** 现役解码器名；换曲复用同一解码器时不重复回调，只在拆流时清空 */
    var audioDecoderName: String?
        get() = mutableState.value.audioDecoderName
        set(value) { mutableState.update { it.copy(audioDecoderName = value) } }

    /** 解码输出；拆流前为空 */
    var audioDecodedSpec: AudioStreamSpec?
        get() = mutableState.value.audioDecodedSpec
        set(value) { mutableState.update { it.copy(audioDecodedSpec = value) } }

    /** 输出侧上报的原始规格；采样率是轨道请求值，不是设备输出速率 */
    private var reportedOutputSpec: AudioStreamSpec?
        get() = mutableState.value.reportedOutputSpec
        set(value) { mutableState.update { it.copy(reportedOutputSpec = value) } }

    /** 链路异常归属；换曲即复位 */
    var audioFault: AudioFault
        get() = mutableState.value.audioFault
        set(value) { mutableState.update { it.copy(audioFault = value) } }

    /** 共享输出是否由应用重采样核承担采样率对齐 */
    var appResamplingActive: Boolean
        get() = mutableState.value.appResamplingActive
        set(value) { mutableState.update { it.copy(appResamplingActive = value) } }

    fun recordAppResampling(active: Boolean) {
        appResamplingActive = active
    }

    /** 当前输出块是否已施加响度均衡增益 */
    var volumeGainApplied: Boolean
        get() = mutableState.value.volumeGainApplied
        set(value) { mutableState.update { it.copy(volumeGainApplied = value) } }

    fun recordVolumeGainApplied(applied: Boolean) {
        volumeGainApplied = applied
    }

    /** 拆流后清空链路读数，避免面板展示上一段流的解码器与规格 */
    fun clearChainReadings() {
        mutableState.update {
            it.copy(
                audioDecoderName = null,
                audioDecodedSpec = null,
                reportedOutputSpec = null,
                appResamplingActive = false,
                volumeGainApplied = false,
            )
        }
    }

    fun recordOutputSpec(spec: AudioStreamSpec) {
        reportedOutputSpec = spec
    }

    /** 独占路径是否在承接写出 */
    var usbExclusiveRoute: Boolean
        get() = mutableState.value.usbExclusiveRoute
        set(value) { mutableState.update { it.copy(usbExclusiveRoute = value) } }

    /** 独占是否已接管设备；音量归属以此为准，不等路由成立 */
    var usbExclusiveClaimed: Boolean
        get() = mutableState.value.usbExclusiveClaimed
        set(value) { mutableState.update { it.copy(usbExclusiveClaimed = value) } }

    /** 独占写出端最近上报的位完美核验快照；未接独占时由 [bitPerfectStatus] 统一改报共享输出 */
    private var usbBitPerfectStatus: BitPerfectStatus
        get() = mutableState.value.usbBitPerfectStatus
        set(value) { mutableState.update { it.copy(usbBitPerfectStatus = value) } }

    fun recordBitPerfectStatus(status: BitPerfectStatus) {
        usbBitPerfectStatus = status
    }

    /** 对外一致的位完美结论：路由不在独占时一律为未成立，原因是共享输出 */
    val bitPerfectStatus: BitPerfectStatus
        get() = usbBitPerfectStatus.forRoute(usbExclusiveRoute)

    /**
     * 输出规格：编码、位宽、声道取写出侧，采样率在共享模式下换成平台混音输出速率。
     * 共享模式写出轨经 AudioFlinger 重采样后才到设备，独占直写设备，协商档位即真实速率。
     */
    val outputStreamSpec: AudioStreamSpec?
        get() = reportedOutputSpec?.let { spec ->
            if (usbExclusiveRoute) spec else spec.copy(sampleRate = platformOutputSampleRate ?: spec.sampleRate)
        }

    /** 当前输出设备：独占优先，其次蓝牙，其余按扬声器 */
    val outputDevice: AudioOutputDevice
        get() = when {
            usbExclusiveRoute -> AudioOutputDevice.UsbExclusive
            bluetoothOutputConnected -> AudioOutputDevice.Bluetooth
            else -> AudioOutputDevice.Speaker
        }

    /** 蓝牙类输出是否接入；接入即由平台改道，无需应用切换 */
    private var bluetoothOutputConnected: Boolean
        get() = mutableState.value.bluetoothOutputConnected
        set(value) { mutableState.update { it.copy(bluetoothOutputConnected = value) } }

    /** 平台混音输出采样率，即共享模式下重采样后的真实速率；读不到为 null */
    private var platformOutputSampleRate: Int?
        get() = mutableState.value.platformOutputSampleRate
        set(value) { mutableState.update { it.copy(platformOutputSampleRate = value) } }

    private val audioManager: AudioManager? by lazy {
        context()?.getSystemService(AudioManager::class.java)
    }

    // 设备增删同时改变接入标记与混音输出速率
    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
            refreshOutputRouting()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
            refreshOutputRouting()
        }
    }

    init {
        // 回调随进程存活，与链路状态同寿，无需注销
        audioManager?.let { manager ->
            manager.registerAudioDeviceCallback(audioDeviceCallback, Handler(Looper.getMainLooper()))
        }
        refreshOutputRouting()
    }

    private fun refreshOutputRouting() {
        val manager = audioManager
        val bluetooth = manager?.hasBluetoothOutput() == true
        val sampleRate = manager?.let {
            runCatching { it.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() }.getOrNull()
        }?.takeIf { it > 0 }
        mutableState.update {
            it.copy(bluetoothOutputConnected = bluetooth, platformOutputSampleRate = sampleRate)
        }
    }

    /** 独占音量读写入口，由播放服务装配；会话未连上也可用 */
    var exclusiveVolumeStep: (() -> Int)? = null
    var setExclusiveVolumeStep: ((Int) -> Unit)? = null

    /** 可用档位区间，随设备硬件音量能力变化 */
    var exclusiveVolumeMinStep: (() -> Int)? = null
    var exclusiveVolumeMaxStep: (() -> Int)? = null

    /** 独占音量当前刻度快照入口，由播放服务装配；与档位读写同生命周期 */
    var exclusiveVolumeScale: (() -> ExclusiveVolumeScale)? = null

    /** 独占音量档位或刻度区间变化后推进序号，通知观察方重读 */
    fun recordExclusiveVolumeChanged() {
        mutableState.update { it.copy(exclusiveVolumeRevision = it.exclusiveVolumeRevision + 1) }
    }

    /** 格式信息是否对应当前曲目与音源 */
    val isCurrentForCurrentTrack: Boolean
        get() = currentTrack()?.let(::isSourceCurrent) == true

    /** 曲目 id 到源格式：按 id 取位深；三线程读写 */
    private val knownSourceFormats = ConcurrentHashMap<Long, SourceFormat>()

    /** 容器头里的位深与声道 */
    private data class SourceFormat(val bitDepth: Int?, val channels: Int?)

    /** 按 id 取已知源位深；未预读到为 null */
    fun bitDepthOfTrack(trackId: Long): Int? = knownSourceFormats[trackId]?.bitDepth

    /** 预读某曲目容器头入档；只读位深，已入档即跳过 */
    fun preloadSourceFormat(track: MusicTrack) {
        if (knownSourceFormats.containsKey(track.id)) return
        val context = context() ?: return
        scope().launch(Dispatchers.IO) {
            val container = TrackAudioInfoReader.readContainerFormat(context, track) ?: return@launch
            rememberSourceFormat(track.id, container.bitDepth, container.channels)
        }
    }

    // 只在读到位深时入档，避免挡住后续补齐
    private fun rememberSourceFormat(trackId: Long?, bitDepth: Int?, channels: Int?) {
        if (trackId == null || bitDepth == null || bitDepth <= 0) return
        knownSourceFormats[trackId] = SourceFormat(bitDepth, channels)
    }

    /** 起播前落定源位深与声道，供解码前展示；已归属则跳过 */
    fun recordSourceBitDepthBeforePlayback(track: MusicTrack) {
        val context = context() ?: return
        if (isSourceCurrent(track)) return
        // 已预读过就沿用，不再读同一容器头
        val container = knownSourceFormats[track.id] ?: run {
            val read = TrackAudioInfoReader.readContainerFormat(context, track) ?: return
            rememberSourceFormat(track.id, read.bitDepth, read.channels)
            SourceFormat(read.bitDepth, read.channels)
        }
        audioSignalPathFormat = AudioSignalPathFormat(
            format = null,
            sampleRate = null,
            outputRate = null,
            bitDepth = container.bitDepth,
            channels = container.channels,
            bitrate = null,
        )
        audioSignalPathTrackId = track.id
        audioSignalPathSourceUri = track.audioUri
    }

    // 未播放时预读当前曲目格式，供信息条展示
    fun refreshIdleTrackFormatInfo(context: Context) {
        val track = currentTrack() ?: return
        if (isCompleteFor(track)) return
        scope().launch(Dispatchers.IO) {
            val info = TrackAudioInfoReader.readIdleFormat(context, track) ?: return@launch
            // 读盘期间换曲或换源即丢弃结果，避免旧源覆盖新链路
            val current = currentTrack() ?: return@launch
            if (current.id != track.id || current.audioUri != track.audioUri || isCompleteFor(track)) return@launch
            rememberSourceFormat(track.id, info.bitDepth, info.channels)
            audioSignalPathFormat = info
            audioSignalPathTrackId = track.id
            audioSignalPathSourceUri = track.audioUri
        }
    }

    /** 音源文件被替换：作废按 id 缓存的源位深；旧源仍占用当前链路时清掉旧读数，待新源打开后重填 */
    fun onTrackSourceReplaced(track: MusicTrack) {
        knownSourceFormats.remove(track.id)
        if (currentTrack()?.id != track.id) return
        // 链路已归属新源则不打断新读数
        if (audioSignalPathTrackId == track.id && audioSignalPathSourceUri == track.audioUri) return
        audioSignalPathFormat = null
        audioSignalPathTrackId = null
        audioSignalPathSourceUri = null
        clearChainReadings()
    }

    // 缓存完成后以本地文件补齐格式信息
    fun refreshTrackFormatInfoFromLocal(context: Context) {
        val track = currentTrack() ?: return
        if (!track.isLocalAudioSource) return
        scope().launch(Dispatchers.IO) {
            val info = TrackAudioInfoReader.readIdleFormat(context, track) ?: return@launch
            if (currentTrack()?.id == track.id) {
                rememberSourceFormat(track.id, info.bitDepth, info.channels)
                audioSignalPathFormat = info
                audioSignalPathTrackId = track.id
                audioSignalPathSourceUri = track.audioUri
            }
        }
    }

    // 回前台校正音频信息，错配则重读
    fun reconcileTrackFormatInfo(context: Context) {
        val track = currentTrack() ?: return
        if (isSourceCurrent(track)) return
        audioSignalPathFormat = null
        audioSignalPathTrackId = null
        audioSignalPathSourceUri = null
        refreshIdleTrackFormatInfo(context)
    }

    // 格式信息是否属于当前曲目与音源
    private fun isSourceCurrent(track: MusicTrack): Boolean =
        audioSignalPathTrackId == track.id && audioSignalPathSourceUri == track.audioUri

    // 可用记录须归属正确且格式齐全；仅预置位深时不可当最新
    private fun isCompleteFor(track: MusicTrack): Boolean =
        isSourceCurrent(track) &&
            audioSignalPathFormat?.let { it.format != null && it.sampleRate != null } == true
}

// 蓝牙类输出：A2DP、SCO 与 LE Audio
private val BLUETOOTH_OUTPUT_TYPES = setOf(
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_BLE_SPEAKER,
)

private fun AudioManager.hasBluetoothOutput(): Boolean =
    getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in BLUETOOTH_OUTPUT_TYPES }
