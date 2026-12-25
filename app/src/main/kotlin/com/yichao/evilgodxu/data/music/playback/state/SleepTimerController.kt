package com.yichao.evilgodxu.data.music.playback.state
import com.yichao.evilgodxu.data.music.model.PlayMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 定时关闭的读数：预设分钟数与倒计时剩余分钟数 */
internal data class SleepTimerState(
    val minutes: Int = 30,
    val remainingMinutes: Int = 0,
)

/** 定时关闭：倒计时与「播完本曲即停」布防；收尾交宿主 */
internal class SleepTimerController(
    private val isPlaying: () -> Boolean,
    /** 布防：关循环与随机，播毕不再续播 */
    private val disableLoopForStop: () -> Unit,
    /** 撤防：还原用户播放模式 */
    private val restorePlaybackMode: () -> Unit,
    private val onCountdownFinished: (songFinished: Boolean) -> Unit,
) {

    private val mutableState = MutableStateFlow(SleepTimerState())

    /** 定时读数变化流，供观察方订阅 */
    val state: StateFlow<SleepTimerState> = mutableState.asStateFlow()

    var timerMinutes: Int
        get() = mutableState.value.minutes
        set(value) { mutableState.update { it.copy(minutes = value) } }

    var timerRemaining: Int
        get() = mutableState.value.remainingMinutes
        set(value) { mutableState.update { it.copy(remainingMinutes = value) } }

    // 收尾完成后的退出请求，由应用外壳接管
    var onSleepTimerFinished: (() -> Unit)? = null

    private val timerJob = SupervisorJob()
    private val timerScope = CoroutineScope(timerJob + Dispatchers.Main)
    private var countdownJob: Job? = null

    /** 到点后播完本曲即停的布防标志 */
    @Volatile
    var stopAfterCurrentTrack = false
        private set

    fun setMinutes(minutes: Int) {
        timerMinutes = minutes.coerceIn(
            MusicPlaybackState.TIMER_MIN_MINUTES,
            MusicPlaybackState.TIMER_MAX_MINUTES,
        )
    }

    // 启动定时关闭（分钟）：播完本曲即停并退出
    fun start(minutes: Int) {
        val target = minutes.coerceIn(
            MusicPlaybackState.TIMER_MIN_MINUTES,
            MusicPlaybackState.TIMER_MAX_MINUTES,
        )
        stop()
        timerMinutes = target
        timerRemaining = target
        countdownJob = timerScope.launch {
            while (timerRemaining > 0) {
                delay(60_000L)
                timerRemaining--
            }
            // 计时结束：在播则布防，否则直接收尾
            if (isPlaying()) {
                stopAfterCurrentTrack = true
                withContext(Dispatchers.Main) {
                    disableLoopForStop()
                }
            } else {
                stopAfterCurrentTrack = false
                onCountdownFinished(false)
            }
        }
    }

    fun stop() {
        val wasArmed = stopAfterCurrentTrack
        stopAfterCurrentTrack = false
        countdownJob?.cancel()
        countdownJob = null
        timerRemaining = 0
        // 已布防则还原用户播放模式
        if (wasArmed) {
            restorePlaybackMode()
        }
    }

    /** 消费布防并收尾；songFinished 落到下一首 */
    fun complete(songFinished: Boolean) {
        stopAfterCurrentTrack = false
        onCountdownFinished(songFinished)
    }
}
