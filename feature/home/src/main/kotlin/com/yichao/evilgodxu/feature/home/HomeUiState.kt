package com.yichao.evilgodxu.feature.home

import com.yichao.evilgodxu.core.data.settings.PlaybackSettings

internal data class HomeUiState(
    // 唯一启动前置权限：缺它读不到曲目
    val mediaAudioGranted: Boolean = false,
    // 播放设置快照，供播放面板快捷开关直接读取
    val playbackSettings: PlaybackSettings = PlaybackSettings(),
) {
    // 缺音频权限首页不可用，提示不可关闭
    val blockingPermissionsGranted: Boolean
        get() = mediaAudioGranted
}
