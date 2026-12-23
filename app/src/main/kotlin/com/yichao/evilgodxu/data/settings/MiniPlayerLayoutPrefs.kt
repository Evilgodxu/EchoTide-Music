package com.yichao.evilgodxu.data.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStore
import com.yichao.evilgodxu.data.persistence.JsonSerializer
import com.yichao.evilgodxu.data.persistence.PersistedData
import com.yichao.evilgodxu.data.persistence.PersistedFileKind
import com.yichao.evilgodxu.log.CrashLogManager
import kotlinx.serialization.Serializable

internal val MINI_PLAYER_LAYOUT_STORE =
    PersistedData("mini_player_layout", PersistedFileKind.DATA_STORE_JSON)

@Serializable
data class MiniPlayerLayoutConfig(
    val xRatio: Float = DEFAULT_X_RATIO,
    val yRatio: Float = DEFAULT_Y_RATIO,
    val edgeSnapEnabled: Boolean = true,
    val positionLocked: Boolean = false,
) {
    fun sanitized(): MiniPlayerLayoutConfig = copy(
        xRatio = if (xRatio.isFinite()) xRatio.coerceIn(0f, 1f) else DEFAULT_X_RATIO,
        yRatio = if (yRatio.isFinite()) yRatio.coerceIn(0f, 1f) else DEFAULT_Y_RATIO,
    )

    companion object {
        const val DEFAULT_X_RATIO = 0.5f
        const val DEFAULT_Y_RATIO = 0f
    }
}

private val Context.miniPlayerLayoutDataStore: DataStore<MiniPlayerLayoutConfig> by dataStore(
    fileName = MINI_PLAYER_LAYOUT_STORE.fileName,
    serializer = JsonSerializer(MiniPlayerLayoutConfig.serializer(), MiniPlayerLayoutConfig()),
    corruptionHandler = ReplaceFileCorruptionHandler { throwable ->
        CrashLogManager.logException("MiniPlayerLayoutStore", "悬浮播放器位置数据损坏，已重置为默认值", throwable)
        MiniPlayerLayoutConfig()
    },
)

internal val Context.miniPlayerLayoutStore: DataStore<MiniPlayerLayoutConfig>
    get() = miniPlayerLayoutDataStore
