package com.yichao.evilgodxu.data.music.playback.queue
import com.yichao.evilgodxu.data.music.model.MusicTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** 下一首播放插队队列：插到位后按列表顺延，不再回插队前位置 */
internal class PlayNextQueue {

    private val mutableTracks = MutableStateFlow<List<MusicTrack>>(emptyList())

    /** 插队队列变化流，供观察方订阅 */
    val state: StateFlow<List<MusicTrack>> = mutableTracks.asStateFlow()

    val tracks: List<MusicTrack> get() = mutableTracks.value

    fun isIn(trackId: Long): Boolean = tracks.any { it.id == trackId }

    // 切换下一首播放：已在队列则取消插队，否则加入
    fun toggle(track: MusicTrack) {
        mutableTracks.value = if (isIn(track.id)) {
            tracks.filterNot { it.id == track.id }
        } else {
            tracks + track
        }
    }

    // 手动切歌时清空插队队列
    fun clear() {
        mutableTracks.value = emptyList()
    }

    fun remove(trackId: Long) {
        mutableTracks.value = tracks.filterNot { it.id == trackId }
    }

    /** 取出队首并移除 */
    fun consumeFirst(): MusicTrack? {
        val first = tracks.firstOrNull() ?: return null
        mutableTracks.value = tracks.drop(1)
        return first
    }
}
