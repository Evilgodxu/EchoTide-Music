package com.yichao.evilgodxu.core.data.playback.search

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStore
import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.data.persistence.JsonSerializer
import com.yichao.evilgodxu.core.data.persistence.PersistedData
import com.yichao.evilgodxu.core.data.persistence.PersistedFileKind
import com.yichao.evilgodxu.core.data.persistence.catchPersistenceIo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

val SEARCH_HISTORY_STORE = PersistedData("search_history", PersistedFileKind.DATA_STORE_JSON)

@Serializable
private data class SearchHistoryArchive(
    val entries: List<String> = emptyList(),
)

private val Context.searchHistoryDataStore: DataStore<SearchHistoryArchive> by dataStore(
    fileName = "${SEARCH_HISTORY_STORE.name}.json",
    serializer = JsonSerializer(SearchHistoryArchive.serializer(), SearchHistoryArchive()),
    corruptionHandler = ReplaceFileCorruptionHandler { throwable ->
        CrashLogManager.logException("SearchHistoryStore", "搜索历史数据损坏，已重置为空", throwable)
        SearchHistoryArchive()
    },
)

/** 搜索历史：最近 10 条去重倒序，内存副本以数据流通知 */
class SearchHistoryStore(context: Context, scope: CoroutineScope) {

    private companion object {
        const val MAX_ENTRIES = 10
    }

    private val appContext = context.applicationContext
    private val writeQueue = Channel<List<String>>(Channel.CONFLATED)
    private val loaded = CompletableDeferred<Unit>()

    private val mutableEntries = MutableStateFlow<List<String>>(emptyList())

    /** 搜索历史变化流，供观察方订阅 */
    val state: StateFlow<List<String>> = mutableEntries.asStateFlow()

    private var items: List<String>
        get() = mutableEntries.value
        set(value) { mutableEntries.value = value }

    val entries: List<String> get() = items

    init {
        scope.launch {
            appContext.searchHistoryDataStore.data
                .catchPersistenceIo("SearchHistoryStore") { SearchHistoryArchive() }
                .collect { archive ->
                    items = archive.entries
                    loaded.complete(Unit)
                }
        }
        scope.launch {
            for (entries in writeQueue) {
                appContext.persistSearchHistory(entries)
            }
        }
    }

    suspend fun awaitLoaded() {
        loaded.await()
    }

    fun add(query: String) {
        val normalized = query.trim()
        if (normalized.isBlank()) return
        items = (listOf(normalized) + items.filterNot { it == normalized }).take(MAX_ENTRIES)
        writeQueue.trySend(items)
    }

    fun remove(query: String) {
        items = items.filterNot { it == query }
        writeQueue.trySend(items)
    }

    fun clear() {
        items = emptyList()
        writeQueue.trySend(items)
    }
}

/** 清空搜索历史：存储页清理入口，内存副本随数据流同步 */
suspend fun clearSearchHistory(context: Context) {
    context.applicationContext.persistSearchHistory(emptyList())
}

// 串行化写入与删除，避免清空删文件时被并发写入的旧值覆盖
private val searchHistoryWriteLock = Mutex()

// 空历史仍会写出 {"entries":[]}，清空后删掉文件；内存副本由 DataStore 数据流持有
private suspend fun Context.persistSearchHistory(entries: List<String>) {
    searchHistoryWriteLock.withLock {
        searchHistoryDataStore.updateData { SearchHistoryArchive(entries) }
        if (entries.isEmpty()) {
            SEARCH_HISTORY_STORE.locate(this@persistSearchHistory).delete()
        }
    }
}
