package com.yichao.evilgodxu.floatingwindow

import kotlin.math.roundToInt

internal data class SafeDisplayArea(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

internal data class WindowPoint(
    val x: Int,
    val y: Int,
)

internal data class DockSnapResult(
    val edge: HorizontalEdge,
    val position: WindowPoint,
)

internal enum class HorizontalEdge {
    LEFT,
    RIGHT,
}

internal enum class ExpansionDirection {
    DOWN,
    UP,
}

internal object MiniPlayerPositionSolver {

    fun positionForRatios(
        xRatio: Float,
        yRatio: Float,
        windowWidth: Int,
        windowHeight: Int,
        area: SafeDisplayArea,
    ): WindowPoint {
        val xRange = xRange(windowWidth, area)
        val yRange = yRange(windowHeight, area)
        val safeXRatio = if (xRatio.isFinite()) xRatio.coerceIn(0f, 1f) else 0.5f
        val safeYRatio = if (yRatio.isFinite()) yRatio.coerceIn(0f, 1f) else 0f
        return WindowPoint(
            x = (xRange.first + (xRange.second - xRange.first) * safeXRatio).roundToInt(),
            y = (yRange.first + (yRange.second - yRange.first) * safeYRatio).roundToInt(),
        )
    }

    fun ratiosForPosition(
        x: Float,
        y: Float,
        windowWidth: Int,
        windowHeight: Int,
        area: SafeDisplayArea,
    ): Pair<Float, Float> {
        val xRange = xRange(windowWidth, area)
        val yRange = yRange(windowHeight, area)
        val xSpan = (xRange.second - xRange.first).toFloat()
        val ySpan = (yRange.second - yRange.first).toFloat()
        val xRatio = if (xSpan > 0f) ((x - xRange.first) / xSpan).coerceIn(0f, 1f) else 0.5f
        val yRatio = if (ySpan > 0f) ((y - yRange.first) / ySpan).coerceIn(0f, 1f) else 0f
        return xRatio to yRatio
    }

    fun clampedPosition(
        x: Float,
        y: Float,
        windowWidth: Int,
        windowHeight: Int,
        area: SafeDisplayArea,
    ): WindowPoint {
        val xRange = xRange(windowWidth, area)
        val yRange = yRange(windowHeight, area)
        return WindowPoint(
            x = x.roundToInt().coerceIn(xRange.first, xRange.second),
            y = y.roundToInt().coerceIn(yRange.first, yRange.second),
        )
    }

    /** 由绝对屏幕触点与抓取偏移直接求目标位置，避免移动节点后局部坐标差反向反馈 */
    fun positionForPointer(
        pointerScreenX: Float,
        pointerScreenY: Float,
        grabOffsetX: Float,
        grabOffsetY: Float,
        windowWidth: Int,
        windowHeight: Int,
        area: SafeDisplayArea,
    ): WindowPoint = clampedPosition(
        x = pointerScreenX + grabOffsetX,
        y = pointerScreenY + grabOffsetY,
        windowWidth = windowWidth,
        windowHeight = windowHeight,
        area = area,
    )

    /** 贴近任一边缘时按原轴磁吸；四边都够不着的中间区域松手回默认位置 */
    fun snapPosition(
        x: Float,
        y: Float,
        windowWidth: Int,
        windowHeight: Int,
        area: SafeDisplayArea,
        snapDistancePx: Int,
        defaultPosition: WindowPoint,
    ): WindowPoint {
        val clamped = clampedPosition(x, y, windowWidth, windowHeight, area)
        val xRange = xRange(windowWidth, area)
        val yRange = yRange(windowHeight, area)
        val leftDistance = clamped.x - xRange.first
        val rightDistance = xRange.second - clamped.x
        val topDistance = clamped.y - yRange.first
        val bottomDistance = yRange.second - clamped.y
        val nearAnyEdge = leftDistance <= snapDistancePx || rightDistance <= snapDistancePx ||
            topDistance <= snapDistancePx || bottomDistance <= snapDistancePx
        if (!nearAnyEdge) {
            return clampedPosition(
                defaultPosition.x.toFloat(),
                defaultPosition.y.toFloat(),
                windowWidth,
                windowHeight,
                area,
            )
        }

        val targetX = when {
            leftDistance <= snapDistancePx && leftDistance <= rightDistance -> xRange.first
            rightDistance <= snapDistancePx -> xRange.second
            else -> clamped.x
        }
        val targetY = when {
            topDistance <= snapDistancePx && topDistance <= bottomDistance -> yRange.first
            bottomDistance <= snapDistancePx -> yRange.second
            else -> clamped.y
        }
        return WindowPoint(targetX, targetY)
    }

    /** 收纳圆钮松手吸附到最近的左或右边缘，保留当前纵向位置 */
    fun dockEdgeSnapPosition(
        x: Float,
        y: Float,
        windowWidth: Int,
        windowHeight: Int,
        area: SafeDisplayArea,
    ): DockSnapResult {
        val edge = nearestHorizontalEdge(x, windowWidth, area)
        val clamped = clampedPosition(x, y, windowWidth, windowHeight, area)
        val xRange = xRange(windowWidth, area)
        return DockSnapResult(
            edge = edge,
            position = WindowPoint(
                x = if (edge == HorizontalEdge.LEFT) xRange.first else xRange.second,
                y = clamped.y,
            ),
        )
    }

    /** 优先向不越界的一侧展开；两侧都放不下时给列表更大的一侧 */
    fun expansionDirection(
        barY: Int,
        barHeight: Int,
        expandedHeight: Int,
        area: SafeDisplayArea,
    ): ExpansionDirection {
        val extraHeight = (expandedHeight - barHeight).coerceAtLeast(0)
        val spaceBelow = area.bottom - (barY + barHeight)
        if (spaceBelow >= extraHeight) return ExpansionDirection.DOWN
        val spaceAbove = barY - area.top
        if (spaceAbove >= extraHeight) return ExpansionDirection.UP
        return if (spaceAbove > spaceBelow) ExpansionDirection.UP else ExpansionDirection.DOWN
    }

    fun nearestHorizontalEdge(barX: Float, barWidth: Int, area: SafeDisplayArea): HorizontalEdge {
        val center = barX + barWidth / 2f
        return if (center - area.left <= area.right - center) HorizontalEdge.LEFT else HorizontalEdge.RIGHT
    }

    private fun xRange(windowWidth: Int, area: SafeDisplayArea): Pair<Int, Int> {
        val minX = area.left
        val maxX = (area.right - windowWidth).coerceAtLeast(minX)
        return minX to maxX
    }

    private fun yRange(windowHeight: Int, area: SafeDisplayArea): Pair<Int, Int> {
        val minY = area.top
        val maxY = (area.bottom - windowHeight).coerceAtLeast(minY)
        return minY to maxY
    }
}

internal fun shouldDockOnVerticalSwipe(
    totalDy: Float,
    verticalThresholdPx: Float,
): Boolean = totalDy.isFinite() && totalDy > verticalThresholdPx
