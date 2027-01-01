package com.yichao.evilgodxu.core.data.playback.store

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStore
import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.data.persistence.JsonSerializer
import com.yichao.evilgodxu.core.data.persistence.PersistedData
import com.yichao.evilgodxu.core.data.persistence.PersistedFileKind
import com.yichao.evilgodxu.core.data.persistence.catchPersistenceIo
import com.yichao.evilgodxu.core.data.persistence.consumePersistenceWrites
import com.yichao.evilgodxu.core.model.PlayEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

val RECENT_PLAYED_STORE = PersistedData("recent_played", PersistedFileKind.DATA_STORE_JSON)

@Serializable
private data class StoredPlayEvent(
    val trackId: Long,
    val timestamp: Long,
)

@Serializable
private data class RecentPlayedArchive(
    val events: List<StoredPlayEvent> = emptyList(),
)

private val Context.recentPlayedDataStore: DataStore<RecentPlayedArchive> by dataStore(
    fileName = "${RECENT_PLAYED_STORE.name}.json",
    serializer = JsonSerializer(RecentPlayedArchive.serializer(), RecentPlayedArchive()),
    corruptionHandler = ReplaceFileCorruptionHandler { throwable ->
        CrashLogManager.logException("RecentPlayedStore", "常听记录数据损坏，已重置为空", throwable)
        RecentPlayedArchive()
    },
)

/** 常听：近 3 天完整播放 ≥2 次的曲目，倒序，写入时清理 */
class RecentPlayedStore(context: Context, scope: CoroutineScope) {

    private companion object {
        const val WINDOW_DAYS = 3L
        const val MIN_PLAYS = 2
        const val WINDOW_MS = WINDOW_DAYS * 24L * 60 * 60 * 1000
    }

    private val appContext = context.applicationContext
    private val writeQueue = Channel<List<PlayEvent>>(Channel.CONFLATED)
    private val loaded = CompletableDeferred<Unit>()

    private val mutableEvents = MutableStateFlow<List<PlayEvent>>(emptyList())

    /** 播放事件变化流，供观察方订阅 */
    val state: StateFlow<List<PlayEvent>> = mutableEvents.asStateFlow()

    private var events: List<PlayEvent>
        get() = mutableEvents.value
        set(value) { mutableEvents.value = value }

    /** 窗口内达到收录次数的曲目，最近播放的在前。 */
    val ids: List<Long>
        get() {
            val cutoff = System.currentTimeMillis() - WINDOW_MS
            return events
                .filter { it.timestamp >= cutoff }
                .groupBy { it.trackId }
                .filterValues { it.size >= MIN_PLAYS }
                .entries
                .sortedByDescending { it.value.maxOf { e -> e.timestamp } }
                .map { it.key }
        }

    init {
        scope.launch {
            appContext.recentPlayedDataStore.data
                .catchPersistenceIo("RecentPlayedStore") { RecentPlayedArchive() }
                .collect { archive ->
                    events = archive.events.map { PlayEvent(it.trackId, it.timestamp) }
                    loaded.complete(Unit)
                }
        }
        scope.launch {
            consumePersistenceWrites(writeQueue, "RecentPlayedStore") { value ->
                appContext.recentPlayedDataStore.updateData { archive ->
                    RecentPlayedArchive(value.map { StoredPlayEvent(it.trackId, it.timestamp) })
                }
            }
        }
    }

    suspend fun awaitLoaded() {
        loaded.await()
    }

    fun record(trackId: Long) {
        val now = System.currentTimeMillis()
        events = listOf(PlayEvent(trackId, now)) + events.filter { it.timestamp >= now - WINDOW_MS }
        writeQueue.trySend(events)
    }

    fun remove(trackId: Long) {
        events = events.filterNot { it.trackId == trackId }
        writeQueue.trySend(events)
    }

    /** 换 ID 后迁移记录，返回是否改写 */
    fun migrateTrackId(oldId: Long, newId: Long): Boolean {
        if (events.none { it.trackId == oldId }) return false
        events = events.map { if (it.trackId == oldId) it.copy(trackId = newId) else it }
        writeQueue.trySend(events)
        return true
    }
}
