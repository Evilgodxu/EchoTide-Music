package com.yichao.evilgodxu.core.model.uiplugin

import com.yichao.evilgodxu.core.model.MusicTrack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class PaperLibraryQueryTest {

    private fun track(id: Long, title: String, artist: String, album: String, duration: Long) = MusicTrack(
        id = id, path = "/music/$id.flac", audioUri = "", title = title, artist = artist,
        duration = duration, albumId = id, albumName = album,
    )

    @Test
    fun `音质徽标按无损 HiRes 与有损码率映射档位文案`() {
        assertEquals("无损", paperQualityBadge("flac", 44100, 16, null))
        assertEquals("Hi-Res", paperQualityBadge("FLAC", 96000, 24, null))
        assertEquals("Hi-Res", paperQualityBadge("WAV", 44100, 24, null))
        assertEquals("极高", paperQualityBadge("MP3", 44100, null, 320_000))
        assertEquals("较高", paperQualityBadge("AAC", 44100, null, 256_000))
        assertEquals("标准", paperQualityBadge("MP3", 44100, null, 128_000))
        assertEquals("", paperQualityBadge(null, null, null, null))
        assertEquals("", paperQualityBadge("  ", null, null, null))
    }

    @Test
    fun `曲目过滤支持标题歌手专辑忽略大小写且默认排序保留原序`() {
        val list = listOf(
            track(3L, "B 歌", "周杰", "专辑乙", 200_000L),
            track(1L, "a 歌", "Adele", "专辑甲", 100_000L),
            track(2L, "C 歌", "周杰伦", "专辑丙", 150_000L),
        )
        assertEquals(listOf(3L, 1L, 2L), filterAndSortPaperTracks(list, "", "default", true).map { it.id })
        assertEquals(listOf(2L), filterAndSortPaperTracks(list, "周杰伦", "default", false).map { it.id })
        assertEquals(listOf(1L), filterAndSortPaperTracks(list, "专辑甲", "default", false).map { it.id })
        assertEquals(listOf(1L, 3L, 2L), filterAndSortPaperTracks(list, "", "title", false).map { it.id })
        assertEquals(listOf(2L, 3L, 1L), filterAndSortPaperTracks(list, "", "title", true).map { it.id })
        assertEquals(listOf(3L, 2L, 1L), filterAndSortPaperTracks(list, "", "duration", true).map { it.id })
        assertTrue(filterAndSortPaperTracks(list, "不存在的词", "default", false).isEmpty())
    }

    @Test
    fun `返回重定向声明校验合法与非法目标`() {
        val valid = """
            {
              "schemaVersion": 1, "id": "t", "name": "t", "startRoute": "player",
              "routes": { "player": { "type": "Box" }, "library": { "type": "Box" } },
              "backTargetRoutes": { "player": "library" }
            }
        """.trimIndent()
        val ok = UiPluginParser.parse(valid) as UiParseResult.Success
        assertEquals(mapOf("player" to "library"), ok.document.backTargetRoutes)

        val invalid = valid.replace("\"player\": \"library\"", "\"player\": \"missing\"")
        assertTrue(UiPluginParser.parse(invalid) is UiParseResult.Failure)
    }

    @Test
    fun `外部插件 ETUI 实包合并解析与引用校验全部通过`() {
        val root = File(System.getProperty("echotide.rootDir") ?: ".").let { dir ->
            var cur: File? = dir.absoluteFile
            while (cur != null && !File(cur, "settings.gradle.kts").isFile) cur = cur.parentFile
            cur ?: dir
        }
        val pluginDir = File(root, "external-plugins/monaria-paper")
        val distDir = File(pluginDir, "dist")
        val candidates = distDir.listFiles { f -> f.name.startsWith("MonariaEPaper-") && f.name.endsWith(".etui") }.orEmpty()
        assertTrue("未找到打包产物 ${distDir.absolutePath}，请先执行 build.py", candidates.isNotEmpty())
        val pkg = candidates.maxByOrNull { it.lastModified() }!!
        val read = EtuiPackageCodec.read(pkg.inputStream())
        assertTrue("读取失败: $read", read is EtuiReadResult.Success)
        val archive = (read as EtuiReadResult.Success).archive
        val merged = EtuiPackageCodec.mergeIntoDocumentJson(archive)
        val parsed = UiPluginParser.parse(merged)
        assertTrue("解析失败: $parsed", parsed is UiParseResult.Success)
        val doc = (parsed as UiParseResult.Success).document
        EtuiPackageCodec.validatePackageReferences(archive, doc)

        assertEquals("library", doc.backTargetRoutes["player"])
        assertTrue("lyrics 不应配置返回重定向", !doc.backTargetRoutes.containsKey("lyrics"))
        assertTrue(doc.sheets.containsKey("playlistSwitcher"))
        assertTrue(doc.sheets.containsKey("queue"))
    }
}
