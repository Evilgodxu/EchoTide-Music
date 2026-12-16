package com.yichao.evilgodxu.service

import android.content.Intent
import android.view.KeyEvent
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.compose.runtime.snapshotFlow
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.yichao.evilgodxu.App
import com.yichao.evilgodxu.data.music.playback.AudioFault
import com.yichao.evilgodxu.data.music.playback.AudioStreamSpec
import com.yichao.evilgodxu.data.music.playback.ExclusiveVolume
import com.yichao.evilgodxu.data.music.playback.ExclusiveVolumePlayer
import com.yichao.evilgodxu.data.music.playback.MusicPlaybackState
import com.yichao.evilgodxu.data.music.playback.TrackSwitchKind
import com.yichao.evilgodxu.data.music.playback.engine.EngineAudioTrackInfo
import com.yichao.evilgodxu.data.music.playback.engine.EngineListener
import com.yichao.evilgodxu.data.music.playback.engine.EnginePlaybackState
import com.yichao.evilgodxu.data.music.playback.engine.NativePlaybackEngine
import com.yichao.evilgodxu.data.music.playback.engine.PlayWhenReadyChangeReason
import com.yichao.evilgodxu.data.music.playback.handleEndOfMediaItem
import com.yichao.evilgodxu.data.music.playback.handleTracksChanged
import com.yichao.evilgodxu.data.music.playback.playTrackAt
import com.yichao.evilgodxu.data.music.playback.usb.UsbExclusiveDac
import com.yichao.evilgodxu.data.music.playback.usb.UsbExclusiveOutput
import com.yichao.evilgodxu.data.music.playback.usb.UsbExclusiveState
import com.yichao.evilgodxu.data.settings.exclusiveVolumeUnitsFlow
import com.yichao.evilgodxu.data.settings.saveExclusiveVolumeUnits
import com.yichao.evilgodxu.data.settings.usbExclusiveOutputModeFlow
import com.yichao.evilgodxu.data.settings.volumeGainEnabledFlow
import com.yichao.evilgodxu.log.CrashLogManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@OptIn(UnstableApi::class)
class MusicPlaybackService : MediaSessionService() {
    /** 播放引擎：自研核心装配，应用侧操作与系统会话视图都出自这里 */
    private lateinit var engine: NativePlaybackEngine
    // 服务由系统创建，经 Application 取单例
    private val playbackState: MusicPlaybackState
        get() = (application as App).container.playbackState
    private var mediaSession: MediaSession? = null
    private lateinit var audioManager: AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null
    /** USB 独占：接口收归本应用 */
    private lateinit var usbExclusiveOutput: UsbExclusiveOutput
    /** 交还设备期间先让路由离开独占端，再放手设备 */
    @Volatile
    private var exclusiveReleasePending = false
    /** 独占路径的自持音量：绕开混音器，音量键经会话落到此处 */
    private val exclusiveVolume = ExclusiveVolume()

    /** 把自持音量接到会话，独占期间音量键归应用 */
    private lateinit var exclusiveVolumePlayer: ExclusiveVolumePlayer

    /** 音量落盘的延时任务：合并长按的连续改档 */
    private var persistVolumeJob: Job? = null

    /** 自实现播放通知：展示与前台状态都归它接管 */
    private lateinit var notification: PlaybackNotification

    /** 硬件音量写入串行化：连续改档时保证最后一次生效 */
    private val volumeWriteMutex = Mutex()
    // 引擎与 AudioTrack 仅在主线程访问
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** 失焦前是否在播放：恢复后据此续播 */
    private var resumeAfterFocusLoss = false
    /** 是否在一轮失焦中：避免后续失焦覆盖播放意图 */
    private var focusLossActive = false
    private val audioFocusHandler = Handler(Looper.getMainLooper())

    /** 抢占焦点时暂停，恢复后按需续播 */
    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                focusLossActive = false
                // 先收回解码器再续播，否则开头会走平台路径
                reclaimExclusiveDevice()
                if (resumeAfterFocusLoss) {
                    resumeAfterFocusLoss = false
                    engine.setPlayWhenReady(true)
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                focusLossActive = false
                resumeAfterFocusLoss = false
                engine.pause()
                releaseExclusiveDevice()
                abandonAudioFocus()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                // 只在首次失焦记播放意图，避免被前次暂停态覆盖
                val firstLossInRound = !focusLossActive
                if (firstLossInRound) {
                    resumeAfterFocusLoss = engine.isPlaying
                    focusLossActive = true
                }
                engine.pause()
                // 让出设备也只做一次，避免反复解绑
                if (firstLossInRound) releaseExclusiveDevice()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(AudioManager::class.java)
        notification = PlaybackNotification(this, serviceScope) { mediaSession?.platformToken }
        notification.createChannel()
        // 自研核心：过渡计划按条目读增益标签，共享/独占写出端由路由二选一，全部线程由运行时托管
        engine = NativePlaybackEngine(
            context = this,
            gainEnabled = { playbackState.volumeGainSwitchOn },
            trackOf = { mediaId ->
                playbackState.playlist.firstOrNull { it.id.toString() == mediaId }
            },
            exclusiveSession = {
                if (exclusiveReleasePending) null
                else if (::usbExclusiveOutput.isInitialized) usbExclusiveOutput.currentSession()
                else null
            },
            appVolume = { exclusiveVolume.gain() },
            onOutputStreamChanged = { spec -> playbackState.recordOutputSpec(spec) },
            // 独占接不下本曲就交还设备，让共享输出能重新找到它
            onExclusiveUnsupported = {
                serviceScope.launch {
                    if (::usbExclusiveOutput.isInitialized) usbExclusiveOutput.yieldForUnsupportedTrack()
                }
            },
            // 独占写出途中失败：归还设备并记链路异常，余量已由路由改走共享
            onExclusiveFailed = {
                serviceScope.launch {
                    playbackState.audioFault = AudioFault.DEVICE
                    if (::usbExclusiveOutput.isInitialized) usbExclusiveOutput.onStreamFailed()
                }
            },
            onRouteChanged = { exclusive ->
                serviceScope.launch { playbackState.usbExclusiveRoute = exclusive }
            },
        )
        playbackState.onEngineReady(engine)
        // 插队队列非空时停在曲末，由队列决定下一首
        playbackState.playNextHoldChanged = { hold -> engine.setHoldAtItemEnd(hold) }
        playbackState.syncPlayNextHold()
        // 接管期间报远端音量，归还即交还系统
        exclusiveVolumePlayer = ExclusiveVolumePlayer(engine.sessionPlayer, exclusiveVolume) { units ->
            persistExclusiveVolume(units)
            pushExclusiveVolume()
        }
        // 界面音量入口：与音量键同源，含落盘与播报
        playbackState.exclusiveVolumeStep = { exclusiveVolume.currentStep }
        playbackState.setExclusiveVolumeStep = { step -> exclusiveVolumePlayer.setStepFromUi(step) }
        playbackState.exclusiveVolumeMinStep = { exclusiveVolume.currentMinStep }
        playbackState.exclusiveVolumeMaxStep = { exclusiveVolume.currentMaxStep }
        engine.addListener(object : EngineListener {
            override fun onPlayWhenReadyChanged(
                playWhenReady: Boolean,
                reason: PlayWhenReadyChangeReason,
            ) {
                if (playWhenReady) {
                    // 起播即申请焦点，被拒则收回；引擎内置焦点处理已关
                    if (requestAudioFocus()) {
                        // 重新申请焦点无 GAIN 回调，回收设备须挂在此处
                        reclaimExclusiveDevice()
                    } else {
                        engine.pause()
                    }
                } else if (reason == PlayWhenReadyChangeReason.END_OF_MEDIA_ITEM) {
                    // 停在曲末：由插队队列接管下一首
                    handleEndOfMediaItem(playbackState)
                }
                refreshNotification()
            }

            override fun onPlaybackStateChanged(state: EnginePlaybackState) {
                refreshNotification()
            }

            override fun onError(errorCodeName: String, message: String?, cause: Throwable?) {
                // 输出初始化或写入失败只表现为自动暂停，故记日志
                CrashLogManager.logException(
                    "MusicPlaybackService",
                    "播放失败：$errorCodeName，$message",
                    cause,
                )
            }

            override fun onTracksChanged(info: EngineAudioTrackInfo?) {
                handleTracksChanged(applicationContext, info, playbackState)
            }

            // 面板展示现役解码器；跨曲复用不重复回调
            override fun onAudioDecoderInitialized(decoderName: String) {
                playbackState.audioDecoderName = decoderName
            }

            override fun onDecodedSpecChanged(spec: AudioStreamSpec?) {
                playbackState.audioDecodedSpec = spec
            }

            // 起播意图由入口决定，避免 seek 或换列表自动起播
        })
        mediaSession = MediaSession.Builder(this, SkipProxyPlayer(exclusiveVolumePlayer))
            .setSessionActivity(notification.contentIntent)
            .setCallback(sessionCallback)
            .build()
        // 应用不再经控制器绑定服务，会话须显式挂进服务，系统媒体键与外部控制才可达
        mediaSession?.let { addSession(it) }
        // 独占自订阅接入与授权，此处只喂开关；成色不由开关代替
        usbExclusiveOutput = UsbExclusiveOutput(
            context = this,
            onStateChanged = { state ->
                val claimed = state is UsbExclusiveState.Active
                playbackState.usbExclusiveClaimed = claimed
                // 接管即切远端音量；会话状态仅在播放器线程刷新，故投递
                serviceScope.launch { exclusiveVolumePlayer.setRemote(claimed) }
                // 接管一瞬把档位落到设备，避免起播先按设备旧音量出声
                syncExclusiveVolumeHardware(claimed)
                // 成色一变就地改道并回到原位置，否则本曲余下落错端
                serviceScope.launch { engine.refreshOutputRoute(reseek = true) }
            },
        )
        // 开关开着不等于接管成功，成色另由路由上报
        serviceScope.launch {
            usbExclusiveOutputModeFlow().collect { enabled ->
                if (enabled) {
                    usbExclusiveOutput.setEnabled(true)
                } else {
                    // 关闭独占会收走设备：先经路由离开独占端并拆流，再放手设备
                    exclusiveReleasePending = true
                    engine.refreshOutputRoute(reseek = true)
                    usbExclusiveOutput.setEnabled(false)
                    exclusiveReleasePending = false
                }
            }
        }
        // 增益开关落到运行时，施加只在此处
        serviceScope.launch {
            volumeGainEnabledFlow().collect { playbackState.setVolumeGainEnabled(it) }
        }
        // 起播前恢复上次音量
        serviceScope.launch {
            applicationContext.exclusiveVolumeUnitsFlow().first()?.let {
                exclusiveVolumePlayer.restoreUnits(it)
                pushExclusiveVolume()
            }
        }
        // 源位深落定后重算路由；须等格式归属当前曲目
        serviceScope.launch {
            snapshotFlow {
                playbackState.isAudioSignalPathCurrent to playbackState.currentSourceBitDepth
            }
                .distinctUntilChanged()
                .collect { (current, _) ->
                    if (!current) return@collect
                    // 源位深变化只改输出规格，保持在播位置
                    engine.refreshOutputRoute(reseek = true)
                }
        }
        // 曲目与封面版本变化时刷新通知
        serviceScope.launch {
            snapshotFlow { playbackState.currentTrack to playbackState.coverRevision }
                .distinctUntilChanged()
                .collect { refreshNotification() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (::engine.isInitialized) {
            when (intent?.action) {
                PlaybackNotification.ACTION_TOGGLE ->
                    if (engine.playWhenReady) engine.pause() else engine.setPlayWhenReady(true)
                PlaybackNotification.ACTION_PREVIOUS -> handlePreviousTrack()
                PlaybackNotification.ACTION_NEXT -> handleNextTrack()
                PlaybackNotification.ACTION_DISMISS -> if (!isPlaybackInProgress()) stopPlayback()
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    /** 通知唯一刷新入口：状态取自引擎与播放状态，前台条件与前台服务一致 */
    private fun refreshNotification() {
        if (!::notification.isInitialized || !::engine.isInitialized) return
        // 队列尚未落定：推进中保留旧通知，停着则收掉服务
        if (engine.loadedItems.isEmpty()) {
            if (!isPlaybackInProgress()) {
                notification.clear()
                stopSelf()
            }
            return
        }
        notification.update(
            track = playbackState.currentTrack,
            playWhenReady = engine.playWhenReady,
            isPlaying = engine.isPlaying,
            foreground = isPlaybackInProgress(),
            positionMs = engine.currentPositionMs().coerceAtLeast(0L),
            coverRevision = playbackState.coverRevision,
        )
    }

    /** 延时合并长按改档，仅末次落盘；进程被杀只丢最近一次 */
    private fun persistExclusiveVolume(units: Int) {
        persistVolumeJob?.cancel()
        persistVolumeJob = serviceScope.launch {
            delay(VOLUME_PERSIST_DELAY_MS)
            applicationContext.saveExclusiveVolumeUnits(units)
        }
    }

    /**
     * 接管成色变化时同步硬件音量。
     *
     * 控制传输要等设备应答，一律放 IO 线程并与改档写入串行，主线程只做状态刷新。
     * 两侧不同时满幅：接管先写设备、写成功再让软件让位；归还先让软件接回衰减、再抬设备。
     * 顺序反了会有一段「软件 1.0 × 设备 0dB」的窗口，一整个缓冲块的满音量就这么泼出去。
     */
    private fun syncExclusiveVolumeHardware(claimed: Boolean) {
        val dac = if (claimed && ::usbExclusiveOutput.isInitialized) {
            usbExclusiveOutput.currentSession()
        } else {
            null
        }
        if (dac == null) {
            // 已无会话可写：软件立刻接回衰减，设备留在原档也只多不少
            val fellBack = exclusiveVolume.setHardwareRange(null)
            serviceScope.launch { exclusiveVolumePlayer.refreshVolumeRange() }
            if (fellBack) persistExclusiveVolume(exclusiveVolume.currentVolumeUnits)
            return
        }
        serviceScope.launch(Dispatchers.IO) {
            volumeWriteMutex.withLock {
                applyHardwareVolume(dac)
            }
        }
    }

    /** 接管一次：读区间、写设备、写成了才让软件让位；须在 [volumeWriteMutex] 内调用 */
    private suspend fun applyHardwareVolume(dac: UsbExclusiveDac) {
        val range = dac.hardwareVolumeRange()
        if (range != null) {
            val value = exclusiveVolume.previewHardwareValue(range)
            if (dac.setHardwareVolume(value)) {
                // 设备已衰减到位，此刻才把区间交给硬件：中间只会重复衰减，不会突然变响
                val clamped = exclusiveVolume.setHardwareRange(range)
                serviceScope.launch { exclusiveVolumePlayer.refreshVolumeRange() }
                if (clamped) persistExclusiveVolume(exclusiveVolume.currentVolumeUnits)
                return
            }
            // 写不进去就不能假定设备在替我们衰减：抬回满幅，全部交回软件
            dac.setHardwareVolume(range.max)
        }
        val fellBack = exclusiveVolume.setHardwareRange(null)
        serviceScope.launch { exclusiveVolumePlayer.refreshVolumeRange() }
        if (fellBack) persistExclusiveVolume(exclusiveVolume.currentVolumeUnits)
    }

    /**
     * 档位变化后写到设备。
     * 控制传输有超时，故放 IO 线程；写入前重读最新档位，连续改档不会倒着生效。
     */
    private fun pushExclusiveVolume() {
        val dac = if (::usbExclusiveOutput.isInitialized) {
            usbExclusiveOutput.currentSession()
        } else {
            null
        }
        if (dac == null || exclusiveVolume.hardwareValue() == null) return
        serviceScope.launch(Dispatchers.IO) {
            volumeWriteMutex.withLock {
                val value = exclusiveVolume.hardwareValue() ?: return@withLock
                // 写失败就改回全数字衰减：宁可多衰减，也不能让设备停在旧的高音量上
                if (!dac.setHardwareVolume(value)) {
                    exclusiveVolume.setHardwareRange(null)
                    serviceScope.launch { exclusiveVolumePlayer.refreshVolumeRange() }
                }
            }
        }
    }

    /** 音量落盘合并窗口 */
    private companion object {
        const val VOLUME_PERSIST_DELAY_MS = 500L
    }

    /** 拦截媒体键的上一首/下一首 */
    private val sessionCallback = object : MediaSession.Callback {
        override fun onMediaButtonEvent(
            session: MediaSession,
            controllerInfo: MediaSession.ControllerInfo,
            intent: Intent,
        ): Boolean {
            val keyEvent = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
            if (keyEvent?.action == KeyEvent.ACTION_DOWN) {
                when (keyEvent.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PREVIOUS,
                    KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD -> {
                        handlePreviousTrack()
                        return true
                    }
                    KeyEvent.KEYCODE_MEDIA_NEXT,
                    KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD -> {
                        handleNextTrack()
                        return true
                    }
                }
            }
            return super.onMediaButtonEvent(session, controllerInfo, intent)
        }
    }

    /** 会话播放器包装：切歌走应用逻辑，而非回到曲首 */
    private inner class SkipProxyPlayer(player: Player) : ForwardingPlayer(player) {
        override fun seekToPrevious() {
            handlePreviousTrack()
        }

        override fun seekToPreviousMediaItem() {
            handlePreviousTrack()
        }

        override fun seekToNext() {
            handleNextTrack()
        }

        override fun seekToNextMediaItem() {
            handleNextTrack()
        }
    }

    private fun handlePreviousTrack() {
        val state = playbackState
        if (state.currentTrack != null && state.playlist.isNotEmpty()) {
            val prev = state.previousIndex()
            if (prev >= 0) {
                state.playbackScope.launch {
                    // 媒体键同样传切歌类型，界面据此直接替换
                    playTrackAt(
                        this@MusicPlaybackService,
                        state,
                        prev,
                        switchKind = TrackSwitchKind.Previous,
                    )
                }
            }
        }
    }

    private fun handleNextTrack() {
        val state = playbackState
        if (state.currentTrack != null && state.playlist.isNotEmpty()) {
            val next = state.nextIndex()
            if (next >= 0) {
                state.playbackScope.launch {
                    // 下一曲同样按有方向切歌
                    playTrackAt(
                        this@MusicPlaybackService,
                        state,
                        next,
                        switchKind = TrackSwitchKind.Next,
                    )
                }
            }
        }
    }

    private fun requestAudioFocus(): Boolean {
        val request = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            // 独占期间压低音量会破坏子槽，故 duck 时暂停
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener(audioFocusListener, audioFocusHandler)
            .build()
            .also { audioFocusRequest = it }
        return audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonAudioFocus() {
        audioFocusRequest?.let { request ->
            audioManager.abandonAudioFocusRequest(request)
            audioFocusRequest = null
        }
    }

    /** 失焦归还解码器：继续持有会卡住系统音频栈 */
    private fun releaseExclusiveDevice() {
        if (!::usbExclusiveOutput.isInitialized) return
        // 先让路由离开独占端并拆流，再归还设备
        serviceScope.launch {
            exclusiveReleasePending = true
            if (::engine.isInitialized) engine.refreshOutputRoute(reseek = true)
            usbExclusiveOutput.releaseForFocusLoss()
            exclusiveReleasePending = false
        }
    }

    private fun reclaimExclusiveDevice() {
        if (::usbExclusiveOutput.isInitialized) usbExclusiveOutput.reclaimAfterFocusLoss()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    /** 任务被移除时只保留仍在推进的播放，其余直接收服务 */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!isPlaybackInProgress()) stopPlayback()
    }

    /** 通知由本服务自实现：不调用父类，media3 通知链不会启动 */
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        refreshNotification()
    }

    // playWhenReady 或缓冲中即会话推进
    private fun isPlaybackInProgress(): Boolean =
        engine.playWhenReady || engine.playbackState == EnginePlaybackState.BUFFERING

    fun stopPlayback() {
        abandonAudioFocus()
        engine.stop()
        if (::notification.isInitialized) notification.clear()
        mediaSession?.let { removeSession(it) }
        mediaSession?.release()
        mediaSession = null
        stopSelf()
    }

    override fun onDestroy() {
        abandonAudioFocus()
        serviceScope.cancel()
        // 独占必须显式归还，否则内核驱动一直解绑
        if (::usbExclusiveOutput.isInitialized) usbExclusiveOutput.close()
        // 音量入口随服务失效，避免读到已释放播放器
        playbackState.exclusiveVolumeStep = null
        playbackState.setExclusiveVolumeStep = null
        playbackState.exclusiveVolumeMinStep = null
        playbackState.exclusiveVolumeMaxStep = null
        if (::notification.isInitialized) notification.clear()
        mediaSession?.let { removeSession(it) }
        mediaSession?.release()
        mediaSession = null
        engine.release()
        playbackState.onEngineReleased()
        super.onDestroy()
    }
}
