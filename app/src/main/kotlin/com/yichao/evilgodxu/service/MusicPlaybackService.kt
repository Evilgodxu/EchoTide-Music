package com.yichao.evilgodxu.service

import android.app.Service
import android.content.Intent
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.yichao.evilgodxu.App
import com.yichao.evilgodxu.core.audio.stream.AudioFault
import com.yichao.evilgodxu.core.audio.stream.AudioStreamSpec
import com.yichao.evilgodxu.core.audio.stream.ExclusiveVolume
import com.yichao.evilgodxu.core.audio.usb.UsbExclusiveDac
import com.yichao.evilgodxu.core.audio.usb.UsbExclusiveOutput
import com.yichao.evilgodxu.core.audio.usb.UsbExclusiveState
import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.data.playback.engine.EngineAudioTrackInfo
import com.yichao.evilgodxu.core.data.playback.engine.EngineListener
import com.yichao.evilgodxu.core.data.playback.engine.EnginePlaybackState
import com.yichao.evilgodxu.core.data.playback.engine.NativePlaybackEngine
import com.yichao.evilgodxu.core.data.playback.engine.PlayWhenReadyChangeReason
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.playback.state.handleEndOfMediaItem
import com.yichao.evilgodxu.core.data.playback.state.handleTracksChanged
import com.yichao.evilgodxu.core.data.playback.state.playTrackAt
import com.yichao.evilgodxu.core.data.settings.autoTransitionEnabledFlow
import com.yichao.evilgodxu.core.data.settings.exclusiveDigitalVolumeUnitsFlow
import com.yichao.evilgodxu.core.data.settings.exclusiveHardwareVolumeUnitsFlow
import com.yichao.evilgodxu.core.data.settings.saveExclusiveDigitalVolumeUnits
import com.yichao.evilgodxu.core.data.settings.saveExclusiveHardwareVolumeUnits
import com.yichao.evilgodxu.core.data.settings.saveUsbExclusiveHardwareVolumeTouched
import com.yichao.evilgodxu.core.data.settings.usbExclusiveOutputModeFlow
import com.yichao.evilgodxu.core.data.settings.volumeGainEnabledFlow
import com.yichao.evilgodxu.core.model.TrackSwitchKind
import com.yichao.evilgodxu.core.ui.observeSnapshot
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

class MusicPlaybackService : Service() {
    /** 播放引擎：自研核心装配，应用侧操作与系统会话视图都出自这里 */
    private lateinit var engine: NativePlaybackEngine
    // 服务由系统创建，经 Application 取单例
    private val playbackState: MusicPlaybackState
        get() = (application as App).container.playbackState
    private var mediaSession: PlaybackMediaSession? = null
    private lateinit var audioManager: AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null
    /** USB 独占：接口收归本应用 */
    private lateinit var usbExclusiveOutput: UsbExclusiveOutput
    /** 交还设备期间先让路由离开独占端，再放手设备 */
    @Volatile
    private var exclusiveReleasePending = false
    /** 独占路径的自持音量：绕开混音器，音量键经会话落到此处 */
    private val exclusiveVolume = ExclusiveVolume()
    /** 独占接管期间会话切到远端音量通道 */
    private var remoteVolumeActive = false

    /** 音量落盘的延时任务：合并长按的连续改档 */
    private var persistVolumeJob: Job? = null

    /** 自实现播放通知：展示与前台状态都归它接管 */
    private lateinit var notification: PlaybackNotification
    /** 准备阶段占位超时清理，避免异常启动后长期挂着空服务 */
    private var preparingTimeoutJob: Job? = null
    /** 主动停播或销毁后不再刷新通知，防止引擎释放回调把通知重新挂出来 */
    private var shuttingDown = false

    /** 硬件音量写入串行化：连续改档时保证最后一次生效 */
    private val volumeWriteMutex = Mutex()
    // 引擎与 AudioTrack 仅在主线程访问
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** 失焦前是否在播放：恢复后据此续播 */
    private var resumeAfterFocusLoss = false
    /** 是否在一轮失焦中：避免后续失焦覆盖播放意图 */
    private var focusLossActive = false
    /** 当前这轮暂停由失焦发起：暂停回调据此区分用户暂停 */
    private var pausingForFocusLoss = false
    /** 独占模式开关：开启后彻底退出焦点体系，播放不受任何外部打断 */
    private var exclusiveModeActive = false
    private val audioFocusHandler = Handler(Looper.getMainLooper())

    /** 抢占焦点时暂停，恢复后按需续播 */
    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        // 独占模式不持焦点：切换瞬间残留的回调不得触发暂停或归还设备
        if (exclusiveModeActive) return@OnAudioFocusChangeListener
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                focusLossActive = false
                // 先收回解码器再续播，否则开头会走平台路径
                reclaimExclusiveDevice()
                if (resumeAfterFocusLoss) {
                    // 意图留到真正起播才消费：短暂 GAIN 后又失焦时不会被覆盖
                    engine.setPlayWhenReady(true)
                }
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                focusLossActive = false
                resumeAfterFocusLoss = false
                // 引擎状态经主线程回调异步到达，不依赖此刻 playWhenReady 判定暂停来路
                pausingForFocusLoss = true
                engine.pause()
                releaseExclusiveDevice()
                abandonAudioFocus()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                // 只在首次失焦记播放意图，避免被前次暂停态覆盖
                val firstLossInRound = !focusLossActive
                if (firstLossInRound) {
                    // 按起播意图判续播：缓冲中或刚恢复还没 READY 时也算想播
                    if (engine.isPlaying || engine.playWhenReady) resumeAfterFocusLoss = true
                    focusLossActive = true
                }
                pausingForFocusLoss = true
                engine.pause()
                // 让出设备也只做一次，避免反复解绑
                if (firstLossInRound) releaseExclusiveDevice()
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(AudioManager::class.java)
        notification = PlaybackNotification(this, serviceScope) { mediaSession?.token }
        notification.createChannel()
        // 服务可能由后台 startForegroundService 拉起，创建后立刻占住前台资格；
        // 等曲目装载完再申请会被系统以 mAllowStartForeground=false 拒绝，服务退化成后台随后被杀
        notification.enterForegroundPlaceholder()
        // 自研核心：过渡计划按条目读增益标签，共享/独占写出端由路由二选一，全部线程由运行时托管
        engine = NativePlaybackEngine(
            context = this,
            gainEnabled = { playbackState.volumeGainSwitchOn },
            autoTransitionEnabled = { playbackState.autoTransitionSwitchOn },
            autoTransitionContextAllowed = {
                !playbackState.sleepTimer.stopAfterCurrentTrack &&
                    playbackState.pendingQueueStartIndex == null
            },
            onAutoMixActiveChanged = { active -> playbackState.setAutoMixingActive(active) },
            onAutoMixPreviewChanged = { entry ->
                playbackState.setAutoMixPreviewTrack(entry?.let { playbackState.trackForMediaId(it.mediaId) })
            },
            onAutoMixHintChanged = { active -> playbackState.setAutoMixHintLead(active) },
            trackOf = { mediaId -> playbackState.trackForMediaId(mediaId) },
            mixProfileStore = (application as App).container.mixProfileStore,
            exclusiveSession = {
                if (exclusiveReleasePending) null
                else if (::usbExclusiveOutput.isInitialized) usbExclusiveOutput.currentSession()
                else null
            },
            appVolume = { exclusiveVolume.softwareGain() },
            hardwareVolumeControlled = { exclusiveVolume.isHardwareControlled },
            onOutputStreamChanged = { spec -> playbackState.recordOutputSpec(spec) },
            onAppResamplingChanged = { active -> playbackState.recordAppResampling(active) },
            onBitPerfectStatusChanged = { status ->
                serviceScope.launch { playbackState.recordBitPerfectStatus(status) }
            },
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
            onSessionChanged = ::refreshSession,
            // 路由离开独占端并拆流后立刻交还设备：赶在平台输出建立之前，失焦时也不例外
            onExclusiveStopped = {
                if (::usbExclusiveOutput.isInitialized) usbExclusiveOutput.releaseForFocusLoss()
            },
        )
        playbackState.onEngineReady(engine)
        preparingTimeoutJob = serviceScope.launch {
            delay(PREPARE_TIMEOUT_MS)
            if (!shuttingDown && engine.loadedItems.isEmpty()) stopPlayback()
        }
        // 插队队列非空时停在曲末，由队列决定下一首
        playbackState.playNextHoldChanged = { hold -> engine.setHoldAtItemEnd(hold) }
        playbackState.syncPlayNextHold()
        // 界面音量入口：与音量键同源，含落盘与播报
        playbackState.exclusiveVolumeStep = { exclusiveVolume.currentStep }
        playbackState.setExclusiveVolumeStep = { step -> applyExclusiveStep(step) }
        playbackState.exclusiveVolumeMinStep = { exclusiveVolume.currentMinStep }
        playbackState.exclusiveVolumeMaxStep = { exclusiveVolume.currentMaxStep }
        playbackState.exclusiveVolumeScale = { exclusiveVolume.scale() }
        engine.addListener(object : EngineListener {
            override fun onPlayWhenReadyChanged(
                playWhenReady: Boolean,
                reason: PlayWhenReadyChangeReason,
            ) {
                if (playWhenReady) {
                    if (focusLossActive) {
                        // 失焦期间不起播：此刻重新申请会顶掉临时占着焦点的应用（通话中则被系统拒绝）
                        pausingForFocusLoss = true
                        engine.pause()
                    } else if (exclusiveModeActive) {
                        // 独占模式不占焦点：起播只负责收回设备，来电等打断一律不认
                        reclaimExclusiveDevice()
                    } else if (requestAudioFocus()) {
                        // 重新申请焦点无 GAIN 回调，回收设备须挂在此处
                        reclaimExclusiveDevice()
                    } else {
                        // 焦点被拒（如通话中）：这次暂停不算用户意图，不丢续播意图
                        pausingForFocusLoss = true
                        engine.pause()
                    }
                } else {
                    if (pausingForFocusLoss) {
                        pausingForFocusLoss = false
                    } else if (!focusLossActive) {
                        // 非失焦引起的暂停（用户暂停、曲末）取消自动续播
                        resumeAfterFocusLoss = false
                    }
                    if (reason == PlayWhenReadyChangeReason.END_OF_MEDIA_ITEM) {
                        // 停在曲末：由插队队列接管下一首
                        handleEndOfMediaItem(playbackState)
                    }
                }
                refreshNotification()
            }

            override fun onPlaybackStateChanged(state: EnginePlaybackState) {
                // 真正出声后才消费续播意图；下一轮失焦再按当下起播意图记录
                if (state == EnginePlaybackState.READY && engine.playWhenReady && !focusLossActive) {
                    resumeAfterFocusLoss = false
                }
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
        mediaSession = PlaybackMediaSession(
            service = this,
            contentIntent = notification.contentIntent,
            onPlay = { engine.setPlayWhenReady(true) },
            onPause = { engine.pause() },
            onStop = { engine.stop() },
            onSeekTo = { positionMs ->
                serviceScope.launch { engine.seekToMs(positionMs) }
            },
            onSkipToNext = ::handleNextTrack,
            onSkipToPrevious = ::handlePreviousTrack,
        )
        mediaSession?.start()
        refreshSession()
        // 独占自订阅接入与授权，此处只喂开关；成色不由开关代替
        usbExclusiveOutput = UsbExclusiveOutput(
            context = this,
            onStateChanged = { state ->
                // 归还可能发生在引擎线程（换路同一趟里），界面与会话操作一律回主线程
                serviceScope.launch {
                    val claimed = state is UsbExclusiveState.Active
                    playbackState.usbExclusiveClaimed = claimed
                    // 接管即切远端音量；归还即交还系统
                    setRemoteVolume(claimed)
                    // 接管一瞬把档位落到设备，避免起播先按设备旧音量出声
                    syncExclusiveVolumeHardware(claimed)
                    // 成色一变就地改道并回到原位置，否则本曲余下落错端
                    serviceScope.launch { engine.refreshOutputRoute(reseek = true) }
                }
            },
            // 取设备会解绑内核驱动：先在同一趟里停住平台输出并改道，免得系统把仍在播的共享轨道改道到扬声器
            beforeClaim = { claim ->
                val running = if (::engine.isInitialized) engine else null
                if (running == null) {
                    claim()
                } else {
                    serviceScope.launch {
                        runCatching { running.takeoverExclusive(claim, reseek = true) }
                            .onFailure {
                                CrashLogManager.logException("MusicPlaybackService", "独占接管换路失败", it)
                                // 换路没走成就至少完成取设备，后续由成色回调按原路径刷新路由
                                claim()
                            }
                    }
                }
            },
        )
        // 开关开着不等于接管成功，成色另由路由上报
        serviceScope.launch {
            usbExclusiveOutputModeFlow().collect { enabled ->
                setExclusiveMode(enabled)
                if (enabled) {
                    usbExclusiveOutput.setEnabled(true)
                } else {
                    // 关闭独占会收走设备：先经路由离开独占端并拆流，再放手设备
                    exclusiveReleasePending = true
                    try {
                        runCatching { engine.refreshOutputRoute(reseek = true) }
                            .onFailure { CrashLogManager.logException("MusicPlaybackService", "关闭独占换路失败", it) }
                        usbExclusiveOutput.setEnabled(false)
                    } finally {
                        exclusiveReleasePending = false
                    }
                }
            }
        }
        // 增益开关落到运行时，施加只在此处
        serviceScope.launch {
            volumeGainEnabledFlow().collect { playbackState.setVolumeGainEnabled(it) }
        }
        serviceScope.launch {
            applicationContext.autoTransitionEnabledFlow().collect { playbackState.setAutoTransitionEnabled(it) }
        }
        // 起播前恢复数字与硬件音量设置；两者独立，互斥由当前输出模式决定
        serviceScope.launch {
            applicationContext.exclusiveDigitalVolumeUnitsFlow().first()?.let {
                exclusiveVolume.restoreDigitalVolume(it)
            }
            applicationContext.exclusiveHardwareVolumeUnitsFlow().first()?.let {
                exclusiveVolume.restoreHardwareVolumeSetting(it)
            }
            syncRemoteVolume()
            pushExclusiveVolume()
        }
        // 源位深落定后重算路由；须等格式归属当前曲目
        serviceScope.launch {
            observeSnapshot(playbackState.stateFlow, playbackState.audioSignalState) {
                playbackState.isAudioSignalPathCurrent to playbackState.currentSourceBitDepth
            }
                .distinctUntilChanged()
                .collect { (current, _) ->
                    if (!current) return@collect
                    // 源位深变化只改输出规格，保持在播位置
                    engine.refreshOutputRoute(reseek = true)
                }
        }
        // 曲目与封面版本变化时刷新通知与会话元数据
        serviceScope.launch {
            observeSnapshot(playbackState.stateFlow, playbackState.coverRevisionFlow) { playbackState.currentTrack to playbackState.coverRevision }
                .distinctUntilChanged()
                .collect {
                    refreshNotification()
                    refreshSession()
                }
        }
    }

    /** 前台服务自启自停，不提供绑定 */
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        dispatchServiceIntent(intent)
        return super.onStartCommand(intent, flags, startId)
    }

    private fun dispatchServiceIntent(intent: Intent?) {
        if (!::engine.isInitialized) return
        val mediaKey = remoteMediaKeyIntentOf(intent, packageName)?.let {
            remoteMediaKeyOf(it.keyCode, it.action, playbackState.isPlaying || engine.isPlaying, it.repeatCount)
        }
        when (intent?.action) {
            Intent.ACTION_MEDIA_BUTTON -> when (mediaKey) {
                RemoteMediaKey.PLAY -> if (!engine.playWhenReady && engine.loadedItems.isNotEmpty()) engine.setPlayWhenReady(true)
                RemoteMediaKey.PAUSE -> engine.pause()
                RemoteMediaKey.STOP -> engine.stop()
                RemoteMediaKey.TOGGLE -> if (engine.playWhenReady) engine.pause() else engine.setPlayWhenReady(true)
                RemoteMediaKey.NEXT -> if (engine.loadedItems.isNotEmpty()) handleNextTrack()
                RemoteMediaKey.PREVIOUS -> if (engine.loadedItems.isNotEmpty()) handlePreviousTrack()
                RemoteMediaKey.SEEK_FORWARD, RemoteMediaKey.SEEK_BACKWARD -> {
                    val delta = if (mediaKey == RemoteMediaKey.SEEK_FORWARD) 10_000L else -10_000L
                    val target = (engine.currentPositionMs() + delta).coerceAtLeast(0L)
                    serviceScope.launch { engine.seekToMs(target) }
                }
                null, RemoteMediaKey.NONE -> Unit
            }
            PlaybackNotification.ACTION_TOGGLE -> if (engine.playWhenReady) engine.pause() else engine.setPlayWhenReady(true)
            PlaybackNotification.ACTION_PREVIOUS -> handlePreviousTrack()
            PlaybackNotification.ACTION_NEXT -> handleNextTrack()
            PlaybackNotification.ACTION_DISMISS -> if (!isPlaybackInProgress()) stopPlayback()
        }
    }

    /** 通知唯一刷新入口：状态取自引擎与播放状态，前台条件与前台服务一致 */
    private fun refreshNotification() {
        if (!::notification.isInitialized || !::engine.isInitialized || shuttingDown) return
        val track = playbackState.currentTrack
        // 队列或当前曲尚未落定：保留前台占位，不能撤掉前台身份；显式停播由 stopPlayback 收服务
        if (engine.loadedItems.isEmpty() || track == null) {
            notification.showPreparing()
            return
        }
        preparingTimeoutJob?.cancel()
        preparingTimeoutJob = null
        notification.update(
            track = track,
            playWhenReady = engine.playWhenReady,
            isPlaying = engine.isPlaying,
            // 暂停也保持前台与通知：从后台恢复播放时不再重新申请 startForeground
            foreground = true,
            positionMs = engine.currentPositionMs().coerceAtLeast(0L),
            coverRevision = playbackState.coverRevision,
        )
    }

    /** 会话唯一刷新入口：状态取自引擎与播放状态，元数据取自当前曲目 */
    private fun refreshSession() {
        val session = mediaSession ?: return
        if (!::engine.isInitialized) return
        val track = playbackState.currentTrack
        session.publish(
            PlaybackSessionSnapshot(
                mediaId = track?.id?.toString(),
                title = track?.title,
                artist = track?.artist,
                album = track?.albumName?.takeIf { it.isNotBlank() },
                durationMs = engine.currentDurationMs() ?: track?.duration?.takeIf { it > 0L },
                positionMs = engine.currentPositionMs().coerceAtLeast(0L),
                playbackState = engine.playbackState,
                isPlaying = engine.isPlaying,
            )
        )
    }

    /** 独占接管进出：接管期间音量键与系统音量面板走远端通道，归还交回系统 */
    private fun setRemoteVolume(claimed: Boolean) {
        remoteVolumeActive = claimed
        val session = mediaSession ?: return
        if (claimed) {
            session.useRemoteVolume(
                maxStep = exclusiveVolume.currentMaxStep,
                currentStep = exclusiveVolume.currentStep,
                onSetVolume = { step -> applyExclusiveStep(step) },
                onAdjustVolume = { direction -> applyExclusiveStep(exclusiveVolume.currentStep + direction) },
            )
        } else {
            session.useLocalVolume()
        }
    }

    /** 档位或硬件音量区间变化后同步给系统 */
    private fun syncRemoteVolume() {
        if (!remoteVolumeActive) return
        mediaSession?.updateRemoteVolume(exclusiveVolume.currentMaxStep, exclusiveVolume.currentStep)
    }

    /** 独占音量步进：界面手势与音量键同路，改档即写设备并按当前生效模式落盘 */
    private fun applyExclusiveStep(step: Int) {
        if (!exclusiveVolume.setStep(step)) return
        persistActiveExclusiveVolume()
        pushExclusiveVolume()
        syncRemoteVolume()
    }

    /** 延时合并长按改档，仅末次落盘；只保存当前生效的那一路 */
    private fun persistActiveExclusiveVolume() {
        if (exclusiveVolume.isHardwareControlled) {
            val hardwareUnits = exclusiveVolume.hardwareValue() ?: return
            persistVolume { applicationContext.saveExclusiveHardwareVolumeUnits(hardwareUnits) }
        } else {
            val digitalUnits = exclusiveVolume.currentVolumeUnits
            persistVolume { applicationContext.saveExclusiveDigitalVolumeUnits(digitalUnits) }
        }
    }

    private fun persistVolume(save: suspend () -> Unit) {
        persistVolumeJob?.cancel()
        persistVolumeJob = serviceScope.launch {
            delay(VOLUME_PERSIST_DELAY_MS)
            save()
        }
    }

    /**
     * 接管成色变化时同步硬件音量。
     *
     * 控制传输要等设备应答，一律放 IO 线程并与改档写入串行，主线程只做状态刷新。
     * 两侧不同时满幅：接管先写设备、写成功再让软件让位；归还时 close 内把设备恢复到中立位，软件先接回衰减。
     * 顺序反了会有一段「软件 1.0 × 设备 0dB」的窗口，一整个缓冲块的满音量就这么泼出去。
     */
    private fun syncExclusiveVolumeHardware(claimed: Boolean) {
        val dac = if (claimed && ::usbExclusiveOutput.isInitialized) {
            usbExclusiveOutput.currentSession()
        } else {
            null
        }
        if (dac == null) {
            // 已无会话可写：软件立刻接回自己的数字音量，设备留在原档也只多不少
            exclusiveVolume.setHardwareRange(null)
            serviceScope.launch { syncRemoteVolume() }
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
                // 写成功后才记归还标记：写失败不留下待清理标记，也不触发后续额外写入
                applicationContext.saveUsbExclusiveHardwareVolumeTouched(true)
                // 设备已衰减到位，此刻才把区间交给硬件：中间只会重复衰减，不会突然变响
                exclusiveVolume.setHardwareRange(range)
                serviceScope.launch { syncRemoteVolume() }
                return
            }
            // 硬件不可控制：直接回退数字音量，不执行额外写入
        }
        exclusiveVolume.setHardwareRange(null)
        serviceScope.launch { syncRemoteVolume() }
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
                    serviceScope.launch { syncRemoteVolume() }
                }
            }
        }
    }

    /** 音量落盘合并窗口 */
    private companion object {
        const val VOLUME_PERSIST_DELAY_MS = 500L
        const val PREPARE_TIMEOUT_MS = 30_000L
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

    /** 独占模式切换：独占下彻底退出焦点体系，播放不受来电等任何外部因素打断 */
    private fun setExclusiveMode(enabled: Boolean) {
        if (exclusiveModeActive == enabled) return
        exclusiveModeActive = enabled
        if (enabled) {
            // 主动放掉焦点：其他应用抢焦点不再打断独占播放
            abandonAudioFocus()
        } else if (engine.isPlaying || engine.playWhenReady) {
            // 回到常规策略：按当前播放意图补占焦点
            if (!requestAudioFocus()) {
                pausingForFocusLoss = true
                engine.pause()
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
        // 先让路由离开独占端并拆流，同一趟里归还设备（换路中间不插定位，也不依赖定位成功）
        serviceScope.launch {
            exclusiveReleasePending = true
            try {
                if (::engine.isInitialized) {
                    runCatching { engine.refreshOutputRoute(reseek = true) }
                        .onFailure { CrashLogManager.logException("MusicPlaybackService", "失焦换路失败", it) }
                }
                // 路由原本就不在独占端时不会经过归还钩子，这里兜底
                usbExclusiveOutput.releaseForFocusLoss()
            } finally {
                exclusiveReleasePending = false
                // 归还途中焦点已回来并收回了设备：补一次换路，别停在平台路径上
                if (::engine.isInitialized && usbExclusiveOutput.currentSession() != null) {
                    serviceScope.launch { engine.refreshOutputRoute(reseek = true) }
                }
            }
        }
    }

    private fun reclaimExclusiveDevice() {
        if (::usbExclusiveOutput.isInitialized) usbExclusiveOutput.reclaimAfterFocusLoss()
    }

    /** 任务被移除时只保留仍在推进的播放，其余直接收服务 */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!isPlaybackInProgress()) stopPlayback()
    }

    // playWhenReady 或缓冲中即会话推进
    private fun isPlaybackInProgress(): Boolean =
        engine.playWhenReady || engine.playbackState == EnginePlaybackState.BUFFERING

    fun stopPlayback() {
        shuttingDown = true
        preparingTimeoutJob?.cancel()
        preparingTimeoutJob = null
        resumeAfterFocusLoss = false
        focusLossActive = false
        pausingForFocusLoss = false
        abandonAudioFocus()
        engine.stop()
        if (::notification.isInitialized) notification.clear()
        mediaSession?.release()
        mediaSession = null
        stopSelf()
    }

    override fun onDestroy() {
        shuttingDown = true
        preparingTimeoutJob?.cancel()
        preparingTimeoutJob = null
        abandonAudioFocus()
        serviceScope.cancel()
        // 独占必须显式归还，否则内核驱动一直解绑
        if (::usbExclusiveOutput.isInitialized) usbExclusiveOutput.close()
        // 音量入口随服务失效，避免读到已释放播放器
        playbackState.exclusiveVolumeStep = null
        playbackState.setExclusiveVolumeStep = null
        playbackState.exclusiveVolumeMinStep = null
        playbackState.exclusiveVolumeMaxStep = null
        playbackState.exclusiveVolumeScale = null
        if (::notification.isInitialized) notification.clear()
        mediaSession?.release()
        mediaSession = null
        engine.release()
        playbackState.onEngineReleased(engine)
        super.onDestroy()
    }
}
