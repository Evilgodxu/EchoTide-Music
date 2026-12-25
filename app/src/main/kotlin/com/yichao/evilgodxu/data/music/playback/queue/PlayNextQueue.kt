package com.yichao.evilgodxu.data.music.playback.queue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.yichao.evilgodxu.data.music.model.MusicTrack

/** 下一首播放插队队列：插到位后按列表顺延，不再回插队前位置 */
internal class PlayNextQueue {

    var tracks by mutableStateOf<List<MusicTrack>>(emptyList())

    fun isIn(trackId: Long): Boolean = tracks.any { it.id == trackId }

    // 切换下一首播放：已在队列则取消插队，否则加入
    fun toggle(track: MusicTrack) {
        tracks = if (isIn(track.id)) {
            tracks.filterNot { it.id == track.id }
        } else {
            tracks + track
        }
    }

    // 手动切歌时清空插队队列
    fun clear() {
        tracks = emptyList()
    }

    fun remove(trackId: Long) {
        tracks = tracks.filterNot { it.id == trackId }
    }

    /** 取出队首并移除 */
    fun consumeFirst(): MusicTrack? {
        val first = tracks.firstOrNull() ?: return null
        tracks = tracks.drop(1)
        return first
    }
}
