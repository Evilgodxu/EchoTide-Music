package com.yichao.evilgodxu.core.ui.plugin

data class UiSnapshotBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val area: Float get() = width.coerceAtLeast(0f) * height.coerceAtLeast(0f)

    fun intersectionArea(other: UiSnapshotBounds): Float {
        val w = (minOf(right, other.right) - maxOf(left, other.left)).coerceAtLeast(0f)
        val h = (minOf(bottom, other.bottom) - maxOf(top, other.top)).coerceAtLeast(0f)
        return w * h
    }
}

data class UiSnapshotNodeInfo(
    val id: Int,
    val parentId: Int?,
    val text: String,
    val contentDescription: String,
    val clickable: Boolean,
    val bounds: UiSnapshotBounds,
    // bounds 是按父容器裁剪框求交后的可见框（LazyColumn 边缘项可能只有一部分高宽）；
    // layoutWidth/layoutHeight 是未裁剪的测量尺寸，用于区分“被滚动容器裁掉一部分”与“真的被测成 0 尺寸”。
    val layoutWidthPx: Float = bounds.width,
    val layoutHeightPx: Float = bounds.height,
)

enum class UiLayoutIssueLevel { ERROR, WARNING }

data class UiLayoutIssue(
    val level: UiLayoutIssueLevel,
    val rule: String,
    val message: String,
)

/**
 * 对快照中可见语义节点做通用布局健康检查，不绑定具体页面文案，用于提前拦截“控件被挤成零高、同级按钮叠在一起”等回归。
 * 相邻预加载页、跑马灯内部文字或全屏遮罩可能造成合理越界/重叠，因此这类规则只报 WARNING。
 */
object UiLayoutAudit {
    fun audit(
        nodes: List<UiSnapshotNodeInfo>,
        widthPx: Int,
        heightPx: Int,
        minSemanticsNodes: Int = 6,
        minClickableSizePx: Float = 20f,
        strictOverlap: Boolean = false,
    ): List<UiLayoutIssue> {
        val issues = mutableListOf<UiLayoutIssue>()
        if (nodes.size < minSemanticsNodes) {
            issues += UiLayoutIssue(
                UiLayoutIssueLevel.ERROR,
                "EMPTY_SCREEN",
                "可见语义节点仅 ${nodes.size} 个，低于预期下限 $minSemanticsNodes，界面可能整体未挂载或被裁掉",
            )
        }

        nodes.forEach { node ->
            val b = node.bounds
            val label = node.text.ifBlank { node.contentDescription }.take(24).ifBlank { "id=${node.id}" }
            if (node.clickable && (node.layoutWidthPx < minClickableSizePx || node.layoutHeightPx < minClickableSizePx)) {
                issues += UiLayoutIssue(
                    UiLayoutIssueLevel.ERROR,
                    "COLLAPSED_CLICKABLE",
                    "可点击节点 [$label] 布局尺寸过小：${node.layoutWidthPx.toInt()}x${node.layoutHeightPx.toInt()}px（可见框 ${b.left.toInt()},${b.top.toInt()}..${b.right.toInt()},${b.bottom.toInt()}），下限 ${minClickableSizePx.toInt()}px",
                )
            }
            if (node.text.isNotBlank() && (node.layoutWidthPx <= 0f || node.layoutHeightPx <= 0f)) {
                issues += UiLayoutIssue(
                    UiLayoutIssueLevel.ERROR,
                    "ZERO_TEXT_SIZE",
                    "文本节点 [$label] 布局尺寸为零：${node.layoutWidthPx.toInt()}x${node.layoutHeightPx.toInt()}px",
                )
            }
            if (node.text.isNotBlank() || node.clickable) {
                val margin = 4f
                if (b.right < -margin || b.bottom < -margin || b.left > widthPx + margin || b.top > heightPx + margin) {
                    issues += UiLayoutIssue(
                        UiLayoutIssueLevel.WARNING,
                        "OFF_WINDOW",
                        "节点 [$label] 完全落在屏幕外：${b.left.toInt()},${b.top.toInt()}..${b.right.toInt()},${b.bottom.toInt()}",
                    )
                }
            }
        }

        val windowArea = widthPx.toFloat() * heightPx.toFloat()
        val clickableByParent = nodes.filter { it.clickable && it.bounds.area > 0f }.groupBy { it.parentId }
        for ((_, siblings) in clickableByParent) {
            for (i in siblings.indices) {
                for (j in i + 1 until siblings.size) {
                    val a = siblings[i]
                    val b = siblings[j]
                    if (a.bounds.area > windowArea * 0.6f || b.bounds.area > windowArea * 0.6f) continue
                    val overlap = a.bounds.intersectionArea(b.bounds)
                    val minArea = minOf(a.bounds.area, b.bounds.area)
                    if (minArea > 0f && overlap > minArea * 0.4f) {
                        val la = a.text.ifBlank { a.contentDescription }.take(16).ifBlank { "id=${a.id}" }
                        val lb = b.text.ifBlank { b.contentDescription }.take(16).ifBlank { "id=${b.id}" }
                        issues += UiLayoutIssue(
                            if (strictOverlap) UiLayoutIssueLevel.ERROR else UiLayoutIssueLevel.WARNING,
                            "OVERLAP_CLICKABLE",
                            "同级可点击节点 [$la] 与 [$lb] 重叠面积占较小者的 ${(overlap / minArea * 100).toInt()}%",
                        )
                    }
                }
            }
        }
        return issues
    }
}
