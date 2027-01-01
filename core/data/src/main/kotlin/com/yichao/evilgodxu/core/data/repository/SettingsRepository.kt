package com.yichao.evilgodxu.core.data.repository

import android.content.Context
import androidx.datastore.preferences.core.edit
import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.data.persistence.catchPersistenceIo
import com.yichao.evilgodxu.core.data.settings.MiniPlayerLayoutConfig
import com.yichao.evilgodxu.core.data.settings.PlaybackSettings
import com.yichao.evilgodxu.core.data.settings.SettingsKeys
import com.yichao.evilgodxu.core.data.settings.SettingsState
import com.yichao.evilgodxu.core.data.settings.ThemeMode
import com.yichao.evilgodxu.core.data.settings.applyPlaybackSettings
import com.yichao.evilgodxu.core.data.settings.miniPlayerLayoutStore
import com.yichao.evilgodxu.core.data.settings.saveUsbExclusiveOutputMode
import com.yichao.evilgodxu.core.data.settings.settingsDataStore
import com.yichao.evilgodxu.core.data.settings.settingsPreferences
import com.yichao.evilgodxu.core.data.settings.toPlaybackSettings
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

// 设置仓库契约；ViewModel 只依赖本接口
interface SettingsRepository {

    // 主题模式流
    val settings: Flow<SettingsState>

    // 播放设置流
    val playbackSettings: Flow<PlaybackSettings>

    // 悬浮播放器位置与交互偏好
    val miniPlayerLayout: Flow<MiniPlayerLayoutConfig>

    suspend fun saveThemeMode(mode: ThemeMode)

    // 整组编辑落盘，调用方只改所需字段
    suspend fun updatePlaybackSettings(transform: (PlaybackSettings) -> PlaybackSettings)

    suspend fun updateMiniPlayerLayout(transform: (MiniPlayerLayoutConfig) -> MiniPlayerLayoutConfig)

    suspend fun setUsbExclusiveOutput(enabled: Boolean)
}

// DataStore 实现，为设置项唯一事实源
class DataStoreSettingsRepository(private val context: Context) : SettingsRepository {

    // edit 会重发整份 Preferences，按派生值去重
    override val settings: Flow<SettingsState> = context.settingsPreferences.map { preferences ->
        SettingsState(
            themeMode = ThemeMode.fromValue(preferences[SettingsKeys.THEME_MODE] ?: ThemeMode.SYSTEM.value),
        )
    }.distinctUntilChanged()

    // 按快照去重，避免无效刷新
    override val playbackSettings: Flow<PlaybackSettings> = context.settingsPreferences.map { preferences ->
        preferences.toPlaybackSettings()
    }.distinctUntilChanged()

    override val miniPlayerLayout: Flow<MiniPlayerLayoutConfig> = context.miniPlayerLayoutStore.data
        .catchPersistenceIo("MiniPlayerLayout") { MiniPlayerLayoutConfig() }
        .map { it.sanitized() }
        .distinctUntilChanged()

    override suspend fun saveThemeMode(mode: ThemeMode) {
        context.settingsDataStore.edit { preferences ->
            preferences[SettingsKeys.THEME_MODE] = mode.value
        }
    }

    override suspend fun updatePlaybackSettings(transform: (PlaybackSettings) -> PlaybackSettings) {
        context.settingsDataStore.edit { preferences -> preferences.applyPlaybackSettings(transform) }
    }

    override suspend fun updateMiniPlayerLayout(
        transform: (MiniPlayerLayoutConfig) -> MiniPlayerLayoutConfig,
    ) {
        try {
            context.miniPlayerLayoutStore.updateData { current ->
                transform(current.sanitized()).sanitized()
            }
        } catch (e: IOException) {
            CrashLogManager.logException("SettingsRepository", "悬浮播放器配置写入失败", e)
        }
    }

    override suspend fun setUsbExclusiveOutput(enabled: Boolean) {
        context.saveUsbExclusiveOutputMode(enabled)
    }
}
