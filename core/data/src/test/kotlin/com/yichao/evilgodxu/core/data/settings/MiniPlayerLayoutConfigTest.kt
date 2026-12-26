package com.yichao.evilgodxu.core.data.settings

import androidx.datastore.core.CorruptionException
import com.yichao.evilgodxu.core.data.persistence.JsonSerializer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class MiniPlayerLayoutConfigTest {

    private val serializer =
        JsonSerializer(MiniPlayerLayoutConfig.serializer(), MiniPlayerLayoutConfig())

    @Test
    fun `悬浮布局配置序列化往返保留全部字段`() = runTest {
        val original = MiniPlayerLayoutConfig(
            xRatio = 0.875f,
            yRatio = 0.42f,
        )
        val output = ByteArrayOutputStream()
        serializer.writeTo(original, output)

        val restored = serializer.readFrom(ByteArrayInputStream(output.toByteArray()))

        assertEquals(original, restored)
    }

    @Test
    fun `旧版存档携带已废弃开关字段时仍能读出位置比例`() = runTest {
        val legacyJson = """{"xRatio":0.25,"yRatio":0.75,"edgeSnapEnabled":false,"positionLocked":true}"""

        val restored = serializer.readFrom(ByteArrayInputStream(legacyJson.toByteArray()))

        assertEquals(MiniPlayerLayoutConfig(xRatio = 0.25f, yRatio = 0.75f), restored)
    }

    @Test
    fun `悬浮布局配置损坏 JSON 抛出损坏异常`() {
        assertThrows(CorruptionException::class.java) {
            kotlinx.coroutines.runBlocking {
                serializer.readFrom(ByteArrayInputStream("{broken".toByteArray()))
            }
        }
    }

    @Test
    fun `越界或非有限比例清洗后回到合法范围`() {
        val cleaned = MiniPlayerLayoutConfig(
            xRatio = 4f,
            yRatio = Float.NaN,
        ).sanitized()

        assertEquals(1f, cleaned.xRatio, 0f)
        assertEquals(MiniPlayerLayoutConfig.DEFAULT_Y_RATIO, cleaned.yRatio, 0f)
    }
}