package com.yichao.evilgodxu.data.music.playback.core

/**
 * 共享输出的淡入淡出时长；USB 独占路径要求位完美直通，不参与渐变。
 * 切歌与暂停先淡出再停，恢复与新曲起播时从静音淡入。
 */
internal object PlaybackFade {
    const val OUT_MS = 150
    const val IN_MS = 220

    /** 斜坡走完后到停轨/冲刷之间留的调度余量 */
    const val SETTLE_MS = 12L
}