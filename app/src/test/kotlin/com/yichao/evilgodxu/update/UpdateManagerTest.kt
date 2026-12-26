package com.yichao.evilgodxu.update

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 更新包选择、哈希校验与旧包清理：出错会装错包或反复提示更新 */
class UpdateManagerTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun asset(
        name: String,
        url: String = "https://example.com/$name",
        digest: String = "",
    ) = UpdateManager.GitHubAsset(name = name, browser_download_url = url, digest = digest)

    @Test
    fun `双附件乱序时标准与完整版各选对应命名安装包`() {
        val assets = listOf(
            asset("source.tar.gz"),
            asset("EchoTideMusic-10.1.0-full-arm64-v8a.apk"),
            asset("EchoTideMusic-10.1.0-arm64-v8a.apk"),
        )

        val standard = UpdateManager.selectApkAsset(assets, UpdateVariant.Standard)
        val full = UpdateManager.selectApkAsset(assets, UpdateVariant.Full)

        assertEquals("EchoTideMusic-10.1.0-arm64-v8a.apk", standard?.name)
        assertEquals("EchoTideMusic-10.1.0-full-arm64-v8a.apk", full?.name)
    }

    @Test
    fun `旧版非标准命名附件只供标准版回退不让完整版误装`() {
        val assets = listOf(asset("custom-release.apk"))

        assertEquals("custom-release.apk", UpdateManager.selectApkAsset(assets, UpdateVariant.Standard)?.name)
        assertNull(UpdateManager.selectApkAsset(assets, UpdateVariant.Full))
    }

    @Test
    fun `只提供完整版附件时标准版不串包`() {
        val assets = listOf(asset("EchoTideMusic-10.1.0-full-arm64-v8a.apk"))

        assertNull(UpdateManager.selectApkAsset(assets, UpdateVariant.Standard))
        assertEquals("EchoTideMusic-10.1.0-full-arm64-v8a.apk", UpdateManager.selectApkAsset(assets, UpdateVariant.Full)?.name)
    }

    @Test
    fun `汇总两包时分别携带哈希且过滤非 HTTPS 与缺失地址`() {
        val packages = UpdateManager.collectPackages(
            listOf(
                asset("EchoTideMusic-10.1.0-arm64-v8a.apk", digest = "sha256:AAAA"),
                asset("EchoTideMusic-10.1.0-full-arm64-v8a.apk", url = "http://example.com/full.apk", digest = "sha256:BBBB"),
            ),
        )

        assertEquals(1, packages.size)
        assertEquals(UpdateVariant.Standard, packages[0].variant)
        assertEquals("aaaa", packages[0].sha256)
    }

    @Test
    fun `没有 APK 附件时汇总为空`() {
        assertTrue(UpdateManager.collectPackages(listOf(asset("source.zip"), asset("notes.txt"))).isEmpty())
        assertTrue(UpdateManager.collectPackages(emptyList()).isEmpty())
    }

    @Test
    fun `首选变体缺失时 resolvedVariant 回退到可用包`() {
        val info = UpdateInfo(
            latestVersion = "10.1.0",
            changelog = "",
            packages = listOf(UpdatePackage(UpdateVariant.Standard, "https://example.com/std.apk", "aa")),
        )

        assertEquals(UpdateVariant.Standard, info.resolvedVariant(UpdateVariant.Full))
    }

    @Test
    fun `摘要提取 sha256 前缀并归一化为小写`() {
        assertEquals("abcdef0123", UpdateManager.sha256FromDigest("sha256: ABCdef0123 "))
        assertEquals("", UpdateManager.sha256FromDigest(""))
        assertEquals("", UpdateManager.sha256FromDigest("sha512:abcdef"))
    }

    @Test
    fun `版本更高且未被忽略时才提示更新`() {
        assertTrue(UpdateManager.shouldOfferUpdate("2.0.0", "1.9.9", ignored = null))
        assertFalse(UpdateManager.shouldOfferUpdate("1.9.9", "1.9.9", ignored = null))
        assertFalse(UpdateManager.shouldOfferUpdate("2.0.0", "1.9.9", ignored = "2.0.0"))
        assertTrue(UpdateManager.shouldOfferUpdate("2.0.0", "1.9.9", ignored = "1.9.9"))
    }

    @Test
    fun `哈希一致时校验通过且大小写无关`() {
        val file = File(temporaryFolder.root, "app.apk").apply { writeText("abc") }
        val expected = "BA7816BF8F01CFEA414140DE5DAE2223B00361A396177A9CB410FF61F20015AD"

        assertTrue(UpdateManager.verifyApkHash(file, expected))
        assertTrue(UpdateManager.verifyApkHash(file, expected.lowercase()))
    }

    @Test
    fun `哈希缺失或不匹配时拒绝安装`() {
        val file = File(temporaryFolder.root, "app.apk").apply { writeText("abc") }

        assertFalse(UpdateManager.verifyApkHash(file, ""))
        assertFalse(UpdateManager.verifyApkHash(file, "sha256:deadbeef"))
        assertFalse(UpdateManager.verifyApkHash(File(temporaryFolder.root, "missing.apk"), "deadbeef"))
    }

    @Test
    fun `只接受 HTTPS 下载地址`() {
        assertEquals("https://example.com/app.apk", UpdateManager.requireHttps("https://example.com/app.apk"))
        assertThrows(IllegalArgumentException::class.java) {
            UpdateManager.requireHttps("http://example.com/app.apk")
        }
        assertThrows(IllegalArgumentException::class.java) {
            UpdateManager.requireHttps("file:///sdcard/app.apk")
        }
    }

    @Test
    fun `两个变体本地文件名不同且清理旧包保留目标版本两包`() {
        val dir = temporaryFolder.newFolder("update")
        val leanName = UpdateManager.apkFileName("9.9.9", UpdateVariant.Standard)
        val fullName = UpdateManager.apkFileName("9.9.9", UpdateVariant.Full)
        val keepLean = File(dir, leanName).apply { writeText("lean") }
        val keepFull = File(dir, fullName).apply { writeText("full") }
        val old = File(dir, UpdateManager.apkFileName("8.8.8", UpdateVariant.Standard)).apply { writeText("old") }
        val otherApk = File(dir, "temp-download.apk").apply { writeText("tmp") }
        val note = File(dir, "note.txt").apply { writeText("note") }
        val subdir = File(dir, "nested.apk").apply { mkdirs() }

        UpdateManager.pruneApkFiles(dir, keepPrefix = "EchoTideMusic_9.9.9_")

        assertFalse(leanName == fullName)
        assertTrue(keepLean.exists())
        assertTrue(keepFull.exists())
        assertFalse(old.exists())
        assertFalse(otherApk.exists())
        assertTrue(note.exists())
        assertTrue(subdir.isDirectory)
    }

    @Test
    fun `保留前缀为空时清掉全部 APK 文件`() {
        val dir = temporaryFolder.newFolder("update")
        val first = File(dir, "first.apk").apply { writeText("1") }
        val second = File(dir, "second.APK").apply { writeText("2") }
        val other = File(dir, "keep.json").apply { writeText("{}") }

        UpdateManager.pruneApkFiles(dir, keepPrefix = null)

        assertFalse(first.exists())
        assertFalse(second.exists())
        assertTrue(other.exists())
    }
}
