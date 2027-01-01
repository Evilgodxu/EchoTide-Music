package com.yichao.evilgodxu.core.data.playback.store

import android.content.Context
import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.data.metadata.CoverBackgroundColors
import com.yichao.evilgodxu.core.data.persistence.PersistedData
import com.yichao.evilgodxu.core.data.persistence.PersistedFileKind
import com.yichao.evilgodxu.core.data.persistence.persistenceJson
import com.yichao.evilgodxu.core.model.ArgbColor
import com.yichao.evilgodxu.core.model.MusicTrack
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

// 启动镜像落点：首帧需同步读，故独立文件
val BOOT_MIRROR_STORE = PersistedData("boot_mirror.json", PersistedFileKind.APP_FILE)

@Serializable
private data class StoredColors(
    val top: Int,
    val middle: Int,
    val bottom: Int,
)

@Serializable
private data class BootSnapshot(
    val track: StoredTrack,
    val position: Long = 0L,
    val modeOrdinal: Int = -1,
    val colorUri: String? = null,
    val colors: StoredColors? = null,
)

/** 播放启动镜像：只服务冷启动首帧；以 DataStore 为准 */
class BootMirrorStore internal constructor(
    private val scope: () -> CoroutineScope,
    private val context: () -> Context?,
    private val writePayload: (String) -> Unit = { payload ->
        context()?.let { writeFileAtomically(BOOT_MIRROR_STORE.locate(it), payload) }
    },
) {

    private val lock = Any()
    private var tailJob: Job? = null

    /** 在途写入任务，链式包含此前全部已提交写入；退出前须等它落盘 */
    val inFlightWrite: Job? get() = synchronized(lock) { tailJob }

    /** 是否有可预置的镜像 */
    fun has(context: Context): Boolean = BOOT_MIRROR_STORE.locate(context).let { it.isFile && it.length() > 0L }

    /** 同步读取镜像，缺失或损坏为 null */
    fun read(context: Context): Snapshot? {
        val file = BOOT_MIRROR_STORE.locate(context)
        if (!file.isFile) return null
        val stored = runCatching {
            persistenceJson.decodeFromString<BootSnapshot>(file.readText())
        }.getOrElse {
            CrashLogManager.logException("BootMirrorStore", "读取播放启动镜像失败", it)
            return null
        }
        val track = runCatching { stored.track.toMusicTrack(context) }.getOrNull() ?: return null
        return Snapshot(
            track = track,
            position = stored.position,
            modeOrdinal = stored.modeOrdinal,
            colorUri = stored.colorUri,
            colors = stored.colors?.toCoverBackgroundColors(),
        )
    }

    data class Snapshot(
        val track: MusicTrack,
        val position: Long,
        val modeOrdinal: Int,
        val colorUri: String?,
        val colors: CoverBackgroundColors?,
    )

    /** 落盘当前曲目、进度、模式与取色 */
    fun write(
        track: MusicTrack,
        position: Long,
        modeOrdinal: Int,
        colorUri: String,
        colors: CoverBackgroundColors?,
    ) {
        val snapshot = BootSnapshot(
            track = track.toStoredTrack(),
            position = position,
            modeOrdinal = modeOrdinal,
            colorUri = colorUri,
            colors = colors?.toStoredColors(),
        )
        val content = persistenceJson.encodeToString(BootSnapshot.serializer(), snapshot)
        synchronized(lock) {
            val previous = tailJob
            tailJob = scope().launch(Dispatchers.IO) {
                // 链式串行写，保证 inFlightWrite 覆盖全部排队写入且不并发共用临时文件
                previous?.join()
                try {
                    currentCoroutineContext().ensureActive()
                    writePayload(content)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    CrashLogManager.logException("BootMirrorStore", "写入播放启动镜像失败", e)
                }
            }
        }
    }
}

internal fun writeFileAtomically(file: File, content: String) {
    val temp = File(file.parentFile, "${file.name}.tmp")
    temp.writeText(content, Charsets.UTF_8)
    try {
        Files.move(
            temp.toPath(),
            file.toPath(),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}

private fun CoverBackgroundColors.toStoredColors(): StoredColors = StoredColors(
    top = top.argb,
    middle = middle.argb,
    bottom = bottom.argb,
)

private fun StoredColors.toCoverBackgroundColors(): CoverBackgroundColors = CoverBackgroundColors(
    top = ArgbColor(top),
    middle = ArgbColor(middle),
    bottom = ArgbColor(bottom),
)
