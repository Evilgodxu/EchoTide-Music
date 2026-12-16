package com.yichao.evilgodxu.data.music.playback.engine

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * 自研引擎的媒体会话视图：把应用层给的播放快照镜像成 media3 Player 状态，
 * 只供系统媒体会话（通知、蓝牙、媒体键、系统控件）读取与下发传输命令。
 *
 * 队列变更不经此视图：装载、切歌、循环都由应用直接驱动自研引擎，这里只同步结果。
 * 支持的命令限于起播/暂停、当前项内定位与停止；切歌由外层 SkipProxyPlayer 转给应用逻辑。
 */
@OptIn(UnstableApi::class)
internal class CoreSessionPlayer(
    looper: Looper,
    private val snapshot: () -> Snapshot,
    private val onSetPlayWhenReady: (Boolean) -> Unit,
    private val onSeek: (Long) -> Unit,
    private val onStop: () -> Unit,
) : SimpleBasePlayer(looper) {

    /** 会话视图所需的全部状态，由应用层在主线程维护并读取 */
    data class Snapshot(
        val playlist: List<MediaItem> = emptyList(),
        val currentIndex: Int = C.INDEX_UNSET,
        val playWhenReady: Boolean = false,
        val playWhenReadyReason: Int = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
        val playbackState: Int = Player.STATE_IDLE,
        val repeatMode: Int = Player.REPEAT_MODE_OFF,
        val shuffleEnabled: Boolean = false,
        val positionMs: Long = 0L,
        val durationMs: Long? = null,
        val bufferedPositionMs: Long = 0L,
        val error: PlaybackException? = null,
        val volume: Float = 1f,
    )

    private companion object {
        val AVAILABLE_COMMANDS: Player.Commands = Player.Commands.Builder()
            .add(Player.COMMAND_PLAY_PAUSE)
            .add(Player.COMMAND_STOP)
            .add(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
            .add(Player.COMMAND_SEEK_TO_NEXT)
            .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
            .add(Player.COMMAND_SEEK_TO_PREVIOUS)
            .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
            .add(Player.COMMAND_GET_CURRENT_MEDIA_ITEM)
            .add(Player.COMMAND_GET_TIMELINE)
            .add(Player.COMMAND_GET_METADATA)
            .build()
    }

    /** 状态变化后由应用在主线程调用，通知会话把新快照推给系统 */
    fun refresh() {
        invalidateState()
    }

    override fun getState(): State {
        val s = snapshot()
        val builder = State.Builder()
            .setAvailableCommands(AVAILABLE_COMMANDS)
            .setPlayWhenReady(s.playWhenReady, s.playWhenReadyReason)
            .setPlaybackState(s.playbackState)
            .setRepeatMode(s.repeatMode)
            .setShuffleModeEnabled(s.shuffleEnabled)
            .setPlayerError(s.error)
            .setVolume(s.volume.coerceIn(0f, 1f))
        if (s.playlist.isEmpty()) {
            builder
                .setPlaylist(emptyList())
                .setCurrentMediaItemIndex(C.INDEX_UNSET)
                .setContentPositionMs(PositionSupplier.getConstant(0L))
                .setContentBufferedPositionMs(PositionSupplier.getConstant(0L))
            return builder.build()
        }
        val durationUs = s.durationMs?.takeIf { it > 0L }?.let { it * 1_000L } ?: C.TIME_UNSET
        val items = s.playlist.mapIndexed { index, item ->
            SimpleBasePlayer.MediaItemData.Builder("core-${item.mediaId}-$index")
                .setMediaItem(item)
                .setMediaMetadata(item.mediaMetadata)
                .setIsSeekable(true)
                .setDefaultPositionUs(0L)
                .setDurationUs(if (index == s.currentIndex) durationUs else itemDurationUs(item))
                .build()
        }
        builder
            .setPlaylist(items)
            .setCurrentMediaItemIndex(s.currentIndex.coerceIn(0, items.lastIndex))
            .setContentPositionMs(PositionSupplier.getConstant(s.positionMs.coerceAtLeast(0L)))
            .setContentBufferedPositionMs(PositionSupplier.getConstant(s.bufferedPositionMs.coerceAtLeast(0L)))
        return builder.build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        onSetPlayWhenReady(playWhenReady)
        return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> = Futures.immediateVoidFuture()

    override fun handleStop(): ListenableFuture<*> {
        onStop()
        return Futures.immediateVoidFuture()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        if (positionMs != C.TIME_UNSET) onSeek(positionMs.coerceAtLeast(0L))
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> = Futures.immediateVoidFuture()

    private fun itemDurationUs(item: MediaItem): Long =
        item.mediaMetadata.durationMs?.takeIf { it > 0L }?.let { it * 1_000L } ?: C.TIME_UNSET
}