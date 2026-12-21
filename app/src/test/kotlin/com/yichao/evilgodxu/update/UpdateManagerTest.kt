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
    fun `选择首个 APK 附件并跳过其它资源`() {
        val selected = UpdateManager.selectApkAsset(
            listOf(asset("source.tar.gz"), asset("first.apk"), asset("second.apk")),
        )

        assertEquals("first.apk", selected?.name)
    }

    @Test
    fun `没有 APK 附件时返回空`() {
        assertNull(UpdateManager.selectApkAsset(listOf(asset("source.zip"), asset("notes.txt"))))
        assertNull(UpdateManager.selectApkAsset(emptyList()))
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
    fun `清理旧包只删非目标 APK 文件`() {
        val dir = temporaryFolder.newFolder("update")
        val keep = File(dir, UpdateManager.apkFileName("9.9.9")).apply { writeText("new") }
        val outdated = File(dir, UpdateManager.apkFileName("8.8.8")).apply { writeText("old") }
        val note = File(dir, "note.txt").apply { writeText("note") }
        val subdir = File(dir, "nested.apk").apply { mkdirs() }

        UpdateManager.pruneApkFiles(dir, keep.name)

        assertTrue(keep.exists())
        assertFalse(outdated.exists())
        assertTrue(note.exists())
        assertTrue(subdir.isDirectory)
    }

    @Test
    fun `目标版本为空时清掉全部 APK 文件`() {
        val dir = temporaryFolder.newFolder("update")
        val first = File(dir, "first.apk").apply { writeText("1") }
        val second = File(dir, "second.APK").apply { writeText("2") }
        val other = File(dir, "keep.json").apply { writeText("{}") }

        UpdateManager.pruneApkFiles(dir, keepName = null)

        assertFalse(first.exists())
        assertFalse(second.exists())
        assertTrue(other.exists())
    }
}
