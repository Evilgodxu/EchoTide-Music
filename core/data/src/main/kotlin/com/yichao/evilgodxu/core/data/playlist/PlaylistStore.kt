package com.yichao.evilgodxu.core.data.playlist

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStore
import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.data.persistence.JsonSerializer
import com.yichao.evilgodxu.core.data.persistence.PersistedData
import com.yichao.evilgodxu.core.data.persistence.PersistedFileKind
import com.yichao.evilgodxu.core.data.persistence.catchPersistenceIo
import com.yichao.evilgodxu.core.model.Playlist
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

// 歌单存储落点，名字即持久化标识
val PLAYLISTS_STORE = PersistedData("playlists", PersistedFileKind.DATA_STORE_JSON)

@Serializable
private data class StoredPlaylist(
    val id: Long,
    val name: String,
    val trackIds: List<Long> = emptyList(),
    val createdAt: Long = 0L,
)

@Serializable
private data class PlaylistArchive(
    val playlists: List<StoredPlaylist> = emptyList(),
)

// 整份歌单原子提交，增删改一次事务
private val Context.playlistsDataStore: DataStore<PlaylistArchive> by dataStore(
    fileName = "${PLAYLISTS_STORE.name}.json",
    serializer = JsonSerializer(PlaylistArchive.serializer(), PlaylistArchive()),
    corruptionHandler = ReplaceFileCorruptionHandler { throwable ->
        CrashLogManager.logException("PlaylistStore", "歌单数据损坏，已重置为空", throwable)
        PlaylistArchive()
    },
)

/** 歌单存储的内存视图，区分暂无歌单与尚未读完 */
data class PlaylistStoreState(
    val playlists: List<Playlist> = emptyList(),
    val isLoaded: Boolean = false,
)

/** 歌单存储；DataStore 为准，内存态供界面 */
class PlaylistStore(context: Context, scope: CoroutineScope) {

    private val appContext = context.applicationContext
    // 时间戳高 44 位 + 自增低 20 位，避免碰撞
    private val idCounter = AtomicLong(0)
    private val mutableState = MutableStateFlow(PlaylistStoreState())

    /** 歌单与加载状态的变化流，供观察方订阅 */
    val state: StateFlow<PlaylistStoreState> = mutableState.asStateFlow()

    val playlists: List<Playlist> get() = mutableState.value.playlists

    // 区分暂无歌单与尚未读完
    val isLoaded: Boolean get() = mutableState.value.isLoaded

    init {
        scope.launch {
            appContext.playlistsDataStore.data
                .catchPersistenceIo("PlaylistStore") { PlaylistArchive() }
                .collect { archive ->
                    mutableState.value = PlaylistStoreState(
                        playlists = archive.playlists.map { it.toPlaylist() },
                        isLoaded = true,
                    )
                }
        }
    }

    suspend fun create(name: String): Playlist? {
        val trimmed = name.trim()
        if (trimmed.isBlank()) return null
        val now = System.currentTimeMillis()
        val playlist = Playlist(
            id = (now shl 20) or (idCounter.incrementAndGet() and 0xFFFFF),
            name = trimmed,
            trackIds = emptyList(),
            createdAt = now,
        )
        appContext.playlistsDataStore.updateData { archive ->
            archive.copy(playlists = archive.playlists + playlist.toStored())
        }
        return playlist
    }

    suspend fun rename(id: Long, name: String) {
        val trimmed = name.trim()
        if (trimmed.isBlank()) return
        appContext.playlistsDataStore.updateData { archive ->
            archive.copy(
                playlists = archive.playlists.map { if (it.id == id) it.copy(name = trimmed) else it },
            )
        }
    }

    suspend fun delete(id: Long) {
        appContext.playlistsDataStore.updateData { archive ->
            archive.copy(playlists = archive.playlists.filterNot { it.id == id })
        }
    }

    suspend fun addTracks(id: Long, trackIds: List<Long>) {
        if (trackIds.isEmpty()) return
        appContext.playlistsDataStore.updateData { archive ->
            archive.copy(
                playlists = archive.playlists.map { playlist ->
                    if (playlist.id == id) {
                        playlist.copy(trackIds = (playlist.trackIds + trackIds).distinct())
                    } else {
                        playlist
                    }
                },
            )
        }
    }

    suspend fun removeTracks(id: Long, trackIds: List<Long>) {
        if (trackIds.isEmpty()) return
        val removed = trackIds.toSet()
        appContext.playlistsDataStore.updateData { archive ->
            archive.copy(
                playlists = archive.playlists.map { playlist ->
                    if (playlist.id == id) {
                        playlist.copy(trackIds = playlist.trackIds.filterNot { it in removed })
                    } else {
                        playlist
                    }
                },
            )
        }
    }

    // 换 ID 后迁移引用，保留原位置顺序
    suspend fun replaceTrackId(oldId: Long, newId: Long) {
        if (oldId == newId) return
        appContext.playlistsDataStore.updateData { archive ->
            archive.copy(
                playlists = archive.playlists.map { playlist ->
                    if (oldId !in playlist.trackIds) {
                        playlist
                    } else {
                        playlist.copy(
                            trackIds = playlist.trackIds
                                .map { if (it == oldId) newId else it }
                                .distinct(),
                        )
                    }
                },
            )
        }
    }

    // 曲目彻底删除，清除所有残留引用
    suspend fun removeTrackFromAll(trackId: Long) {
        appContext.playlistsDataStore.updateData { archive ->
            archive.copy(
                playlists = archive.playlists.map { playlist ->
                    if (trackId in playlist.trackIds) {
                        playlist.copy(trackIds = playlist.trackIds.filterNot { it == trackId })
                    } else {
                        playlist
                    }
                },
            )
        }
    }

    suspend fun setTrackOrder(id: Long, orderedIds: List<Long>) {
        appContext.playlistsDataStore.updateData { archive ->
            archive.copy(
                playlists = archive.playlists.map { playlist ->
                    if (playlist.id == id) playlist.copy(trackIds = orderedIds.distinct()) else playlist
                },
            )
        }
    }
}

private fun StoredPlaylist.toPlaylist(): Playlist = Playlist(
    id = id,
    name = name,
    trackIds = trackIds,
    createdAt = createdAt,
)

private fun Playlist.toStored(): StoredPlaylist = StoredPlaylist(
    id = id,
    name = name,
    trackIds = trackIds,
    createdAt = createdAt,
)
