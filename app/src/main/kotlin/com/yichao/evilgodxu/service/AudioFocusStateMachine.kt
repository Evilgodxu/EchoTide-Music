package com.yichao.evilgodxu.service

/**
 * 音频焦点状态机（纯 Kotlin，无 Android 框架依赖，全部输入在主线程串行喂入）。
 *
 * 设计目标：
 * 1. 通知提示音等可闪避抢占（`MAY_DUCK`）交由系统自动压低/恢复音量：请求焦点时不设 `willPauseWhenDucked`，
 *    收到 `CAN_DUCK` 回调也不暂停、不释放 USB 设备、不重建输出路由。
 * 2. 只有真正不可闪避的短暂失焦（`LOSS_TRANSIENT`）才暂停引擎并暂存续播意图，收到 `GAIN` 后恢复。
 * 3. 续播意图与引擎异步 `playWhenReady` 回调解耦：
 *    - 引擎的 `play()` / `pause()` 经命令队列异步生效，`GAIN` 后引擎字段尚未翻成 true 就又来新一轮失焦时，
 *      凭 `resumeDispatchPending` 仍保留续播意图；
 *    - 焦点暂停的 `playWhenReady=false` 回调可能晚于 `GAIN` 才回到主线程，用独立的 `pauseByFocusPending`
 *      一次性匹配，绝不在 `GAIN` 时提前清掉它，从而不会把迟到的焦点暂停误判成用户暂停而清掉续播意图；
 *    - 焦点申请支持延迟授予（`DELAYED`），等待期间引擎保持暂停，系统授予后回调 `GAIN` 再恢复，不会卡在永久暂停。
 */
internal class AudioFocusStateMachine {

    /** 平台无关的焦点变化事件 */
    enum class FocusEvent {
        Gain,
        Loss,
        LossTransient,
        LossTransientCanDuck,
    }

    /** 平台无关的焦点申请结果 */
    enum class FocusRequestResult {
        Granted,
        Delayed,
        Failed,
    }

    /** 交给服务执行的平台副作用，按列表顺序执行 */
    enum class Effect {
        /** 申请音频焦点，并把结果经 [onFocusRequestResult] 回喂 */
        RequestFocus,

        /** 放弃当前持有的音频焦点 */
        AbandonFocus,

        /** 因焦点原因暂停引擎（不是用户暂停意图） */
        PauseEngine,

        /** 恢复引擎起播 */
        ResumeEngine,

        /** 短暂失焦期间归还 USB 独占设备 */
        ReleaseUsbDevice,

        /** 焦点恢复后尝试收回 USB 独占设备 */
        ReclaimUsbDevice,
    }

    var exclusiveMode: Boolean = false
        private set

    /** 当前是否持有可用焦点（收到 GAIN 或申请成功） */
    var focusHeld: Boolean = false
        private set

    private var transientLossActive = false
    private var resumeAfterLoss = false
    private var pauseByFocusPending = false
    private var resumeDispatchPending = false

    /** 服务入口的焦点回调（`LOSS_TRANSIENT_CAN_DUCK` 等可闪避事件不暂停播放） */
    fun onFocusChange(event: FocusEvent, playWhenReady: Boolean): List<Effect> {
        if (exclusiveMode) return emptyList()
        return when (event) {
            FocusEvent.Gain -> handleGain()
            FocusEvent.Loss -> handlePermanentLoss(playWhenReady)
            FocusEvent.LossTransient -> handleTransientLoss(playWhenReady)
            FocusEvent.LossTransientCanDuck -> {
                // 系统在未设置 willPauseWhenDucked 时已自动闪避音频轨；即便个别 ROM 透传该回调也保持播放。
                emptyList()
            }
        }
    }

    /** 引擎上报的 `playWhenReady` 变化 */
    fun onPlayWhenReadyChanged(playWhenReady: Boolean, endOfItem: Boolean = false): List<Effect> {
        if (playWhenReady) {
            // 引擎命令与回调均按序执行，确认起播后不会再有更早的焦点暂停 false 回调落在它后面。
            pauseByFocusPending = false
            resumeDispatchPending = false
            if (exclusiveMode) {
                focusHeld = false
                return listOf(Effect.ReclaimUsbDevice)
            }
            if (transientLossActive) {
                // 失焦未结束时引擎却进入起播（如失焦期间用户按播放）：保持不盖过对方声音，等 GAIN 再恢复。
                resumeAfterLoss = true
                pauseByFocusPending = true
                return listOf(Effect.PauseEngine)
            }
            // 已经在播，消费掉续播意图；已持焦点时不再重复 requestAudioFocus，避免异步回调里重申请被拒反杀播放。
            resumeAfterLoss = false
            return if (focusHeld) emptyList() else listOf(Effect.RequestFocus)
        }

        resumeDispatchPending = false
        val wasFocusPause = pauseByFocusPending
        pauseByFocusPending = false
        if (endOfItem || !wasFocusPause) {
            // 非焦点暂停引起的停播（用户暂停、停止、曲末或播放失败）：取消自动续播。
            resumeAfterLoss = false
        }
        return emptyList()
    }

    /** 服务申请焦点的结果（须在申请后立即同步回喂） */
    fun onFocusRequestResult(result: FocusRequestResult): List<Effect> {
        if (exclusiveMode) return emptyList()
        return when (result) {
            FocusRequestResult.Granted -> {
                focusHeld = true
                listOf(Effect.ReclaimUsbDevice)
            }
            FocusRequestResult.Delayed -> {
                // 延迟焦点在锁定期满后会由系统回调 GAIN；期间先挂起播放意图并保持暂停。
                focusHeld = false
                transientLossActive = true
                resumeAfterLoss = true
                pauseByFocusPending = true
                listOf(Effect.PauseEngine)
            }
            FocusRequestResult.Failed -> {
                focusHeld = false
                resumeAfterLoss = false
                pauseByFocusPending = true
                listOf(Effect.PauseEngine)
            }
        }
    }

    /** 明确的用户暂停入口（即使引擎当时已经处于暂停态也调用，用于取消尚未兑现的续播） */
    fun onUserPause() {
        resumeAfterLoss = false
        resumeDispatchPending = false
    }

    /** USB 独占模式切换：开启独占彻底退出焦点体系，关闭后按当前播放意图补占焦点 */
    fun setExclusiveMode(enabled: Boolean, wantsPlayback: Boolean): List<Effect> {
        if (exclusiveMode == enabled) return emptyList()
        exclusiveMode = enabled
        transientLossActive = false
        resumeAfterLoss = false
        resumeDispatchPending = false
        pauseByFocusPending = false
        focusHeld = false
        return when {
            enabled -> listOf(Effect.AbandonFocus)
            wantsPlayback -> listOf(Effect.RequestFocus)
            else -> emptyList()
        }
    }

    /** 停止服务或销毁服务时清空内部状态；平台放弃焦点由服务直接执行 */
    fun reset() {
        focusHeld = false
        transientLossActive = false
        resumeAfterLoss = false
        resumeDispatchPending = false
        pauseByFocusPending = false
    }

    private fun handleGain(): List<Effect> {
        focusHeld = true
        transientLossActive = false
        val shouldResume = resumeAfterLoss
        resumeAfterLoss = false
        val effects = mutableListOf(Effect.ReclaimUsbDevice)
        if (shouldResume) {
            resumeDispatchPending = true
            effects.add(Effect.ResumeEngine)
        }
        return effects
    }

    private fun handlePermanentLoss(playWhenReady: Boolean): List<Effect> {
        focusHeld = false
        transientLossActive = false
        resumeAfterLoss = false
        resumeDispatchPending = false
        if (playWhenReady) {
            pauseByFocusPending = true
            return listOf(Effect.PauseEngine, Effect.ReleaseUsbDevice, Effect.AbandonFocus)
        }
        return listOf(Effect.ReleaseUsbDevice, Effect.AbandonFocus)
    }

    private fun handleTransientLoss(playWhenReady: Boolean): List<Effect> {
        focusHeld = false
        val firstLoss = !transientLossActive
        transientLossActive = true
        if (firstLoss) {
            // GAIN 后异步 play 尚未落到引擎字段上时又来失焦，凭 resumeDispatchPending 保住原续播意图。
            resumeAfterLoss = playWhenReady || resumeDispatchPending
        }
        val wantsPlaying = playWhenReady || resumeDispatchPending
        if (!wantsPlaying) return emptyList()
        pauseByFocusPending = true
        return if (firstLoss) {
            listOf(Effect.PauseEngine, Effect.ReleaseUsbDevice)
        } else {
            // 同一轮失焦内设备已经归还过，只补暂停，不反复解绑/换路。
            listOf(Effect.PauseEngine)
        }
    }
}
