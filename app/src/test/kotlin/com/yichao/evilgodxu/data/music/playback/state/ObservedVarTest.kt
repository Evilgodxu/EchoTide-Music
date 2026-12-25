package com.yichao.evilgodxu.data.music.playback.state

import org.junit.Assert.assertEquals
import org.junit.Test

// 可观察变量：值变化才通知，相同值不重复通知
class ObservedVarTest {

    @Test
    fun `写入不同值才通知且读出为最新值`() {
        var notifications = 0
        val variable = ObservedVar(0, onChanged = { notifications++ })

        variable.value = 3
        assertEquals(3, variable.value)
        assertEquals(1, notifications)

        variable.value = 3
        assertEquals(1, notifications)
        assertEquals(3, variable.state.value)
    }

    @Test
    fun `委托读写与普通属性一致`() {
        var notifications = 0
        val variable = ObservedVar("a", onChanged = { notifications++ })

        var mirrored by variable
        assertEquals("a", mirrored)

        mirrored = "b"
        assertEquals("b", variable.value)
        assertEquals(1, notifications)
    }
}