package com.yichao.evilgodxu.core.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.data.persistence.PersistedData
import com.yichao.evilgodxu.core.data.persistence.PersistedFileKind
import com.yichao.evilgodxu.core.data.persistence.catchPersistenceIo
import kotlinx.coroutines.flow.Flow

// 设置存储落点，名字即持久化标识
val SETTINGS_STORE = PersistedData("settings", PersistedFileKind.DATA_STORE)

// 损坏时重置为空配置并记日志
val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = SETTINGS_STORE.name,
    corruptionHandler = ReplaceFileCorruptionHandler<Preferences> { throwable ->
        CrashLogManager.logException("SettingsDataStore", "设置数据损坏，已重置为默认值", throwable)
        emptyPreferences()
    },
)

// settings 偏好统一读入口：IO 失败回落空配置，不中断收集流
internal val Context.settingsPreferences: Flow<Preferences>
    get() = settingsDataStore.data.catchPersistenceIo("SettingsDataStore") { emptyPreferences() }

object SettingsKeys {
    val THEME_MODE = stringPreferencesKey("theme_mode")
    // 上次选中的搜索平台
    val SEARCH_SOURCE = stringPreferencesKey("search_source")
    val MINI_PLAYER_ENABLED = booleanPreferencesKey("mini_player_enabled")
    val WORD_BY_WORD_RENDERING = booleanPreferencesKey("word_by_word_rendering")
    val SWIPE_TO_CHANGE_TRACK = booleanPreferencesKey("swipe_to_change_track")
    val BACKGROUND_FLOW_ENABLED = booleanPreferencesKey("background_flow_enabled")
    val SCAN_VIDEOS = booleanPreferencesKey("scan_videos")
    val USB_EXCLUSIVE_OUTPUT_MODE = booleanPreferencesKey("usb_raw_exclusive_mode")
    val EXCLUSIVE_DIGITAL_VOLUME_UNITS = intPreferencesKey("usb_exclusive_digital_volume_units")
    val EXCLUSIVE_HARDWARE_VOLUME_UNITS = intPreferencesKey("usb_exclusive_hardware_volume_units")
    val USB_EXCLUSIVE_HARDWARE_VOLUME_TOUCHED = booleanPreferencesKey("usb_exclusive_hardware_volume_touched")
    val VOLUME_GAIN_ENABLED = booleanPreferencesKey("volume_gain_enabled")
    val HOME_PORTRAIT_FONT_SIZE = intPreferencesKey("lyric_font_size_home_portrait")
    val HOME_PORTRAIT_LINES = intPreferencesKey("lyric_lines_home_portrait")
    val HOME_PORTRAIT_LINE_SPACING = intPreferencesKey("lyric_line_spacing_home_portrait")
    val HOME_PORTRAIT_ALIGNMENT = stringPreferencesKey("lyric_alignment_home_portrait")
    val HOME_PORTRAIT_FADE = floatPreferencesKey("lyric_fade_lines_home_portrait")
    val HOME_PORTRAIT_FADE_INSET = floatPreferencesKey("lyric_fade_inset_lines_home_portrait")
    val LANDSCAPE_FONT_SIZE = intPreferencesKey("lyric_font_size_landscape")
    val LANDSCAPE_LINES = intPreferencesKey("lyric_lines_landscape")
    val LANDSCAPE_LINE_SPACING = intPreferencesKey("lyric_line_spacing_landscape")
    val LANDSCAPE_3D = floatPreferencesKey("lyric_3d_intensity_landscape")
    val LANDSCAPE_FADE = floatPreferencesKey("lyric_fade_lines_landscape")
    val LANDSCAPE_FADE_INSET = floatPreferencesKey("lyric_fade_inset_lines_landscape")
    val LYRIC_CONTENT_MODE = stringPreferencesKey("lyric_content_mode")
    val MUSIC_SAVED_URI = stringPreferencesKey("music_saved_uri")
    val MUSIC_SAVED_POSITION = longPreferencesKey("music_saved_position")
    val MUSIC_SAVED_MODE = intPreferencesKey("music_saved_mode")
    val MUSIC_SAVED_GRADIENT_URI = stringPreferencesKey("music_saved_gradient_uri")
    val MUSIC_SAVED_GRADIENT_TOP = intPreferencesKey("music_saved_gradient_top")
    val MUSIC_SAVED_GRADIENT_MIDDLE = intPreferencesKey("music_saved_gradient_middle")
    val MUSIC_SAVED_GRADIENT_BOTTOM = intPreferencesKey("music_saved_gradient_bottom")
}

enum class ThemeMode(val value: String) {
    SYSTEM("system"),
    DARK("dark"),
    LIGHT("light");

    companion object {
        fun fromValue(value: String): ThemeMode = entries.find { it.value == value } ?: SYSTEM
    }
}

data class SettingsState(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
)
