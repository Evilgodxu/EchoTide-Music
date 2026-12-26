package com.yichao.evilgodxu.feature.settings

import com.yichao.evilgodxu.core.data.repository.SettingsRepository
import com.yichao.evilgodxu.core.data.settings.MiniPlayerLayoutConfig
import com.yichao.evilgodxu.core.data.settings.PlaybackSettings
import com.yichao.evilgodxu.core.data.settings.SettingsState
import com.yichao.evilgodxu.core.data.settings.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

// 内存版设置仓库，不触盘、不用 mock
internal class FakeSettingsRepository(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    playback: PlaybackSettings = PlaybackSettings(),
    miniPlayerLayout: MiniPlayerLayoutConfig = MiniPlayerLayoutConfig(),
) : SettingsRepository {

    private val settingsState = MutableStateFlow(SettingsState(themeMode = themeMode))
    private val playbackState = MutableStateFlow(playback)
    private val miniPlayerLayoutState = MutableStateFlow(miniPlayerLayout)

    override val settings: Flow<SettingsState> = settingsState

    override val playbackSettings: Flow<PlaybackSettings> = playbackState

    override val miniPlayerLayout: Flow<MiniPlayerLayoutConfig> = miniPlayerLayoutState

    override suspend fun saveThemeMode(mode: ThemeMode) {
        settingsState.value = settingsState.value.copy(themeMode = mode)
    }

    override suspend fun updatePlaybackSettings(transform: (PlaybackSettings) -> PlaybackSettings) {
        playbackState.value = transform(playbackState.value)
    }

    override suspend fun updateMiniPlayerLayout(
        transform: (MiniPlayerLayoutConfig) -> MiniPlayerLayoutConfig,
    ) {
        miniPlayerLayoutState.value = transform(miniPlayerLayoutState.value).sanitized()
    }

    override suspend fun setUsbExclusiveOutput(enabled: Boolean) {
        playbackState.value = playbackState.value.copy(usbExclusiveOutput = enabled)
    }
}