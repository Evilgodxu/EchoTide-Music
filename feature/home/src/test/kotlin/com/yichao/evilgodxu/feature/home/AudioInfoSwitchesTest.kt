package com.yichao.evilgodxu.feature.home

import com.yichao.evilgodxu.feature.home.component.audioinfo.TimerSwitchEffect
import com.yichao.evilgodxu.feature.home.component.audioinfo.timerSwitchChecked
import com.yichao.evilgodxu.feature.home.component.audioinfo.timerSwitchEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 播放面板定时关闭开关：开启态推导与切换效果 */
class AudioInfoSwitchesTest {

    @Test
    fun `定时未运行且对话框未开时开关为关闭`() {
        assertFalse(timerSwitchChecked(timerRemainingMinutes = 0, dialogVisible = false))
    }

    @Test
    fun `倒计时进行中或对话框打开时开关为开启`() {
        assertTrue(timerSwitchChecked(timerRemainingMinutes = 10, dialogVisible = false))
        assertTrue(timerSwitchChecked(timerRemainingMinutes = 0, dialogVisible = true))
        assertTrue(timerSwitchChecked(timerRemainingMinutes = 5, dialogVisible = true))
    }

    @Test
    fun `打开定时开关只弹对话框不停止既有定时`() {
        assertEquals(
            TimerSwitchEffect(showDialog = true, stopTimer = false),
            timerSwitchEffect(enabled = true),
        )
    }

    @Test
    fun `关闭定时开关直接重置并关闭对话框`() {
        assertEquals(
            TimerSwitchEffect(showDialog = false, stopTimer = true),
            timerSwitchEffect(enabled = false),
        )
    }
}