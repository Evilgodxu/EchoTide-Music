package com.yichao.evilgodxu.data.music.playback.state

import android.content.Context

/** 播放服务启停入口：由应用装配实现，数据层不直接引用 service 包 */
interface PlaybackServiceLauncher {
    /** 拉起前台播放服务；已拉起时为空操作 */
    fun start(context: Context)

    /** 停止播放服务 */
    fun stop(context: Context)
}