package com.yichao.evilgodxu.data.music.playback

// 输出设备类别，供信息条标注
enum class AudioOutputDevice {
    // 机身扬声器与其它默认输出
    Speaker,

    // 蓝牙类输出
    Bluetooth,

    // USB 音频独占
    UsbExclusive,
}