package com.yichao.evilgodxu.core.ui.plugin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UiLayoutAuditTest {
    private fun node(
        id: Int,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        text: String = "",
        clickable: Boolean = false,
        parentId: Int? = 100,
    ) = UiSnapshotNodeInfo(id, parentId, text, "", clickable, UiSnapshotBounds(left, top, right, bottom))

    @Test
    fun `正常纵向排布不报错误`() {
        val nodes = listOf(
            node(1, 0f, 0f, 1080f, 100f, clickable = true),
            node(2, 60f, 140f, 600f, 210f, text = "标题"),
            node(3, 60f, 240f, 400f, 290f, text = "副标题"),
            node(4, 80f, 320f, 220f, 450f, clickable = true),
            node(5, 260f, 320f, 400f, 450f, clickable = true),
            node(6, 60f, 500f, 1020f, 600f, clickable = true),
        )
        val issues = UiLayoutAudit.audit(nodes, 1080, 2400, strictOverlap = true)
        assertTrue("unexpected issues: $issues", issues.none { it.level == UiLayoutIssueLevel.ERROR })
    }

    @Test
    fun `可点击节点被挤成零高时报 COLLAPSED_CLICKABLE`() {
        val nodes = listOf(node(1, 0f, 0f, 110f, 0f, clickable = true))
        val issues = UiLayoutAudit.audit(nodes, 1080, 2400, minSemanticsNodes = 1)
        assertTrue(issues.any { it.rule == "COLLAPSED_CLICKABLE" && it.level == UiLayoutIssueLevel.ERROR })
    }

    @Test
    fun `文本节点尺寸为零时报 ZERO_TEXT_SIZE`() {
        val nodes = listOf(node(1, 0f, 0f, 300f, 0f, text = "副标题"))
        val issues = UiLayoutAudit.audit(nodes, 1080, 2400, minSemanticsNodes = 1)
        assertTrue(issues.any { it.rule == "ZERO_TEXT_SIZE" })
    }

    @Test
    fun `语义节点过少时报 EMPTY_SCREEN`() {
        val issues = UiLayoutAudit.audit(listOf(node(1, 0f, 0f, 100f, 100f, text = "空")), 1080, 2400, minSemanticsNodes = 5)
        assertTrue(issues.any { it.rule == "EMPTY_SCREEN" })
    }

    @Test
    fun `同级小按钮大面积重叠在严格模式下报 ERROR`() {
        val nodes = listOf(
            node(1, 100f, 100f, 220f, 220f, clickable = true),
            node(2, 110f, 110f, 230f, 230f, clickable = true),
        )
        val relaxed = UiLayoutAudit.audit(nodes, 1080, 2400, minSemanticsNodes = 1, strictOverlap = false)
        assertEquals(UiLayoutIssueLevel.WARNING, relaxed.first { it.rule == "OVERLAP_CLICKABLE" }.level)
        val strict = UiLayoutAudit.audit(nodes, 1080, 2400, minSemanticsNodes = 1, strictOverlap = true)
        assertEquals(UiLayoutIssueLevel.ERROR, strict.first { it.rule == "OVERLAP_CLICKABLE" }.level)
    }

    @Test
    fun `全屏遮罩与普通按钮重叠不误报`() {
        val nodes = listOf(
            node(1, 0f, 0f, 1080f, 2400f, clickable = true),
            node(2, 440f, 900f, 640f, 1000f, clickable = true),
        )
        val issues = UiLayoutAudit.audit(nodes, 1080, 2400, minSemanticsNodes = 1)
        assertTrue(issues.none { it.rule == "OVERLAP_CLICKABLE" })
    }
}
