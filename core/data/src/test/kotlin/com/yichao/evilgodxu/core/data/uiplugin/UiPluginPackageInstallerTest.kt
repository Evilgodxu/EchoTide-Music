package com.yichao.evilgodxu.core.data.uiplugin

import com.yichao.evilgodxu.core.model.uiplugin.EtuiEntryInput
import com.yichao.evilgodxu.core.model.uiplugin.EtuiPackageCodec
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiPluginPackageInstallerTest {

    private fun tempDir(): File = Files.createTempDirectory("ui-plugin-installer-test").toFile()

    private fun manifest(version: String = "1.0.0", id: String = "demo.paper"): String = """
        {
          "schemaVersion": 1,
          "id": "$id",
          "name": "演示纸面",
          "version": "$version",
          "author": "Tester",
          "license": "GPL-3.0",
          "startRoute": "player",
          "pageFiles": { "player": "pages/player.json" },
          "fonts": {
            "serif": {
              "fallbackSystem": "serif",
              "faces": [{ "weight": 400, "asset": "fonts/serif.ttf" }]
            }
          },
          "licenses": ["licenses/gpl.txt"]
        }
    """.trimIndent()

    private fun packageBytes(manifestJson: String): ByteArray = EtuiPackageCodec.toByteArray(
        manifestJson,
        listOf(
            EtuiEntryInput("pages/player.json", EtuiPackageCodec.KIND_JSON, """{"type":"Text","props":{"text":"${'$'}player.title"}}""".toByteArray()),
            EtuiEntryInput("fonts/serif.ttf", EtuiPackageCodec.KIND_FONT, byteArrayOf(0, 1, 2, 3, 4)),
            EtuiEntryInput("licenses/gpl.txt", EtuiPackageCodec.KIND_LICENSE, "GPLv3 text".toByteArray()),
        ),
    )

    @Test
    fun `安装发布完整包与解压资源且可重新校验读取`() = runTest {
        val root = tempDir()
        val checkedFonts = mutableListOf<String>()
        val installer = UiPluginPackageInstaller(root) { checkedFonts += it.name }

        val outcome = installer.installFromInput(packageBytes(manifest()).inputStream(), "local.etui", nowMs = 100L)
        assertTrue(outcome is UiPluginInstallOutcome.Success)
        val meta = (outcome as UiPluginInstallOutcome.Success).plugin
        assertEquals(listOf("serif.ttf"), checkedFonts)
        assertTrue(File(root, meta.id).isDirectory)

        val loaded = installer.loadVerified(meta)
        assertNotNull(loaded)
        assertEquals("demo.paper", loaded!!.document.id)
        assertTrue(loaded.assetFile("fonts/serif.ttf")?.isFile == true)
        assertNull(loaded.assetFile("../escape.txt"))
        assertEquals(mapOf("licenses/gpl.txt" to "GPLv3 text"), installer.readLicenseTexts(meta))
        assertFalse(root.listFiles().orEmpty().any { it.name.startsWith(".staging-") || it.name.startsWith(".tmp-") })
        root.deleteRecursively()
    }

    @Test
    fun `篡改包与坏字体均拒绝发布并清理临时目录`() = runTest {
        val root = tempDir()
        val installer = UiPluginPackageInstaller(root) { throw IllegalArgumentException("bad font") }
        val raw = packageBytes(manifest())

        val badFont = installer.installFromInput(raw.inputStream(), "font")
        assertTrue(badFont is UiPluginInstallOutcome.Failure)
        assertFalse(root.listFiles().orEmpty().any { it.isDirectory })

        val cleanInstaller = UiPluginPackageInstaller(root)
        val tampered = raw.copyOf().apply { this[size - 40] = (this[size - 40] + 1).toByte() }
        val badHash = cleanInstaller.installFromInput(tampered.inputStream(), "hash")
        assertTrue(badHash is UiPluginInstallOutcome.Failure)
        assertFalse(root.listFiles().orEmpty().any { it.isDirectory || it.name.startsWith(".staging-") })
        root.deleteRecursively()
    }

    @Test
    fun `新版本发布后清理未被引用的旧版本目录`() = runTest {
        val root = tempDir()
        val installer = UiPluginPackageInstaller(root)
        val first = (installer.installFromInput(packageBytes(manifest("1.0.0")).inputStream(), "a") as UiPluginInstallOutcome.Success).plugin
        val second = (installer.installFromInput(packageBytes(manifest("1.1.0")).inputStream(), "b") as UiPluginInstallOutcome.Success).plugin
        assertNotNull(installer.installDir(first))
        assertNotNull(installer.installDir(second))

        installer.pruneUnusedVersions(listOf(second))
        assertNull(installer.installDir(first))
        assertNotNull(installer.installDir(second))
        root.deleteRecursively()
    }

    @Test
    fun `URL策略仅允许无凭据HTTPS与安全重定向`() {
        assertTrue(UiPluginUrlPolicy.isAllowedUrl("https://example.com/a.etui"))
        assertFalse(UiPluginUrlPolicy.isAllowedUrl("http://example.com/a.etui"))
        assertFalse(UiPluginUrlPolicy.isAllowedUrl("https://user:pass@example.com/a.etui"))
        assertEquals("https://example.com/a.etui", UiPluginUrlPolicy.resolveRedirect("https://example.com/dir/", "../a.etui"))
        assertNull(UiPluginUrlPolicy.resolveRedirect("https://example.com/a", "http://example.com/b.etui"))
    }
}
