package com.yichao.evilgodxu.update

import com.yichao.evilgodxu.core.data.persistence.JsonSerializer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 待更新落盘读取与序列化：缺版本或有效安装包即视为无效，旧单包字段直接废弃 */
class UpdateStoreTest {

    private val serializer = JsonSerializer(UpdateArchive.serializer(), UpdateArchive())

    @Test
    fun `缺少版本或有效安装包列表时视为无待更新`() {
        val entry = PendingPackageEntry(UpdateVariant.Standard.name, "https://example.com/std.apk", "aa")
        assertNull(pendingUpdateOf(version = null, entries = listOf(entry), changelog = ""))
        assertNull(pendingUpdateOf(version = "9.9.9", entries = emptyList(), changelog = ""))
        assertNull(pendingUpdateOf(version = "  ", entries = listOf(entry), changelog = ""))
        assertNull(
            pendingUpdateOf(
                version = "9.9.9",
                entries = listOf(entry.copy(url = "  ")),
                changelog = "",
            ),
        )
    }

    @Test
    fun `有效待更新去除版本与地址空白并保留两包`() {
        val pending = pendingUpdateOf(
            version = " 9.9.9 ",
            entries = listOf(
                PendingPackageEntry(UpdateVariant.Standard.name, " https://example.com/std.apk ", "AA"),
                PendingPackageEntry(UpdateVariant.Full.name, "https://example.com/full.apk", "BB"),
            ),
            changelog = "说明",
        )

        assertEquals(
            PendingUpdate(
                version = "9.9.9",
                packages = listOf(
                    UpdatePackage(UpdateVariant.Standard, "https://example.com/std.apk", "aa"),
                    UpdatePackage(UpdateVariant.Full, "https://example.com/full.apk", "bb"),
                ),
                changelog = "说明",
            ),
            pending,
        )
    }

    @Test
    fun `未知变体名与重复变体条目被过滤`() {
        val packages = pendingPackagesOf(
            listOf(
                PendingPackageEntry("Other", "https://example.com/other.apk"),
                PendingPackageEntry(UpdateVariant.Standard.name, "https://example.com/std.apk"),
                PendingPackageEntry(UpdateVariant.Standard.name, "https://example.com/dup.apk"),
            ),
        )

        assertEquals(listOf(UpdatePackage(UpdateVariant.Standard, "https://example.com/std.apk", "")), packages)
    }

    @Test
    fun `双变体待更新 JSON 往返保持一致`() = runTest {
        val archive = UpdateArchive(
            lastCheckDay = "2026-12-26",
            pendingVersion = "10.1.0",
            pendingChangelog = "changelog",
            pendingPackages = listOf(
                PendingPackageEntry(UpdateVariant.Standard.name, "https://example.com/std.apk", "aa"),
                PendingPackageEntry(UpdateVariant.Full.name, "https://example.com/full.apk", "bb"),
            ),
        )
        val out = ByteArrayOutputStream()
        serializer.writeTo(archive, out)

        val decoded = serializer.readFrom(ByteArrayInputStream(out.toByteArray()))

        assertEquals(archive, decoded)
        assertEquals("10.1.0", pendingUpdateOf(decoded.pendingVersion, decoded.pendingPackages, decoded.pendingChangelog)?.version)
    }

    @Test
    fun `旧版单包字段被忽略且不会产生无类型待更新`() = runTest {
        val legacyJson = """
            {"lastCheckDay":"2026-12-26","pendingVersion":"9.9.9","pendingUrl":"https://example.com/old.apk","pendingSha256":"aa","ignoredVersion":"9.9.9"}
        """.trimIndent().encodeToByteArray()

        val decoded = serializer.readFrom(ByteArrayInputStream(legacyJson))

        assertNull(pendingUpdateOf(decoded.pendingVersion, decoded.pendingPackages, decoded.pendingChangelog))
    }
}
