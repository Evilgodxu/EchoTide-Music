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

/** 更新包精确选包、版本比较与哈希校验：出错会装错版本或跨变体串包 */
class UpdateManagerTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun asset(
        name: String,
        url: String = "https://example.com/$name",
        digest: String = "",
    ) = UpdateManager.GitHubAsset(name = name, browser_download_url = url, digest = digest)

    @Test
    fun `双附件乱序时按版本与变体精确选中对应安装包`() {
        val assets = listOf(
            asset("source.tar.gz"),
            asset("EchoTideMusic-10.1.0-full-arm64-v8a.apk"),
            asset("EchoTideMusic-10.2.0-arm64-v8a.apk"),
            asset("EchoTideMusic-10.1.0-arm64-v8a.apk"),
        )

        val standard = UpdateManager.selectApkAsset(assets, "10.1.0", UpdateVariant.Standard)
        val full = UpdateManager.selectApkAsset(assets, "10.1.0", UpdateVariant.Full)

        assertEquals("EchoTideMusic-10.1.0-arm64-v8a.apk", standard?.name)
        assertEquals("EchoTideMusic-10.1.0-full-arm64-v8a.apk", full?.name)
    }

    @Test
    fun `非精确命名或错版本附件一律不兜底`() {
        val assets = listOf(
            asset("custom-release.apk"),
            asset("EchoTideMusic-latest-arm64-v8a.apk"),
            asset("EchoTideMusic-10.1.0-x86_64.apk"),
            asset("EchoTideMusic-10.2.0-arm64-v8a.apk"),
            asset("echotidemusic-10.1.0-arm64-v8a.apk"),
        )

        assertNull(UpdateManager.selectApkAsset(assets, "10.1.0", UpdateVariant.Standard))
        assertNull(UpdateManager.selectApkAsset(assets, "10.1.0", UpdateVariant.Full))
    }

    @Test
    fun `附件地址为空或空白时不视为有效资产`() {
        val assets = listOf(
            UpdateManager.GitHubAsset("EchoTideMusic-10.1.0-arm64-v8a.apk", "  ", "sha256:aa"),
        )

        assertNull(UpdateManager.selectApkAsset(assets, "10.1.0", UpdateVariant.Standard))
    }

    @Test
    fun `只提供完整版附件时标准版不串包`() {
        val assets = listOf(asset("EchoTideMusic-10.1.0-full-arm64-v8a.apk"))

        assertNull(UpdateManager.selectApkAsset(assets, "10.1.0", UpdateVariant.Standard))
        assertEquals(
            "EchoTideMusic-10.1.0-full-arm64-v8a.apk",
            UpdateManager.selectApkAsset(assets, "10.1.0", UpdateVariant.Full)?.name,
        )
    }

    @Test
    fun `汇总两包时分别携带哈希且过滤非 HTTPS 与缺失地址`() {
        val packages = UpdateManager.collectPackages(
            listOf(
                asset("EchoTideMusic-10.1.0-arm64-v8a.apk", digest = "sha256:AAAA"),
                asset("EchoTideMusic-10.1.0-full-arm64-v8a.apk", url = "http://example.com/full.apk", digest = "sha256:BBBB"),
            ),
            version = "10.1.0",
        )

        assertEquals(1, packages.size)
        assertEquals(UpdateVariant.Standard, packages[0].variant)
        assertEquals("aaaa", packages[0].sha256)
    }

    @Test
    fun `缺少 digest 的包保留空哈希并在安装前校验拒绝`() {
        val packages = UpdateManager.collectPackages(
            listOf(asset("EchoTideMusic-10.1.0-arm64-v8a.apk")),
            version = "10.1.0",
        )
        val file = File(temporaryFolder.root, "app.apk").apply { writeText("abc") }

        assertEquals(1, packages.size)
        assertEquals("", packages[0].sha256)
        assertFalse(UpdateManager.verifyApkHash(file, packages[0].sha256))
    }

    @Test
    fun `没有精确 APK 附件时汇总为空`() {
        assertTrue(
            UpdateManager.collectPackages(
                listOf(asset("source.zip"), asset("EchoTideMusic-10.2.0-arm64-v8a.apk")),
                version = "10.1.0",
            ).isEmpty(),
        )
        assertTrue(UpdateManager.collectPackages(emptyList(), version = "10.1.0").isEmpty())
    }

    @Test
    fun `摘要提取 sha256 前缀并归一化为小写`() {
        assertEquals("abcdef0123", UpdateManager.sha256FromDigest("sha256: ABCdef0123 "))
        assertEquals("", UpdateManager.sha256FromDigest(""))
        assertEquals("", UpdateManager.sha256FromDigest("sha512:abcdef"))
    }

    @Test
    fun `只有更高版本才提示更新`() {
        assertTrue(UpdateManager.isNewerVersion("2.0.0", "1.9.9"))
        assertFalse(UpdateManager.isNewerVersion("1.9.9", "1.9.9"))
        assertTrue(UpdateManager.isNewerVersion("1.10.0", "1.9.9"))
        assertFalse(UpdateManager.isNewerVersion("1.9.9", "1.10.0"))
    }

    @Test
    fun `哈希一致时校验通过且大小写无关`() {
        val file = File(temporaryFolder.root, "app.apk").apply { writeText("abc") }
        val expected = "BA7816BF8F01CFEA414140DE5DAE2223B00361A396177A9CB410FF61F20015AD"

        assertTrue(UpdateManager.verifyApkHash(file, expected))
        assertTrue(UpdateManager.verifyApkHash(file, expected.lowercase()))
    }

    @Test
    fun `哈希不匹配时拒绝安装`() {
        val file = File(temporaryFolder.root, "app.apk").apply { writeText("abc") }

        assertFalse(UpdateManager.verifyApkHash(file, "deadbeef"))
        assertFalse(UpdateManager.verifyApkHash(file, "sha256:deadbeef"))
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
    fun `两个变体本地缓存文件名不同`() {
        val leanName = UpdateManager.apkFileName("9.9.9", UpdateVariant.Standard)
        val fullName = UpdateManager.apkFileName("9.9.9", UpdateVariant.Full)

        assertFalse(leanName == fullName)
    }
}
