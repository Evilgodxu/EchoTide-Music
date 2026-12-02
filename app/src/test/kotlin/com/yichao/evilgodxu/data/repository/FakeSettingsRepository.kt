package com.yichao.evilgodxu.data.repository

import com.yichao.evilgodxu.data.settings.AppLanguage
import com.yichao.evilgodxu.data.settings.PlaybackSettings
import com.yichao.evilgodxu.data.settings.SettingsState
import com.yichao.evilgodxu.data.settings.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

// 内存版设置仓库，不触盘、不用 mock
class FakeSettingsRepository(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    language: AppLanguage = AppLanguage.SYSTEM,
    playback: PlaybackSettings = PlaybackSettings(),
) : SettingsRepository {

    private val settingsState = MutableStateFlow(SettingsState(themeMode = themeMode))
    private val languageState = MutableStateFlow(language)
    private val playbackState = MutableStateFlow(playback)

    override val settings: Flow<SettingsState> = settingsState

    override val appLanguage: Flow<AppLanguage> = languageState

    override val playbackSettings: Flow<PlaybackSettings> = playbackState

    override suspend fun saveThemeMode(mode: ThemeMode) {
        settingsState.value = settingsState.value.copy(themeMode = mode)
    }

    override suspend fun saveFlowMonitor(enabled: Boolean) {
        settingsState.value = settingsState.value.copy(flowMonitor = enabled)
    }

    override suspend fun getAppLanguage(): AppLanguage = languageState.value

    override suspend fun setAppLanguage(language: AppLanguage) {
        languageState.value = language
    }

    override suspend fun updatePlaybackSettings(transform: (PlaybackSettings) -> PlaybackSettings) {
        playbackState.value = transform(playbackState.value)
    }

    override suspend fun setUsbExclusiveOutput(enabled: Boolean) {
        playbackState.value = playbackState.value.copy(usbExclusiveOutput = enabled)
    }
}
