package com.yichao.evilgodxu.service

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.yichao.evilgodxu.data.music.playback.state.PlaybackServiceLauncher

/** 播放服务启停入口的安卓实现 */
internal object AndroidPlaybackServiceLauncher : PlaybackServiceLauncher {

    override fun start(context: Context) {
        ContextCompat.startForegroundService(context, Intent(context, MusicPlaybackService::class.java))
    }

    override fun stop(context: Context) {
        context.stopService(Intent(context, MusicPlaybackService::class.java))
    }
}