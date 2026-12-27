package com.yichao.evilgodxu.core.ui.plugin

import com.yichao.evilgodxu.core.model.uiplugin.UiLyricsSnapshot
import com.yichao.evilgodxu.core.model.uiplugin.UiParseResult
import com.yichao.evilgodxu.core.model.uiplugin.UiPluginDocument
import com.yichao.evilgodxu.core.model.uiplugin.UiPluginParser
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiSessionControllerTest {

    private class FakeBridge : UiHostBridge {
        override val capabilities: Set<String> = emptySet()
        override val scopes: Map<String, Flow<Map<String, Any?>>> = emptyMap()
        override val lyrics: MutableStateFlow<UiLyricsSnapshot> = MutableStateFlow(UiLyricsSnapshot())
        override val positionMsProvider: () -> Long = { 0L }
        override val lyricPositionMsProvider: () -> Long = { 0L }
        override fun findTrack(trackId: Long) = null
        val executed = mutableListOf<Pair<String, Map<String, Any?>>>()

        override suspend fun execute(action: String, params: Map<String, Any?>): String? {
            executed += action to params
            return "toast-$action"
        }
    }

    private fun doc(): UiPluginDocument {
        val json = """
            {
              "schemaVersion": 1,
              "id": "test.session",
              "name": "会话",
              "startRoute": "player",
              "rootRoutes": ["player", "search"],
              "backToStartRoute": true,
              "routes": {
                "player": {
                  "type": "Box",
                  "events": {
                    "onClick": [
                      { "action": "track.toggleFavorite", "params": { "trackId": "${'$'}item.id" } }
                    ]
                  }
                },
                "search": { "type": "Text" },
                "detail": { "type": "Text" }
              },
              "sheets": { "queue": { "type": "Text" } }
            }
        """.trimIndent()
        return (UiPluginParser.parse(json) as UiParseResult.Success).document
    }

    @Test
    fun `弹层优先消费返回再退栈最后回起始根路由`() = runTest {
        val session = UiSessionController(doc(), FakeBridge())
        assertFalse(session.canHandleBack)

        session.dispatchAll(
            listOf(com.yichao.evilgodxu.core.model.uiplugin.UiActionSpec("nav.open", mapOf("route" to com.yichao.evilgodxu.core.model.uiplugin.UiBinding.Const("detail"), "trackId" to com.yichao.evilgodxu.core.model.uiplugin.UiBinding.Const(42L)))),
            emptyMap(),
        )
        assertTrue(session.canHandleBack)
        assertEquals("detail", session.state.value.stack.last().route)

        session.dispatchAll(
            listOf(com.yichao.evilgodxu.core.model.uiplugin.UiActionSpec("nav.openSheet", mapOf("sheet" to com.yichao.evilgodxu.core.model.uiplugin.UiBinding.Const("queue"), "focus" to com.yichao.evilgodxu.core.model.uiplugin.UiBinding.Const("top")))),
            emptyMap(),
        )
        assertTrue(session.handleBack())
        assertEquals(null, session.state.value.activeSheet)
        assertEquals("detail", session.state.value.stack.last().route)

        assertTrue(session.handleBack())
        assertEquals("player", session.state.value.stack.last().route)
        session.dispatchAll(
            listOf(com.yichao.evilgodxu.core.model.uiplugin.UiActionSpec("nav.tab", mapOf("route" to com.yichao.evilgodxu.core.model.uiplugin.UiBinding.Const("search")))),
            emptyMap(),
        )
        assertEquals("search", session.state.value.stack.last().route)
        assertTrue(session.handleBack())
        assertEquals("player", session.state.value.stack.last().route)
        assertFalse(session.handleBack())
    }

    @Test
    fun `动作参数解析item与local标量分流桥接与宿主回调`() = runTest {
        val bridge = FakeBridge()
        val hostCalls = mutableListOf<String>()
        val messages = mutableListOf<String>()
        val session = UiSessionController(doc(), bridge, onHostUiAction = { n, _ -> hostCalls += n }, onMessage = { messages += it })
        session.scopeValuesProvider = { scope -> if (scope == "player") mapOf("currentTrackId" to 99L) else emptyMap() }

        val favoriteAction = doc().routes.getValue("player").events.getValue("onClick").first()
        session.dispatchAll(
            listOf(
                com.yichao.evilgodxu.core.model.uiplugin.UiActionSpec("local.set", mapOf("key" to com.yichao.evilgodxu.core.model.uiplugin.UiBinding.Const("query"), "value" to com.yichao.evilgodxu.core.model.uiplugin.UiBinding.Const("晴天"))),
                favoriteAction,
            ),
            mapOf("item" to mapOf("id" to 7L)),
        )
        assertEquals("晴天", session.state.value.local["query"])
        assertEquals(7L, bridge.executed.first().second["trackId"])
        assertEquals(listOf("toast-track.toggleFavorite"), messages)

        session.dispatchAll(
            listOf(com.yichao.evilgodxu.core.model.uiplugin.UiActionSpec("host.switchToOfficial", emptyMap())),
            emptyMap(),
        )
        assertEquals(listOf("host.switchToOfficial"), hostCalls)
        assertEquals(1, bridge.executed.size)
    }
}
