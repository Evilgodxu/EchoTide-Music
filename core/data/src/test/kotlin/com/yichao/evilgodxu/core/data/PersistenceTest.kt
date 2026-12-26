package com.yichao.evilgodxu.core.data

import androidx.datastore.core.CorruptionException
import com.yichao.evilgodxu.core.data.persistence.JsonSerializer
import com.yichao.evilgodxu.core.data.persistence.PersistedData
import com.yichao.evilgodxu.core.data.persistence.PersistedFileKind
import com.yichao.evilgodxu.core.data.persistence.catchPersistenceIo
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@Serializable
private data class PersistedSample(
    val name: String = "默认",
    val count: Int = 0,
)

/** 类型化持久化的编解码与 IO 兜底 */
class PersistenceTest {

    private val serializer: JsonSerializer<PersistedSample> =
        JsonSerializer(PersistedSample.serializer(), PersistedSample())

    private fun decode(text: String): PersistedSample = runBlocking {
        serializer.readFrom(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)))
    }

    private fun encode(value: PersistedSample): String = runBlocking {
        ByteArrayOutputStream().use { output ->
            serializer.writeTo(value, output)
            output.toString(Charsets.UTF_8.name())
        }
    }

    @Test
    fun `序列化往返保留字段与默认值`() {
        val text = encode(PersistedSample(name = "甲", count = 3))

        assertEquals(PersistedSample(name = "甲", count = 3), decode(text))
        assertTrue(text.contains("\"count\":3"))
    }

    @Test
    fun `解码忽略未知字段`() {
        assertEquals(
            PersistedSample(name = "甲", count = 2),
            decode("""{"name":"甲","count":2,"extra":true}"""),
        )
    }

    @Test
    fun `缺失字段取声明的默认值`() {
        assertEquals(PersistedSample(), decode("{}"))
    }

    @Test
    fun `损坏 JSON 抛出损坏异常而非静默吞掉`() {
        assertThrows(CorruptionException::class.java) {
            decode("{not-json")
        }
    }

    @Test
    fun `读取遇到 IO 异常时回落到默认值`() = runTest {
        val result = flow<Int> { throw IOException("disk") }
            .catchPersistenceIo("test") { 7 }
            .toList()

        assertEquals(listOf(7), result)
    }

    @Test
    fun `非 IO 异常继续向上抛出`() {
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                flow<Int> { throw IllegalStateException("bug") }
                    .catchPersistenceIo("test") { 7 }
                    .toList()
            }
        }
    }

    @Test
    fun `持久化文件名按形态推导`() {
        assertEquals(
            "settings.preferences_pb",
            PersistedData("settings", PersistedFileKind.DATA_STORE).fileName,
        )
        assertEquals(
            "playlists.json",
            PersistedData("playlists", PersistedFileKind.DATA_STORE_JSON).fileName,
        )
        assertEquals(
            "boot.bin",
            PersistedData("boot.bin", PersistedFileKind.APP_FILE).fileName,
        )
    }
}