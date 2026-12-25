package com.yichao.evilgodxu.data.music.playback.artwork
import android.content.Context
import com.yichao.evilgodxu.data.music.metadata.CoverColorCache
import com.yichao.evilgodxu.data.music.metadata.CoverSkipRegistry
import com.yichao.evilgodxu.data.music.metadata.CurrentCoverCache
import com.yichao.evilgodxu.data.music.metadata.LargeCoverStore
import com.yichao.evilgodxu.data.music.metadata.SystemThumbnailCache
import com.yichao.evilgodxu.data.music.metadata.ThumbnailDiskCache
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/** 封面写入后作废相关缓存，作废完成才自增版本号 */
internal class CoverCacheInvalidator(
    private val context: () -> Context?,
    private val colorMemory: BackgroundColorMemory,
) {

    private val mutableRevision = MutableStateFlow(0)

    /** 封面版本变化流，供界面与观察方订阅 */
    val revision: StateFlow<Int> = mutableRevision.asStateFlow()

    // 封面写入成功后自增，通知封面组件强制重载最新封面
    val coverRevision: Int get() = mutableRevision.value

    private fun bumpRevision() {
        mutableRevision.update { it + 1 }
    }

    /**
     * 某曲封面内容就绪（如在线曲缓存刚落盘内嵌封面）后刷新版本，只作废该地址的跳过标记，
     * 不清其它曲目的封面缓存；封面组件与背景取色随版本号重取。
     */
    fun notifyCoverReady(audioUri: String) {
        CoverSkipRegistry.clear(audioUri)
        bumpRevision()
    }

    /** 全部作废后才推进版本号；整段不可取消 */
    suspend fun bumpCoverRevision() {
        SystemThumbnailCache.clear()
        CoverSkipRegistry.clear()
        CoverColorCache.clear()
        // 持久化取色出自旧封面，一并作废
        colorMemory.clear()
        withContext(NonCancellable) {
            // 落盘封面同为旧图，一并清除
            context()?.let { context ->
                CurrentCoverCache.clear(context)
                LargeCoverStore.clear(context)
                // 列表缩略图同为旧图
                ThumbnailDiskCache.clear(context)
            }
        }
        bumpRevision()
    }
}
