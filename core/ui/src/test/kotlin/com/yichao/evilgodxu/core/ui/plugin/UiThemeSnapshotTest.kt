package com.yichao.evilgodxu.core.ui.plugin

import android.graphics.BitmapFactory
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 本地 Compose 界面快照测试入口，只跑在电脑 JVM 上，不连接手机或模拟器。
 *
 * 直接运行本类会输出内置合成主题与项目主题的默认快照；自定义命令行用法（Windows PowerShell）：
 * ./gradlew :core:ui:testDebugUnitTest --tests "com.yichao.evilgodxu.core.ui.plugin.UiThemeSnapshotTest.按外部参数生成指定主题快照" `
 *   "-Dui.snapshot.theme=external-plugins/monaria-paper" `
 *   "-Dui.snapshot.cases=player,library,player-translation,transition:library:player,sheet:more,dark:player" `
 *   "-Dui.snapshot.outDir=build/ui-snapshots/custom"
 *
 * 输出 PNG 与同名单元 JSON（含语义节点文本和像素坐标）到输出目录，布局 ERROR 会直接让测试失败并保留全部图片。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h873dp-440dpi")
class UiThemeSnapshotTest {
    @get:Rule
    val rule = createAndroidComposeRule<UiSnapshotActivity>()

    @Test(timeout = 120000)
    fun `合成主题目录与转场序列可生成快照并通过布局审计`() {
        val rootDir = rootDir()
        val baseDir = File(rootDir, "core/ui/build/ui-snapshots/selftest")
        val themeDir = File(baseDir, "theme-src")
        themeDir.resolve("pages").mkdirs()
        File(themeDir, "pages/list.json").writeText(
            """{"type":"Column","layout":{"fillMaxSize":true},"children":[
                {"type":"Text","props":{"text":"曲库标题","fontSizeSp":24,"changeEffect":"paperMorph"}},
                {"type":"Text","props":{"text":"副标题统计","fontSizeSp":12}},
                {"type":"Button","layout":{"width":120,"height":48},"props":{"text":"按钮一","view":"first"}},
                {"type":"IconButton","props":{"icon":"play","size":24}},
                {"type":"IconButton","props":{"icon":"queue","size":24}},
                {"type":"Text","props":{"text":"底部说明文字","fontSizeSp":13}}
            ]}""",
            Charsets.UTF_8,
        )
        File(themeDir, "pages/detail.json").writeText(
            """{"type":"Column","layout":{"fillMaxSize":true},"children":[
                {"type":"Text","props":{"text":"详情标题文字","fontSizeSp":22,"changeEffect":"paperMorph"}},
                {"type":"Text","props":{"text":"详情副标题","fontSizeSp":12}},
                {"type":"Cover","layout":{"width":"fill","aspectRatio":1,"margin":{"horizontal":30}},"props":{"changeEffect":"paperMorph"}},
                {"type":"ProgressBar","layout":{"fillMaxWidth":true}},
                {"type":"IconButton","props":{"icon":"previous","size":24}},
                {"type":"IconButton","props":{"icon":"play","size":24}},
                {"type":"IconButton","props":{"icon":"next","size":24}},
                {"type":"Text","props":{"text":"详情底部文案","fontSizeSp":12}}
            ]}""",
            Charsets.UTF_8,
        )
        File(themeDir, "shell.json").writeText(
            """{"type":"Column","layout":{"fillMaxSize":true},"children":[
                {"type":"RouteView","layout":{"weight":1}}
            ]}""",
            Charsets.UTF_8,
        )
        File(themeDir, "manifest.json").writeText(
            """{
              "schemaVersion": 1, "id": "local.snapshot.selftest", "name": "SnapshotSelfTest",
              "startRoute": "list", "rootRoutes": ["list", "detail"],
              "pages": {}, "pageFiles": {"list": "pages/list.json", "detail": "pages/detail.json"},
              "shellFile": "shell.json",
              "tokens": {"colors.bg": "#ECEBE6", "colors.fg": "#191919", "colors.fa": "#DCDAD3", "colors.mu": "#6E6D68", "colors.ln": "#C4C2BB"}
            }""",
            Charsets.UTF_8,
        )
        val loaded = UiThemeSnapshotLoader.load(themeDir)
        val outDir = File(baseDir, "out")
        val frames = UiThemeSnapshotter(rule).renderCases(
            document = loaded.document,
            archive = loaded.archive,
            cases = listOf(
                UiSnapshotCase(
                    name = "list-to-detail-transition",
                    fromRoute = "list",
                    route = "detail",
                    advanceStepsMs = listOf(0L, 160L, 200L, 300L),
                    expectTexts = listOf("详情标题文字", "详情副标题"),
                    strictOverlap = true,
                ),
            ),
            outDir = outDir,
        )
        assertEquals(4, frames.size)
        frames.forEach { f ->
            val decoded = BitmapFactory.decodeFile(f.pngFile.absolutePath)
            assertEquals(1080, decoded.width)
            assertEquals(2400, decoded.height)
            assertTrue("图片没有绘制出内容：${f.pngFile}", hasPixelVariety(decoded))
            assertTrue("JSON 报告未生成", File(outDir, f.pngFile.name.removeSuffix(".png") + ".json").isFile)
        }
    }

    @Test(timeout = 240000)
    fun `项目主题关键页面默认快照无布局错误`() {
        val rootDir = rootDir()
        val overrideTheme = System.getProperty("ui.snapshot.theme")?.trim()
        val themePath = if (!overrideTheme.isNullOrBlank()) File(resolvePath(rootDir, overrideTheme)) else File(rootDir, "external-plugins/monaria-paper")
        assumeTrue("外部主题工程缺失时显式跳过：${themePath.absolutePath}", themePath.exists())

        val loaded = UiThemeSnapshotLoader.load(themePath)
        val doc = loaded.document
        val outDir = System.getProperty("ui.snapshot.outDir")?.let { File(resolvePath(rootDir, it)) }
            ?: File(rootDir, "core/ui/build/ui-snapshots/default")
        val cases = buildList {
            if (doc.routes.containsKey("player")) {
                add(UiSnapshotCase(name = "player", route = "player", expectTexts = listOf("忘记时间"), strictOverlap = true))
                add(
                    UiSnapshotCase(
                        name = "player-lyrics-translation",
                        route = "player",
                        scopes = mapOf("lyrics" to mapOf("translation" to "This is the translated lyric line")),
                        expectTexts = listOf("忘记时间", "This is the translated lyric line"),
                        strictOverlap = true,
                    ),
                )
            }
            if (doc.routes.containsKey("library")) {
                add(UiSnapshotCase(name = "library", route = "library", expectTexts = listOf("曲库"), strictOverlap = true))
            }
            if (doc.routes.containsKey("sourceTracks")) {
                add(UiSnapshotCase(name = "sourceTracks-custom", route = "sourceTracks", expectTexts = listOf("歌单", "夜行通勤", "播放全部"), strictOverlap = true))
                add(
                    UiSnapshotCase(
                        name = "sourceTracks-local",
                        route = "sourceTracks",
                        scopes = mapOf(
                            "sourceTracks" to mapOf(
                                "playlistId" to 0L, "title" to "本地音乐", "sourceKey" to "all", "isCustom" to false,
                                "coverTrackId" to 1L, "trackCount" to 1286, "visibleTrackCount" to 5, "sortLabel" to "标题",
                            ),
                        ),
                        expectTexts = listOf("本地音乐", "播放全部"), strictOverlap = true,
                    ),
                )
            }
            if (doc.routes.containsKey("lyrics")) {
                add(UiSnapshotCase(name = "lyrics", route = "lyrics"))
            }
            if (doc.routes.containsKey("themeSettings")) {
                add(UiSnapshotCase(name = "themeSettings", route = "themeSettings", expectTexts = listOf("主题设置", "真实屏幕效果", "当前状态"), strictOverlap = true))
            }
            if (doc.sheets.containsKey("audioInfo")) {
                add(UiSnapshotCase(name = "sheet-audioInfo", sheet = "audioInfo", expectTexts = listOf("原始规格", "输出规格", "PCM 24bit 44.1kHz"), strictOverlap = true))
            }
            if (doc.sheets.containsKey("more")) {
                add(UiSnapshotCase(name = "sheet-more", sheet = "more", expectTexts = listOf("主题设置", "忆潮设置"), strictOverlap = true))
            }
            if (doc.sheets.containsKey("searchPlatforms")) {
                add(UiSnapshotCase(name = "sheet-searchPlatforms", sheet = "searchPlatforms", expectTexts = listOf("搜索平台", "自定义音源"), strictOverlap = true))
            }
            if (doc.sheets.containsKey("trackSort")) {
                add(UiSnapshotCase(name = "sheet-trackSort", sheet = "trackSort", expectTexts = listOf("排序", "默认顺序")))
            }
        }
        val frames = UiThemeSnapshotter(rule).renderCases(loaded.document, loaded.archive, cases, outDir)
        assertTrue(frames.isNotEmpty())
        println("SNAPSHOT DIR: ${outDir.absolutePath}")
        println("SNAPSHOT INDEX: ${File(outDir, "index.json").absolutePath}")
    }

    @Test(timeout = 240000)
    @Config(qualifiers = "w873dp-h393dp-440dpi")
    fun `横屏主题关键页面默认快照无布局错误`() {
        val rootDir = rootDir()
        val overrideTheme = System.getProperty("ui.snapshot.theme")?.trim()
        val themePath = if (!overrideTheme.isNullOrBlank()) File(resolvePath(rootDir, overrideTheme)) else File(rootDir, "external-plugins/monaria-paper")
        assumeTrue("外部主题工程缺失时显式跳过：${themePath.absolutePath}", themePath.exists())

        val loaded = UiThemeSnapshotLoader.load(themePath)
        val doc = loaded.document
        val outDir = File(rootDir, "core/ui/build/ui-snapshots/landscape")
        val landscapeWindow = mapOf<String, Any?>("widthDp" to 873, "heightDp" to 393, "isLandscape" to true, "isWide" to true)
        val scopes = mapOf("window" to landscapeWindow)
        val cases = buildList {
            if (doc.routes.containsKey("player")) {
                add(UiSnapshotCase(name = "landscape-player", route = "player", scopes = scopes, widthPx = 2400, heightPx = 1080, expectTexts = listOf("忘记时间"), strictOverlap = true))
            }
            if (doc.routes.containsKey("library")) {
                add(UiSnapshotCase(name = "landscape-library", route = "library", scopes = scopes, widthPx = 2400, heightPx = 1080, expectTexts = listOf("曲库", "夜行通勤"), strictOverlap = true))
            }
            if (doc.routes.containsKey("search")) {
                add(UiSnapshotCase(name = "landscape-search", route = "search", scopes = scopes, widthPx = 2400, heightPx = 1080, expectTexts = listOf("搜索"), strictOverlap = true))
            }
            if (doc.routes.containsKey("sourceTracks")) {
                add(UiSnapshotCase(name = "landscape-sourceTracks", route = "sourceTracks", scopes = scopes, widthPx = 2400, heightPx = 1080, expectTexts = listOf("歌单", "夜行通勤"), strictOverlap = true))
            }
            if (doc.routes.containsKey("themeSettings")) {
                add(UiSnapshotCase(name = "landscape-themeSettings", route = "themeSettings", scopes = scopes, widthPx = 2400, heightPx = 1080, expectTexts = listOf("主题设置", "真实屏幕效果"), strictOverlap = true))
            }
            if (doc.routes.containsKey("lyrics")) {
                add(UiSnapshotCase(name = "landscape-lyrics", route = "lyrics", scopes = scopes, widthPx = 2400, heightPx = 1080, expectTexts = listOf("忘记时间"), strictOverlap = true))
            }
        }
        val frames = UiThemeSnapshotter(rule).renderCases(loaded.document, loaded.archive, cases, outDir)
        assertTrue(frames.isNotEmpty())
        println("LANDSCAPE SNAPSHOT DIR: ${outDir.absolutePath}")
    }

    @Test(timeout = 240000)
    fun `按外部参数生成指定主题快照`() {
        val rootDir = rootDir()
        val themeProp = System.getProperty("ui.snapshot.theme")?.trim()
        val casesProp = System.getProperty("ui.snapshot.cases")?.trim()
        assumeTrue("未传 ui.snapshot.theme / ui.snapshot.cases 时显式跳过", !themeProp.isNullOrBlank() || !casesProp.isNullOrBlank())

        val themePath = if (!themeProp.isNullOrBlank()) File(resolvePath(rootDir, themeProp)) else File(rootDir, "external-plugins/monaria-paper")
        val loaded = UiThemeSnapshotLoader.load(themePath)
        val doc = loaded.document
        val tokens = casesProp.orEmpty().split(",").map { it.trim() }.filter { it.isNotEmpty() }
        val cases = tokens.map { parseCaseToken(it, doc.routes.keys, doc.sheets.keys) }
        val outDir = System.getProperty("ui.snapshot.outDir")?.let { File(resolvePath(rootDir, it)) }
            ?: File(rootDir, "core/ui/build/ui-snapshots/custom")
        UiThemeSnapshotter(rule).renderCases(loaded.document, loaded.archive, cases, outDir)
        println("SNAPSHOT DIR: ${outDir.absolutePath}")
        println("SNAPSHOT INDEX: ${File(outDir, "index.json").absolutePath}")
    }

    private fun parseCaseToken(token: String, routes: Set<String>, sheets: Set<String>): UiSnapshotCase {
        val parts = token.split(":")
        return when (parts[0]) {
            "transition" -> {
                // 用冒号分隔而非 >：Windows 上经 gradlew.bat（cmd.exe）调用时 > 会被当作输出重定向符。
                val from = parts.getOrNull(1).orEmpty()
                val to = parts.getOrNull(2).orEmpty()
                UiSnapshotCase(name = "transition-$from-to-$to", fromRoute = from, route = to, advanceStepsMs = listOf(0L, 120L, 140L, 240L, 400L))
            }
            "sheet" -> UiSnapshotCase(name = "sheet-${parts.getOrNull(1)}", sheet = parts.getOrNull(1))
            "dark" -> UiSnapshotCase(
                name = "dark-${parts.getOrNull(1)}",
                route = parts.getOrNull(1),
                tokenOverrides = mapOf("colors.bg" to "#1E1D1A", "colors.fg" to "#ECEBE6", "colors.fa" to "#2E2C27", "colors.mu" to "#A5A298", "colors.ln" to "#56544D"),
            )
            "player-translation" -> UiSnapshotCase(
                name = "player-lyrics-translation",
                route = "player",
                scopes = mapOf("lyrics" to mapOf("translation" to "This is the translated lyric line")),
            )
            else -> {
                val route = token
                if (route !in routes && token !in sheets) {
                    throw IllegalArgumentException("未知用例 token [$token]，可用路由：$routes；或前缀 transition:from:to / sheet:name / dark:route / player-translation")
                }
                UiSnapshotCase(name = route, route = route.takeIf { it in routes })
            }
        }
    }

    private fun rootDir(): String = System.getProperty("echotide.rootDir") ?: "C:/Android/YiChaoMusic"

    private fun resolvePath(rootDir: String, raw: String): String {
        val f = File(raw)
        return (if (f.isAbsolute) f else File(rootDir, raw)).absolutePath
    }

    private fun hasPixelVariety(bmp: android.graphics.Bitmap): Boolean {
        val samples = HashSet<Int>()
        for (y in 0 until bmp.height step 24) {
            for (x in 0 until bmp.width step 24) {
                samples.add(bmp.getPixel(x, y))
                if (samples.size > 2) return true
            }
        }
        return samples.size > 2
    }
}
