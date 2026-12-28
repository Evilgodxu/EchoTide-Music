package com.yichao.evilgodxu.core.model.uiplugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UiPluginProtocolTest {

    private fun baseDoc(): String = """
        {
          "schemaVersion": 1,
          "id": "test.paper",
          "name": "测试插件",
          "startRoute": "player",
          "rootRoutes": ["player"],
          "tokens": { "colors": { "bg": "#ECEBE6", "fg": "#191919" } },
          "fonts": {
            "serif": {
              "fallbackSystem": "serif",
              "faces": [ { "weight": 400, "asset": "fonts/serif.ttf" } ]
            }
          },
          "routes": {
            "player": {
              "type": "Column",
              "props": {},
              "children": [
                { "type": "Text", "props": { "text": "${'$'}token:colors.bg" } },
                { "type": "Text", "props": { "text": "${'$'}player.title", "color": "${'$'}token:colors.fg" } },
                { "type": "Text", "props": { "text": "${'$'}{player.title} · ${'$'}{player.artist}" } }
              ]
            }
          }
        }
    """.trimIndent()

    @Test
    fun `协议解析正常往返绑定与 token 引用`() {
        val result = UiPluginParser.parse(baseDoc())
        assertTrue(result.toString(), result is UiParseResult.Success)
        val doc = (result as UiParseResult.Success).document
        val root = doc.routes.getValue("player")
        val t0 = root.children[0].prop("text") as UiBinding.Const
        assertEquals("#ECEBE6", t0.value)
        val t2 = root.children[2].prop("text") as UiBinding.Dynamic
        val scopes = mapOf("player" to mapOf("title" to "晴天", "artist" to "周杰伦"))
        val values = t2.evaluate { segments -> resolvePathValue(scopes[segments.first()], segments.drop(1)) }
        assertEquals("晴天 · 周杰伦", values)
    }

    @Test
    fun `字体解析保留可变字面标记与回退链顺序`() {
        val json = """
            {
              "schemaVersion": 1, "id": "font.test", "name": "font", "startRoute": "p",
              "fonts": {
                "serif": {
                  "fallbackSystem": "serif",
                  "faces": [ { "weight": 400, "asset": "fonts/serif.ttf", "variable": true } ],
                  "fallbackTokens": ["latin", "emoji"]
                },
                "latin": { "faces": [ { "weight": 400, "asset": "fonts/latin.ttf", "variable": true } ] },
                "emoji": { "faces": [ { "weight": 400, "asset": "fonts/emoji.ttf" } ] }
              },
              "routes": { "p": { "type": "Column", "props": {} } }
            }
        """.trimIndent()
        val result = UiPluginParser.parse(json)
        assertTrue(result.toString(), result is UiParseResult.Success)
        val fonts = (result as UiParseResult.Success).document.fonts
        val serif = fonts.getValue("serif")
        assertEquals(true, serif.faces.single().variable)
        assertEquals(listOf("latin", "emoji"), serif.fallbackTokens)
        assertEquals(false, fonts.getValue("emoji").faces.single().variable)
    }

    @Test
    fun `表达式短路逻辑优先级与格式化正确`() {
        val ternary = UiExprCompiler().compile("10 + 2 * 3 > 5 && !false ? fmtTime(65000) : 'no'")
        assertEquals("1:05", ternary.eval { null })
        val shortCircuit = UiExprCompiler().compile("false && (10 / 0 > 1)")
        assertEquals(false, shortCircuit.eval { null })
        val divZero = UiExprCompiler().compile("10 / 0")
        assertEquals(null, divZero.eval { null })
        val padded = UiExprCompiler().compile("pad2(1) + '-' + pad2(12)")
        assertEquals("01-12", padded.eval { null })
    }

    @Test
    fun `未知节点作用域与版本超限被拒绝`() {
        assertTrue(UiPluginParser.parse(baseDoc().replace("\"type\": \"Column\"", "\"type\": \"Hacker\"")) is UiParseResult.Failure)
        assertTrue(UiPluginParser.parse(baseDoc().replace("\"schemaVersion\": 1,", "\"schemaVersion\": 1, \"minEngineVersion\": 99,")) is UiParseResult.Failure)
        val badScope = baseDoc().replace("\$player.title", "\$secret.value")
        assertTrue(UiPluginParser.parse(badScope) is UiParseResult.Failure)
        val badAction = baseDoc().replace("\"props\": {}", "\"props\": {}, \"events\": { \"onClick\": { \"action\": \"shell.exec\" } }")
        assertTrue(UiPluginParser.parse(badAction) is UiParseResult.Failure)
    }

    @Test
    fun `组件循环引用检测拒绝而不栈溢出`() {
        val json = """
            {
              "schemaVersion": 1, "id": "cycle.test", "name": "cycle", "startRoute": "p",
              "routes": { "p": { "type": "Component", "props": { "component": "A" } } },
              "components": {
                "A": { "type": "Component", "props": { "component": "B" } },
                "B": { "type": "Component", "props": { "component": "A" } }
              }
            }
        """.trimIndent()
        assertTrue(UiPluginParser.parse(json) is UiParseResult.Failure)
    }

    @Test
    fun `ETUI 容器正常打包解包并合并多文件页面`() {
        val pageJson = """
            { "type": "Column", "children": [ { "type": "Text", "props": { "text": "${'$'}player.title" } } ] }
        """.trimIndent()
        val manifest = """
            {
              "schemaVersion": 1, "id": "paper.pkg", "name": "Paper", "startRoute": "p",
              "pageFiles": { "p": "pages/p.json" },
              "fonts": { "serif": { "fallbackSystem": "serif", "faces": [ { "weight": 400, "asset": "fonts/f.ttf" } ] } },
              "licenses": [ "licenses/OFL.txt" ]
            }
        """.trimIndent()
        val bytes = EtuiPackageCodec.toByteArray(
            manifest,
            listOf(
                EtuiEntryInput("pages/p.json", EtuiPackageCodec.KIND_JSON, pageJson.toByteArray()),
                EtuiEntryInput("fonts/f.ttf", EtuiPackageCodec.KIND_FONT, byteArrayOf(0, 1, 2, 3, 0x54, 0x45)),
                EtuiEntryInput("licenses/OFL.txt", EtuiPackageCodec.KIND_LICENSE, "OFL".toByteArray()),
            ),
        )
        val result = EtuiPackageCodec.read(bytes.inputStream())
        assertTrue(result is EtuiReadResult.Success)
        val archive = (result as EtuiReadResult.Success).archive
        val docResult = UiPluginParser.parse(EtuiPackageCodec.mergeIntoDocumentJson(archive))
        assertTrue(docResult is UiParseResult.Success)
        val doc = (docResult as UiParseResult.Success).document
        EtuiPackageCodec.validatePackageReferences(archive, doc)
        assertTrue(doc.routes.containsKey("p"))
    }

    @Test
    fun `ETUI 拒绝执行脚本条目篡改截断与多余尾部`() {
        assertFailsWrite("pages/evil.js", EtuiPackageCodec.KIND_JSON)
        assertFailsWrite("../evil.json", EtuiPackageCodec.KIND_JSON)
        assertFailsWrite("fonts/bad.ttf", EtuiPackageCodec.KIND_JSON)

        val raw = EtuiPackageCodec.toByteArray(
            "{\"schemaVersion\":1}",
            listOf(EtuiEntryInput("a.json", EtuiPackageCodec.KIND_JSON, "{}".toByteArray(), compress = false)),
        )
        val tampered = raw.copyOf()
        tampered[tampered.size - 40] = (tampered[tampered.size - 40].toInt() xor 1).toByte()
        assertTrue(EtuiPackageCodec.read(tampered.inputStream()) is EtuiReadResult.Failure)
        assertTrue(EtuiPackageCodec.read(raw.copyOf(raw.size - 10).inputStream()) is EtuiReadResult.Failure)
        assertTrue(EtuiPackageCodec.read((raw + byteArrayOf(1)).inputStream()) is EtuiReadResult.Failure)
    }

    private fun assertFailsWrite(path: String, kind: Int) {
        var failed = false
        try {
            EtuiPackageCodec.toByteArray("{}", listOf(EtuiEntryInput(path, kind, byteArrayOf(1))))
        } catch (_: IllegalArgumentException) {
            failed = true
        }
        assertTrue("应拒绝 $path", failed)
    }

    @Test
    fun `单表达式节点预算不跨表达式累积`() {
        val compiler = UiExprCompiler()
        repeat(300) { index ->
            val expr = compiler.compile("player.value$index + item.price * 2 > 10 ? 'ok' : 'no'")
            val root = mapOf("player" to mapOf("value$index" to 20.0), "item" to mapOf("price" to 1.0))
            val value = expr.eval { segs -> resolvePathValue(root, segs) }
            assertEquals("ok", value)
        }
    }
}
