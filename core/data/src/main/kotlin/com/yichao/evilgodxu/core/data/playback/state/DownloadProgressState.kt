package com.yichao.evilgodxu.core.data.playback.state

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** 后台下载任务进度：progress 为 null 表示准备中或总量未知 */
data class TrackDownloadProgress(
    val trackId: Long,
    val progress: Float?,
)

/** 无损升级进度状态：active 非空表示升级中；failureSeq 每次失败递增，供播放页弹一次提示 */
data class LosslessUpgradeProgress(
    val active: TrackDownloadProgress? = null,
    val failureSeq: Long = 0L,
)

/** 音频后台下载任务进度：无损升级全局单任务，在线缓存按曲目并行 */
class DownloadProgressState {

    private val mutableLosslessUpgrade = MutableStateFlow(LosslessUpgradeProgress())
    val losslessUpgrade: StateFlow<LosslessUpgradeProgress> = mutableLosslessUpgrade.asStateFlow()

    private val mutableOnlineCache = MutableStateFlow<Map<Long, Float?>>(emptyMap())
    val onlineCache: StateFlow<Map<Long, Float?>> = mutableOnlineCache.asStateFlow()

    // CAS 保证并发重复触发只有一个能占用升级位
    fun tryStartLosslessUpgrade(trackId: Long): Boolean {
        while (true) {
            val current = mutableLosslessUpgrade.value
            if (current.active != null) return false
            val next = current.copy(active = TrackDownloadProgress(trackId, progress = null))
            if (mutableLosslessUpgrade.compareAndSet(current, next)) return true
        }
    }

    fun updateLosslessUpgradeProgress(trackId: Long, progress: Float?) {
        mutableLosslessUpgrade.update { current ->
            val active = current.active
            if (active == null || active.trackId != trackId) current
            else current.copy(active = active.copy(progress = progress))
        }
    }

    fun finishLosslessUpgrade(trackId: Long, reportFailure: Boolean) {
        mutableLosslessUpgrade.update { current ->
            if (current.active?.trackId != trackId) current
            else LosslessUpgradeProgress(
                active = null,
                failureSeq = current.failureSeq + if (reportFailure) 1L else 0L,
            )
        }
    }

    fun updateOnlineCacheProgress(trackId: Long, progress: Float?) {
        mutableOnlineCache.update { it + (trackId to progress) }
    }

    fun removeOnlineCacheProgress(trackId: Long) {
        mutableOnlineCache.update { current ->
            if (trackId in current) current - trackId else current
        }
    }
}
