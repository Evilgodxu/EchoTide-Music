package com.yichao.evilgodxu.core.ui.plugin

import com.yichao.evilgodxu.core.model.LyricLine
import com.yichao.evilgodxu.core.model.uiplugin.UiBinding
import com.yichao.evilgodxu.core.model.uiplugin.UiNode
import com.yichao.evilgodxu.core.model.uiplugin.UiPluginProtocol
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MonariaInteractionFixesTest {

    @Test
    fun `上拉加载完成后还有更多页时不持续显示加载中且提示行收起`() {
        val target = pullLoadExpandTarget(
            loadInProgress = false,
            hasMore = true,
            pullDistance = 0f,
            fullPullPx = 120f,
        )
        assertEquals(0f, target)
        assertTrue(pullLoadStatusLabel(loadInProgress = false, pullDistance = 0f, fullPullPx = 120f) != "加载中…")
    }

    @Test
    fun `上拉加载进行中提示行展开并显示加载中`() {
        assertEquals(1f, pullLoadExpandTarget(true, hasMore = true, pullDistance = 0f, fullPullPx = 120f))
        assertEquals("加载中…", pullLoadStatusLabel(true, 0f, 120f))
    }

    @Test
    fun `上拉达到阈值后提示松开加载更多`() {
        assertEquals("上拉加载更多", pullLoadStatusLabel(false, 40f, 120f))
        assertEquals("松开加载更多", pullLoadStatusLabel(false, 120f, 120f))
        assertEquals(0.5f, pullLoadExpandTarget(false, hasMore = true, pullDistance = 60f, fullPullPx = 120f))
    }

    @Test
    fun `没有更多结果时提示行目标高度归零`() {
        assertEquals(0f, pullLoadExpandTarget(loadInProgress = false, hasMore = false, pullDistance = 80f, fullPullPx = 120f))
    }

    @Test
    fun `前奏倒数按三等分推进并在首句开始时结束`() {
        val lines = listOf(LyricLine(timeMs = 3000L, text = "第一句"))
        assertEquals(0, introCountInStep(lines, 0L))
        assertEquals(0, introCountInStep(lines, 999L))
        assertEquals(1, introCountInStep(lines, 1000L))
        assertEquals(2, introCountInStep(lines, 2000L))
        assertNull(introCountInStep(lines, 3000L))
        assertNull(introCountInStep(emptyList(), 500L))
    }

    @Test
    fun `墨迹过渡模糊量两端归零且封面模糊受上限约束`() {
        assertEquals(0f, paperInkMorphBlurDp(0f))
        assertEquals(6f, paperInkMorphBlurDp(1f))
        assertTrue(paperInkMorphBlurDp(0.5f) > paperInkMorphBlurDp(0.1f))
        assertTrue(paperInkMorphBlurDp(0.5f) < paperInkMorphBlurDp(0.9f))
        assertEquals(1.6f, paperMorphBlurDp(1f, picture = true))
        assertEquals(6f, paperMorphBlurDp(1f, picture = false))
    }

    @Test
    fun `墨迹过渡新内容滞后进场且文字滞后大于封面`() {
        assertEquals(1f, paperMorphKeepOut(0f, picture = false))
        assertEquals(0f, paperMorphKeepOut(1f, picture = true))
        assertEquals(0f, paperMorphKeepIn(0f, picture = false))
        assertEquals(0f, paperMorphKeepIn(0.2f, picture = false))
        assertTrue(paperMorphKeepIn(0.05f, picture = true) > 0f)
        assertEquals(0f, paperMorphKeepIn(0.05f, picture = false))
        assertEquals(1f, paperMorphKeepIn(1f, picture = false))
    }

    @Test
    fun `封面暂存缓存按字节预算淘汰最久未访问项`() {
        val cache = ByteBudgetLruCache<String>(maxBytes = 10L) { it.length.toLong() }
        cache.put("a", "aaaa")
        cache.put("b", "bbbb")
        cache.get("a")
        cache.put("c", "cccc")
        assertEquals("aaaa", cache.get("a"))
        assertNull(cache.get("b"))
        assertEquals("cccc", cache.get("c"))
    }

    @Test
    fun `Monaria 插件声明满足本次修复契约`() {
        assertTrue(UiPluginProtocol.NODE_TYPES.contains("LyricStrip"))
        val rootDir = System.getProperty("echotide.rootDir")?.let(::File)
            ?: error("约定插件应注入 echotide.rootDir")
        val pluginDir = File(rootDir, "external-plugins/monaria-paper")
        assertTrue("插件源目录应存在：${pluginDir.absolutePath}", pluginDir.isDirectory)
        val etui = File(pluginDir, "dist/MonariaEPaper-1.0.5.etui")
        assertTrue("应生成 1.0.5 .etui 包：${etui.absolutePath}", etui.isFile)

        val fromDir = UiThemeSnapshotLoader.load(pluginDir).document
        val fromEtui = UiThemeSnapshotLoader.load(etui).document
        for (doc in listOf(fromDir, fromEtui)) {
            assertEquals("1.0.5", doc.version)
            assertTrue(doc.sheets.containsKey("searchPlatforms"))
            assertTrue(doc.sheets.containsKey("trackSort"))
            // 主字体带与参考一致的独立回退族顺序：拉丁 → 单色 Emoji → 符号
            assertEquals(listOf("latin", "emoji", "symbols2", "symbols"), doc.fonts.getValue("serif").fallbackTokens)
            assertTrue(doc.fonts.getValue("serif").faces.all { it.variable })
            assertEquals("fonts/noto_serif_latin.ttf", doc.fonts.getValue("latin").faces.first().asset)
            assertEquals("fonts/noto_emoji.ttf", doc.fonts.getValue("emoji").faces.first().asset)
            val playerNodes = allNodes(doc.routes.getValue("player")).toList()
            assertTrue(playerNodes.any { it.type == "LyricStrip" })
            assertTrue(playerNodes.any { it.type == "IconButton" && constValue(it, "icon") == "link" })
            assertTrue(playerNodes.any { it.type == "Text" && constValue(it, "text") == "链路" })
            assertFalse(playerNodes.any { constValue(it, "text") == "音质" })

            val libraryNodes = allNodes(doc.routes.getValue("library")).toList()
            assertTrue(libraryNodes.any { it.type == "Text" && constValue(it, "text") == "本地音乐" })
            assertFalse(libraryNodes.any { constValue(it, "text") == "全部曲目" })

            val lyricsNode = allNodes(doc.routes.getValue("lyrics")).first { it.type == "Lyrics" }
            val anchor = (lyricsNode.props["anchor"] as? UiBinding.Const)?.value as? Number
            assertNotNull(anchor)
            assertEquals(0.5, anchor!!.toDouble(), 0.0001)
            assertEquals(true, (lyricsNode.props["centered"] as? UiBinding.Const)?.value)

            val searchRoot = doc.routes.getValue("search")
            val searchIf = allNodes(searchRoot).firstOrNull { it.type == "If" && constValue(it, "changeEffect") == "scan" }
                ?: error("未找到 scan If：${allNodes(searchRoot).filter { it.type == "If" }.map { it.props }.toList()}")
            assertNotNull(searchIf.condition)
            val pullList = allNodes(searchRoot).firstOrNull {
                it.type == "LazyColumn" && (it.props["pullLoad"] as? UiBinding.Const)?.value == true
            }
            assertNotNull(pullList)
            val busyBinding = pullList!!.props["loadBusy"]
            assertNotNull(busyBinding)
            assertEquals(true, busyBinding!!.evaluate { segments ->
                when (segments) {
                    listOf("search", "isSearching") -> false
                    listOf("search", "isLoadingMore") -> true
                    else -> null
                }
            })
            assertEquals(false, busyBinding.evaluate { segments ->
                when (segments) {
                    listOf("search", "isSearching") -> false
                    listOf("search", "isLoadingMore") -> false
                    else -> null
                }
            })
        }
    }

    private fun constValue(node: UiNode, name: String): Any? = (node.props[name] as? UiBinding.Const)?.value

    private fun allNodes(root: UiNode): Sequence<UiNode> = sequence {
        yield(root)
        root.template?.let { yieldAll(allNodes(it)) }
        root.thenNode?.let { yieldAll(allNodes(it)) }
        root.elseNode?.let { yieldAll(allNodes(it)) }
        root.branches.forEach { yieldAll(allNodes(it.node)) }
        root.children.forEach { yieldAll(allNodes(it)) }
    }
}
