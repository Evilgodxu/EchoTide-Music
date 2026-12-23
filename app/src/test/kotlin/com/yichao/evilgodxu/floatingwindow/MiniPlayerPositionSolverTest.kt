package com.yichao.evilgodxu.floatingwindow

import org.junit.Assert.assertEquals
import org.junit.Test

class MiniPlayerPositionSolverTest {

    private val area = SafeDisplayArea(left = 20, top = 80, right = 1020, bottom = 1800)

    @Test
    fun `比例位置映射到安全区域并按窗口尺寸夹取`() {
        val position = MiniPlayerPositionSolver.positionForRatios(
            xRatio = 1f,
            yRatio = 1f,
            windowWidth = 200,
            windowHeight = 32,
            area = area,
        )

        assertEquals(WindowPoint(820, 1768), position)
    }

    @Test
    fun `位置转比例再还原保持同一屏幕落点`() {
        val ratios = MiniPlayerPositionSolver.ratiosForPosition(
            x = 437f,
            y = 912f,
            windowWidth = 200,
            windowHeight = 32,
            area = area,
        )
        val restored = MiniPlayerPositionSolver.positionForRatios(
            xRatio = ratios.first,
            yRatio = ratios.second,
            windowWidth = 200,
            windowHeight = 32,
            area = area,
        )

        assertEquals(WindowPoint(437, 912), restored)
    }

    @Test
    fun `横竖屏安全区域变化后比例位置不会越界`() {
        val landscape = SafeDisplayArea(left = 48, top = 20, right = 1800, bottom = 960)
        val position = MiniPlayerPositionSolver.positionForRatios(
            xRatio = 0.96f,
            yRatio = 0.9f,
            windowWidth = 196,
            windowHeight = 32,
            area = landscape,
        )

        assertEquals(WindowPoint(1542, 837), position)
    }

    @Test
    fun `拖动位置不会越过状态栏导航栏与挖孔边界`() {
        val position = MiniPlayerPositionSolver.clampedPosition(
            x = -500f,
            y = 5000f,
            windowWidth = 196,
            windowHeight = 32,
            area = area,
        )

        assertEquals(WindowPoint(20, 1768), position)
    }

    @Test
    fun `安全区域窄于窗口时位置仍有确定结果`() {
        val tiny = SafeDisplayArea(left = 50, top = 100, right = 120, bottom = 110)
        val position = MiniPlayerPositionSolver.positionForRatios(
            xRatio = 1f,
            yRatio = 1f,
            windowWidth = 196,
            windowHeight = 32,
            area = tiny,
        )

        assertEquals(WindowPoint(50, 100), position)
    }

    @Test
    fun `靠近左右边缘松手磁吸贴边并保留纵向位置`() {
        val defaultPosition = WindowPoint(422, 80)
        val left = MiniPlayerPositionSolver.snapPosition(
            x = area.left + 30f,
            y = 500f,
            windowWidth = 196,
            windowHeight = 32,
            area = area,
            snapDistancePx = 40,
            defaultPosition = defaultPosition,
        )
        val right = MiniPlayerPositionSolver.snapPosition(
            x = area.right - 196 - 30f,
            y = 500f,
            windowWidth = 196,
            windowHeight = 32,
            area = area,
            snapDistancePx = 40,
            defaultPosition = defaultPosition,
        )

        assertEquals(WindowPoint(20, 500), left)
        assertEquals(WindowPoint(824, 500), right)
    }

    @Test
    fun `远离四边时回到默认位置`() {
        val defaultPosition = WindowPoint(422, 80)
        val middle = MiniPlayerPositionSolver.snapPosition(
            x = 300f,
            y = 500f,
            windowWidth = 196,
            windowHeight = 32,
            area = area,
            snapDistancePx = 40,
            defaultPosition = defaultPosition,
        )

        assertEquals(defaultPosition, middle)
    }

    @Test
    fun `靠近顶部或底部边缘磁吸且水平位置保持`() {
        val bottom = MiniPlayerPositionSolver.snapPosition(
            x = 500f,
            y = 1750f,
            windowWidth = 196,
            windowHeight = 32,
            area = area,
            snapDistancePx = 40,
            defaultPosition = WindowPoint(422, 80),
        )

        assertEquals(WindowPoint(500, 1768), bottom)
    }

    @Test
    fun `默认位置在横竖屏安全区中都为顶部水平居中`() {
        val landscapeArea = SafeDisplayArea(left = 20, top = 20, right = 1820, bottom = 1020)
        val portraitDefault = MiniPlayerPositionSolver.positionForRatios(0.5f, 0f, 196, 32, area)
        val landscapeDefault = MiniPlayerPositionSolver.positionForRatios(0.5f, 0f, 196, 32, landscapeArea)

        assertEquals(WindowPoint(422, 80), portraitDefault)
        assertEquals(WindowPoint(822, 20), landscapeDefault)
    }

    @Test
    fun `收纳圆钮松手吸附最近左右边缘且可换边`() {
        val toRight = MiniPlayerPositionSolver.dockEdgeSnapPosition(
            x = 700f,
            y = 500f,
            windowWidth = 32,
            windowHeight = 32,
            area = area,
        )
        val toLeftNearTop = MiniPlayerPositionSolver.dockEdgeSnapPosition(
            x = 30f,
            y = 85f,
            windowWidth = 32,
            windowHeight = 32,
            area = area,
        )

        assertEquals(DockSnapResult(HorizontalEdge.RIGHT, WindowPoint(988, 500)), toRight)
        assertEquals(DockSnapResult(HorizontalEdge.LEFT, WindowPoint(20, 85)), toLeftNearTop)
    }

    @Test
    fun `下方空间充足时列表向下展开`() {
        assertEquals(
            ExpansionDirection.DOWN,
            MiniPlayerPositionSolver.expansionDirection(100, 32, 240, area),
        )
    }

    @Test
    fun `底部空间不足且上方充足时列表向上展开`() {
        assertEquals(
            ExpansionDirection.UP,
            MiniPlayerPositionSolver.expansionDirection(1700, 32, 240, area),
        )
    }

    @Test
    fun `两侧都放不下时选择可用空间更大的一侧`() {
        val shortArea = SafeDisplayArea(left = 0, top = 0, right = 1080, bottom = 300)

        assertEquals(
            ExpansionDirection.UP,
            MiniPlayerPositionSolver.expansionDirection(260, 32, 240, shortArea),
        )
    }

    @Test
    fun `下滑超过垂直阈值时触发收纳`() {
        assertEquals(true, shouldDockOnVerticalSwipe(70f, 56f))
        assertEquals(false, shouldDockOnVerticalSwipe(40f, 56f))
        assertEquals(false, shouldDockOnVerticalSwipe(-80f, 56f))
        assertEquals(false, shouldDockOnVerticalSwipe(Float.NaN, 56f))
    }

    @Test
    fun `节点随拖动移动时局部坐标反馈不改变绝对屏幕拖动方向`() {
        val initialBarX = 100f
        val initialBarY = 300f
        var barX = initialBarX
        var barY = initialBarY
        val startPointerX = 140f
        val startPointerY = 312f
        val grabOffsetX = initialBarX - startPointerX
        val grabOffsetY = initialBarY - startPointerY

        for (step in 1..60) {
            val pointerScreenX = startPointerX + step * 10f
            val pointerScreenY = startPointerY + step * 16f
            // 模拟 Modifier.offset 移动条身后，触点相对节点局部坐标同步变小
            val localX = pointerScreenX - barX
            val localY = pointerScreenY - barY
            val measuredScreenX = barX + localX
            val measuredScreenY = barY + localY

            val next = MiniPlayerPositionSolver.positionForPointer(
                pointerScreenX = measuredScreenX,
                pointerScreenY = measuredScreenY,
                grabOffsetX = grabOffsetX,
                grabOffsetY = grabOffsetY,
                windowWidth = 196,
                windowHeight = 32,
                area = area,
            )

            assertEquals((initialBarX + step * 10f).toInt(), next.x)
            assertEquals((initialBarY + step * 16f).toInt(), next.y)
            barX = next.x.toFloat()
            barY = next.y.toFloat()
        }
    }

    @Test
    fun `窗口位置变化时静止触点的屏幕坐标计算结果保持不变`() {
        val grabOffsetY = -12f
        val stationaryPointerScreenY = 312f

        val beforeWindowMove = MiniPlayerPositionSolver.positionForPointer(
            pointerScreenX = 140f,
            pointerScreenY = stationaryPointerScreenY,
            grabOffsetX = -40f,
            grabOffsetY = grabOffsetY,
            windowWidth = 196,
            windowHeight = 32,
            area = area,
        )
        // 模拟窗口自身已经移动到新位置，而触点显示屏坐标不变
        val afterWindowMove = MiniPlayerPositionSolver.positionForPointer(
            pointerScreenX = 140f,
            pointerScreenY = stationaryPointerScreenY,
            grabOffsetX = -40f,
            grabOffsetY = grabOffsetY,
            windowWidth = 196,
            windowHeight = 32,
            area = area,
        )

        assertEquals(WindowPoint(100, 300), beforeWindowMove)
        assertEquals(beforeWindowMove, afterWindowMove)
    }

    @Test
    fun `绝对触点越出安全区后夹取且回移无需重建抓取锚点`() {
        val clampedAtTop = MiniPlayerPositionSolver.positionForPointer(
            pointerScreenX = 140f,
            pointerScreenY = -400f,
            grabOffsetX = -40f,
            grabOffsetY = -12f,
            windowWidth = 196,
            windowHeight = 32,
            area = area,
        )
        val movedBack = MiniPlayerPositionSolver.positionForPointer(
            pointerScreenX = 140f,
            pointerScreenY = 120f,
            grabOffsetX = -40f,
            grabOffsetY = -12f,
            windowWidth = 196,
            windowHeight = 32,
            area = area,
        )

        assertEquals(WindowPoint(100, 80), clampedAtTop)
        assertEquals(WindowPoint(100, 108), movedBack)
    }
}
