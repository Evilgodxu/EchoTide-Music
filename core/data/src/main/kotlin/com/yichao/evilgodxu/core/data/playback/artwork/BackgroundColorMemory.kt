package com.yichao.evilgodxu.core.data.playback.artwork

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.yichao.evilgodxu.core.data.metadata.CoverBackgroundColors
import com.yichao.evilgodxu.core.data.metadata.CoverColorCache
import com.yichao.evilgodxu.core.data.settings.SettingsKeys
import com.yichao.evilgodxu.core.data.settings.settingsDataStore
import com.yichao.evilgodxu.core.model.ArgbColor
import com.yichao.evilgodxu.core.model.MusicTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 落盘背景取色的内存视图：归属曲目地址与三段色一并提交 */
data class SavedBackgroundColor(
    val uri: String? = null,
    val colors: CoverBackgroundColors? = null,
) {
    // 仅同源曲目返回，避免切歌后旧色闪帧
    fun colorsFor(track: MusicTrack?): CoverBackgroundColors? =
        if (track != null && track.audioUri == uri) colors else null
}

/** 首页背景取色：三段色随曲目落盘，首帧铺底并回填缓存 */
class BackgroundColorMemory(
    private val scope: () -> CoroutineScope,
    private val context: () -> Context?,
    private val currentTrackUri: () -> String?,
    private val onCurrentTrackColorsChanged: () -> Unit,
) {

    private val mutableState = MutableStateFlow(SavedBackgroundColor())

    /** 落盘取色变化流，供界面观察 */
    val state: StateFlow<SavedBackgroundColor> = mutableState.asStateFlow()

    val colors: CoverBackgroundColors? get() = mutableState.value.colors
    val uri: String? get() = mutableState.value.uri

    /** 采纳已持久化或镜像预置的取色，同步回填缓存 */
    fun adopt(uri: String?, colors: CoverBackgroundColors?) {
        mutableState.value = SavedBackgroundColor(uri, colors)
        if (uri != null && colors != null) CoverColorCache.put(uri, colors)
    }

    /** 恢复取色，与镜像同源时不覆盖 */
    fun restoreFrom(preferences: Preferences) {
        val restoredUri = preferences[SettingsKeys.MUSIC_SAVED_GRADIENT_URI]
        if (restoredUri == uri) return
        val top = preferences[SettingsKeys.MUSIC_SAVED_GRADIENT_TOP]
        val middle = preferences[SettingsKeys.MUSIC_SAVED_GRADIENT_MIDDLE]
        val bottom = preferences[SettingsKeys.MUSIC_SAVED_GRADIENT_BOTTOM]
        val colors = if (top != null && middle != null && bottom != null) {
            CoverBackgroundColors(
                top = ArgbColor(top),
                middle = ArgbColor(middle),
                bottom = ArgbColor(bottom),
            )
        } else {
            null
        }
        adopt(restoredUri, colors)
    }

    // 无损升级换 URI 时改指取色，避免背景回落默认色
    fun remapUri(fromUri: String, toUri: String) {
        val saved = mutableState.value
        if (saved.uri != fromUri) return
        mutableState.value = saved.copy(uri = toUri)
        val colors = saved.colors ?: return
        val context = context() ?: return
        scope().launch {
            withContext(Dispatchers.IO) {
                context.settingsDataStore.edit { preferences ->
                    preferences[SettingsKeys.MUSIC_SAVED_GRADIENT_URI] = toUri
                    preferences[SettingsKeys.MUSIC_SAVED_GRADIENT_TOP] = colors.top.argb
                    preferences[SettingsKeys.MUSIC_SAVED_GRADIENT_MIDDLE] = colors.middle.argb
                    preferences[SettingsKeys.MUSIC_SAVED_GRADIENT_BOTTOM] = colors.bottom.argb
                }
            }
        }
    }

    // 取色按曲目回填缓存，只有当前曲目才落盘，避免旧曲结果覆盖当前色
    fun saveFor(uri: String, colors: CoverBackgroundColors) {
        // 回填缓存，其余显示端直接复用
        CoverColorCache.put(uri, colors)
        if (currentTrackUri() != uri) return
        mutableState.value = SavedBackgroundColor(uri, colors)
        // 同步更新镜像，冷启动首帧靠它
        onCurrentTrackColorsChanged()
        val context = context() ?: return
        scope().launch {
            withContext(Dispatchers.IO) {
                context.settingsDataStore.edit { preferences ->
                    preferences[SettingsKeys.MUSIC_SAVED_GRADIENT_URI] = uri
                    preferences[SettingsKeys.MUSIC_SAVED_GRADIENT_TOP] = colors.top.argb
                    preferences[SettingsKeys.MUSIC_SAVED_GRADIENT_MIDDLE] = colors.middle.argb
                    preferences[SettingsKeys.MUSIC_SAVED_GRADIENT_BOTTOM] = colors.bottom.argb
                }
            }
        }
    }

    // 封面变更后作废旧色调，等重取再落盘
    fun clear() {
        if (mutableState.value == SavedBackgroundColor()) return
        mutableState.value = SavedBackgroundColor()
        // 镜像同步清掉，否则首帧仍铺旧色
        onCurrentTrackColorsChanged()
        val context = context() ?: return
        scope().launch {
            withContext(Dispatchers.IO) {
                context.settingsDataStore.edit { preferences ->
                    preferences.remove(SettingsKeys.MUSIC_SAVED_GRADIENT_URI)
                    preferences.remove(SettingsKeys.MUSIC_SAVED_GRADIENT_TOP)
                    preferences.remove(SettingsKeys.MUSIC_SAVED_GRADIENT_MIDDLE)
                    preferences.remove(SettingsKeys.MUSIC_SAVED_GRADIENT_BOTTOM)
                }
            }
        }
    }
}
