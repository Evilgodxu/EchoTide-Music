package com.yichao.evilgodxu.core.data.playback.store

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.data.settings.SettingsKeys
import com.yichao.evilgodxu.core.data.settings.settingsDataStore
import com.yichao.evilgodxu.core.model.PlayMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 播放状态快照落盘：调用时取快照，异步写入不回读 */
class PlaybackStateStore internal constructor(
    private val scope: () -> CoroutineScope,
    private val context: () -> Context?,
    private val writeSnapshot: suspend (Snapshot) -> Unit = { snapshot ->
        context()?.let { appContext ->
            appContext.settingsDataStore.edit { preferences ->
                preferences[SettingsKeys.MUSIC_SAVED_URI] = snapshot.audioUri
                preferences[SettingsKeys.MUSIC_SAVED_POSITION] = snapshot.position
                preferences[SettingsKeys.MUSIC_SAVED_MODE] = snapshot.modeOrdinal
            }
        }
    },
) {

    data class Snapshot(
        val audioUri: String,
        val position: Long,
        val modeOrdinal: Int,
    )

    data class Restored(
        val audioUri: String?,
        val position: Long,
        val modeOrdinal: Int,
    )

    private val lock = Any()
    private var pendingSnapshot: Snapshot? = null
    private var writeJob: Job? = null

    /** 在途写入任务，定时关闭退出前等它 */
    val inFlightWrite: Job? get() = synchronized(lock) { writeJob }

    fun persist(audioUri: String, position: Long, modeOrdinal: Int) {
        synchronized(lock) {
            pendingSnapshot = Snapshot(audioUri, position, modeOrdinal)
            if (writeJob?.isActive == true) return
            writeJob = scope().launch(Dispatchers.IO) {
                while (true) {
                    // 取空与清 writeJob 同锁原子完成；失败退出后下次 persist 另起协程且不重叠写
                    val snapshot = synchronized(lock) {
                        val next = pendingSnapshot
                        pendingSnapshot = null
                        if (next == null) writeJob = null
                        next
                    } ?: break
                    try {
                        writeSnapshot(snapshot)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        CrashLogManager.logException("PlaybackStateStore", "写入播放状态失败", e)
                        synchronized(lock) { writeJob = null }
                        break
                    }
                }
            }
        }
    }

    fun read(preferences: Preferences): Restored = Restored(
        audioUri = preferences[SettingsKeys.MUSIC_SAVED_URI],
        position = preferences[SettingsKeys.MUSIC_SAVED_POSITION] ?: 0L,
        modeOrdinal = preferences[SettingsKeys.MUSIC_SAVED_MODE] ?: PlayMode.RepeatAll.ordinal,
    )

    /** 曲目不可用时清掉续播目标 */
    suspend fun clear(context: Context) {
        withContext(Dispatchers.IO) {
            context.settingsDataStore.edit { preferences ->
                preferences.remove(SettingsKeys.MUSIC_SAVED_URI)
                preferences.remove(SettingsKeys.MUSIC_SAVED_POSITION)
            }
        }
    }
}
