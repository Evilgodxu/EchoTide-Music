package com.yichao.evilgodxu.data.music.playback

// 曲目变更类型：不用下标差，随机下读不出方向
enum class TrackSwitchKind {
    // 上一曲：内容自左侧移入
    Previous,

    // 下一曲：自右侧移入，自然接续同属
    Next,

    // 无方向变更：选曲播放，元素不位移
    Select,

    // 身份变了但画面同源，直接替换避免错位接缝
    SameContent,
}