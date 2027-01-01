package com.yichao.evilgodxu.core.data.playback.store

import com.yichao.evilgodxu.core.data.persistence.persistenceJson
import com.yichao.evilgodxu.core.model.MusicTrack
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BootMirrorStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun track(id: Long) = MusicTrack(
        id = id,
        path = "/music/$id.flac",
        audioUri = "file:///music/$id.flac",
        title = "曲目$id",
        artist = "歌手",
        duration = 180_000L,
        albumId = 1L,
    )

    @Test
    fun `原子写入覆盖旧内容且不残留临时文件`() {
        val file = File(folder.root, "boot_mirror.json")
        writeFileAtomically(file, """{"v":1}""")
        writeFileAtomically(file, """{"v":2}""")

        assertEquals("""{"v":2}""", file.readText(Charsets.UTF_8))
        assertFalse(File(folder.root, "boot_mirror.json.tmp").exists())
    }

    @Test
    fun `连续镜像写入串行落盘且最后一个任务等待全部写入`() = runTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val file = File(folder.root, "boot_mirror.json")
            val active = AtomicInteger(0)
            val maxActive = AtomicInteger(0)
            val store = BootMirrorStore(
                scope = { scope },
                context = { null },
                writePayload = { payload ->
                    val now = active.incrementAndGet()
                    maxActive.updateAndGet { prev -> maxOf(prev, now) }
                    try {
                        writeFileAtomically(file, payload)
                    } finally {
                        active.decrementAndGet()
                    }
                },
            )

            for (i in 1L..20L) {
                store.write(track(1L), position = i * 100L, modeOrdinal = 0, colorUri = "uri", colors = null)
            }
            val tail = store.inFlightWrite!!
            tail.join()

            assertTrue(tail.isCompleted)
            assertEquals(1, maxActive.get())
            assertFalse(File(folder.root, "boot_mirror.json.tmp").exists())
            val json = persistenceJson.parseToJsonElement(file.readText(Charsets.UTF_8)).jsonObject
            assertEquals(2000L, json["position"]!!.jsonPrimitive.long)
        } finally {
            scope.cancel()
        }
    }
}
