package com.yichao.evilgodxu.syncplayback

// 同步播放阶段：等待外部会话、跟随、匹配/准备、已接管到本应用
enum class SyncPlaybackPhase {
    WAITING,
    FOLLOWING,
    MATCHING,
    TAKEN_OVER,
}

// 外部媒体会话的轻量快照，只含状态机判断与进度外推所需字段
internal data class SyncSourceSnapshot(
    val trackKey: String,
    val isPlaying: Boolean,
    val basePositionMs: Long,
    val positionUpdatedAtMs: Long,
    // 暂停/缓冲时为 0，播放中取平台给出的倍速
    val playbackSpeed: Float = 1f,
) {
    fun positionAt(nowMs: Long): Long {
        val base = basePositionMs.coerceAtLeast(0L)
        if (playbackSpeed <= 0f) return base
        val elapsed = (nowMs - positionUpdatedAtMs).coerceAtLeast(0L)
        return base + (elapsed * playbackSpeed).toLong()
    }
}

internal sealed interface SyncMachineEffect {
    // 匹配期间外部切歌/暂停/会话消失：取消本次接管
    data object CancelMatching : SyncMachineEffect
    // 接管期间外部切歌或重新播放：退出接管回到跟随
    data object ExitTakeover : SyncMachineEffect
}

/**
 * 同步播放的纯状态机：只裁决阶段与需要执行的副作用，不触任何系统接口。
 * 所有方法都在主线程调用。
 */
internal class SyncPlaybackMachine {

    var enabled: Boolean = false
        private set

    var phase: SyncPlaybackPhase = SyncPlaybackPhase.WAITING
        private set

    private var matchSourceKey: String? = null
    private var matchSourceWasPlaying: Boolean = false
    private var sourcePausedByUs: Boolean = false
    private var takeoverSourceKey: String? = null
    private var takeoverSawSourcePaused: Boolean = false

    fun setEnabled(enabled: Boolean) {
        this.enabled = enabled
        clearMatching()
        clearTakeover()
        phase = SyncPlaybackPhase.WAITING
    }

    fun onExternalChanged(snapshot: SyncSourceSnapshot?): List<SyncMachineEffect> {
        if (!enabled) return emptyList()
        when (phase) {
            SyncPlaybackPhase.WAITING, SyncPlaybackPhase.FOLLOWING -> {
                phase = if (snapshot != null) SyncPlaybackPhase.FOLLOWING else SyncPlaybackPhase.WAITING
            }

            SyncPlaybackPhase.MATCHING -> {
                if (snapshot == null) {
                    clearMatching()
                    phase = SyncPlaybackPhase.WAITING
                    return listOf(SyncMachineEffect.CancelMatching)
                }
                val trackChanged = snapshot.trackKey != matchSourceKey
                // 由我们暂停源 App 引起的变化不算外部暂停
                val pausedExternally = !sourcePausedByUs && matchSourceWasPlaying && !snapshot.isPlaying
                if (trackChanged || pausedExternally) {
                    clearMatching()
                    phase = SyncPlaybackPhase.FOLLOWING
                    return listOf(SyncMachineEffect.CancelMatching)
                }
            }

            SyncPlaybackPhase.TAKEN_OVER -> {
                // 源 App 会话消失（如被划掉）不影响已接管的本应用播放
                if (snapshot == null) return emptyList()
                if (snapshot.trackKey != takeoverSourceKey) {
                    exitTakeoverToFollow()
                    return listOf(SyncMachineEffect.ExitTakeover)
                }
                if (!snapshot.isPlaying) {
                    takeoverSawSourcePaused = true
                } else if (takeoverSawSourcePaused) {
                    exitTakeoverToFollow()
                    return listOf(SyncMachineEffect.ExitTakeover)
                }
            }
        }
        return emptyList()
    }

    fun beginMatching(sourceKey: String, sourceWasPlaying: Boolean): Boolean {
        if (!enabled || phase != SyncPlaybackPhase.FOLLOWING) return false
        phase = SyncPlaybackPhase.MATCHING
        matchSourceKey = sourceKey
        matchSourceWasPlaying = sourceWasPlaying
        sourcePausedByUs = false
        return true
    }

    // 接管尾声由我们主动暂停源 App 后，忽略该次暂停带来的状态变化
    fun markSourcePausedByUs() {
        if (phase == SyncPlaybackPhase.MATCHING) sourcePausedByUs = true
    }

    fun completeMatching(): Boolean {
        if (phase != SyncPlaybackPhase.MATCHING) return false
        takeoverSourceKey = matchSourceKey
        takeoverSawSourcePaused = false
        phase = SyncPlaybackPhase.TAKEN_OVER
        clearMatching()
        return true
    }

    // 匹配失败：未接管源 App，按最新会话回到跟随或等待
    fun failMatching(hasExternalSession: Boolean) {
        if (phase != SyncPlaybackPhase.MATCHING) return
        clearMatching()
        phase = if (enabled && hasExternalSession) SyncPlaybackPhase.FOLLOWING else SyncPlaybackPhase.WAITING
    }

    fun exitTakeover(hasExternalSession: Boolean): Boolean {
        if (phase != SyncPlaybackPhase.TAKEN_OVER) return false
        exitTakeoverToFollow()
        if (!hasExternalSession) phase = SyncPlaybackPhase.WAITING
        return true
    }

    // 接管成功后丢弃匹配期记录，不改阶段
    fun clearMatchBookkeeping() {
        clearMatching()
    }

    private fun clearMatching() {
        matchSourceKey = null
        matchSourceWasPlaying = false
        sourcePausedByUs = false
    }

    private fun clearTakeover() {
        takeoverSourceKey = null
        takeoverSawSourcePaused = false
    }

    private fun exitTakeoverToFollow() {
        clearTakeover()
        phase = if (enabled) SyncPlaybackPhase.FOLLOWING else SyncPlaybackPhase.WAITING
    }
}