package com.yichao.evilgodxu.core.ui.plugin

import androidx.compose.ui.graphics.ImageBitmap
import com.yichao.evilgodxu.core.model.MusicTrack
import com.yichao.evilgodxu.core.model.uiplugin.UiLyricsSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * 第三方 UI 渲染器与宿主之间的窄能力契约。
 * 渲染器只读纯快照与调用白名单动作，不接触播放引擎、仓库或 Context。
 */
interface UiHostBridge {
    val capabilities: Set<String>

    /** 键名限定为 UiPluginProtocol.SCOPES 中的宿主作用域 */
    val scopes: Map<String, Flow<Map<String, Any?>>>

    val lyrics: StateFlow<UiLyricsSnapshot>
    val positionMsProvider: () -> Long
    val lyricPositionMsProvider: () -> Long

    fun findTrack(trackId: Long): MusicTrack?

    /** 返回非空字符串时表示需要提示给用户的简短信息 */
    suspend fun execute(action: String, params: Map<String, Any?>): String?

    suspend fun loadAssetImage(assetName: String): ImageBitmap? = null
}
