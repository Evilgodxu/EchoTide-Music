package com.yichao.evilgodxu

import android.app.Application
import com.yichao.evilgodxu.core.audio.usb.UsbAudioCapabilities
import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.common.ignoreFailure
import com.yichao.evilgodxu.core.data.settings.saveUsbExclusiveHardwareVolumeTouched
import com.yichao.evilgodxu.core.data.settings.usbExclusiveHardwareVolumeTouchedFlow
import com.yichao.evilgodxu.core.data.settings.usbExclusiveOutputModeFlow
import com.yichao.evilgodxu.di.AppContainer
import com.yichao.evilgodxu.service.setUsbAttachEntryEnabled
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

// 应用入口：建容器并编排启动
class App : Application() {

    val container: AppContainer = AppContainer(this)

    override fun onCreate() {
        super.onCreate()
        val appScope = container.appScope
        val playbackState = container.playbackState
        // 最先初始化崩溃日志，捕获启动阶段异常
        CrashLogManager.init(this)
        // 提前订阅第三方界面索引：冷启动首帧就要拿到启动门控状态，避免先画官方原生界面再切换
        container.uiPluginRepository
        // 首帧前同步预置播放状态；无镜像则跳过，异步会露空态
        if (playbackState.hasBootMirror(this)) {
            playbackState.seedFromBootMirror(this)
        }
        // 提前恢复播放列表，使首帧歌单与曲目就绪
        appScope.launch {
            ignoreFailure { playbackState.restoreSavedState(applicationContext) }
        }
        // USB 入口跟随独占开关；订阅落盘值，设置页外写入亦生效
        appScope.launch {
            ignoreFailure {
                usbExclusiveOutputModeFlow().collect { setUsbAttachEntryEnabled(it) }
            }
        }
        // 上次独占未走正常归还（崩溃/强杀）时，启动后把设备音量恢复到中立位置
        appScope.launch {
            ignoreFailure {
                if (!usbExclusiveHardwareVolumeTouchedFlow().first()) return@ignoreFailure
                if (usbExclusiveOutputModeFlow().first()) return@ignoreFailure
                if (UsbAudioCapabilities.restorePlaybackVolume(applicationContext)) {
                    saveUsbExclusiveHardwareVolumeTouched(false)
                }
            }
        }
    }
}
