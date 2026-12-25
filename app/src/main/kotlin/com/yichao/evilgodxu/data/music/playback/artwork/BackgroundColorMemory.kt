package com.yichao.evilgodxu.data.music.playback.artwork
import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.yichao.evilgodxu.data.music.metadata.CoverBackgroundColors
import com.yichao.evilgodxu.data.music.metadata.CoverColorCache
import com.yichao.evilgodxu.data.music.model.ArgbColor
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.settings.settingsDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 落盘背景取色的内存视图：归属曲目地址与三段色一并提交 */
internal data class SavedBackgroundColor(
    val uri: String? = null,
    val colors: CoverBackgroundColors? = null,
) {
    // 仅同源曲目返回，避免切歌后旧色闪帧
    fun colorsFor(track: MusicTrack?): CoverBackgroundColors? =
        if (track != null && track.audioUri == uri) colors else null
}

/** 首页背景取色：三段色随曲目落盘，首帧铺底并回填缓存 */
internal class BackgroundColorMemory(
    private val scope: () -> CoroutineScope,
    private val context: () -> Context?,
    private val currentTrackUri: () -> String?,
    private val onCurrentTrackColorsChanged: () -> Unit,
) {

    // 三段色按上中下语义落盘
    private val uriKey = stringPreferencesKey("music_saved_gradient_uri")
    private val topKey = intPreferencesKey("music_saved_gradient_top")
    private val middleKey = intPreferencesKey("music_saved_gradient_middle")
    private val bottomKey = intPreferencesKey("music_saved_gradient_bottom")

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
        val restoredUri = preferences[uriKey]
        if (restoredUri == uri) return
        val top = preferences[topKey]
        val middle = preferences[middleKey]
        val bottom = preferences[bottomKey]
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
                    preferences[uriKey] = toUri
                    preferences[topKey] = colors.top.argb
                    preferences[middleKey] = colors.middle.argb
                    preferences[bottomKey] = colors.bottom.argb
                }
            }
        }
    }

    // 取色按曲目回填缓存，只有当前曲目才落盘，避免旧曲结果覆盖当前色
    internal fun saveFor(uri: String, colors: CoverBackgroundColors) {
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
                    preferences[uriKey] = uri
                    preferences[topKey] = colors.top.argb
                    preferences[middleKey] = colors.middle.argb
                    preferences[bottomKey] = colors.bottom.argb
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
                    preferences.remove(uriKey)
                    preferences.remove(topKey)
                    preferences.remove(middleKey)
                    preferences.remove(bottomKey)
                }
            }
        }
    }
}
