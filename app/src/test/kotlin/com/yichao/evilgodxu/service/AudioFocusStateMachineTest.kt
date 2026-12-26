package com.yichao.evilgodxu.service

import com.yichao.evilgodxu.service.AudioFocusStateMachine.Effect
import com.yichao.evilgodxu.service.AudioFocusStateMachine.FocusEvent
import com.yichao.evilgodxu.service.AudioFocusStateMachine.FocusRequestResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioFocusStateMachineTest {

    private val machine = AudioFocusStateMachine()

    private fun startPlayingWithFocus() {
        assertEquals(listOf(Effect.RequestFocus), machine.onPlayWhenReadyChanged(true))
        assertEquals(listOf(Effect.ReclaimUsbDevice), machine.onFocusRequestResult(FocusRequestResult.Granted))
        assertTrue(machine.focusHeld)
    }

    @Test
    fun `可闪避失焦不触发任何暂停或设备释放`() {
        startPlayingWithFocus()
        repeat(5) {
            assertEquals(emptyList<Effect>(), machine.onFocusChange(FocusEvent.LossTransientCanDuck, true))
        }
        // 焦点状态未被可闪避事件破坏，用户暂停后正常起播也不会多申请焦点
        assertTrue(machine.focusHeld)
        assertEquals(emptyList<Effect>(), machine.onPlayWhenReadyChanged(false))
        assertEquals(emptyList<Effect>(), machine.onPlayWhenReadyChanged(true))
    }

    @Test
    fun `已持焦点时引擎回报起播不重复申请焦点`() {
        startPlayingWithFocus()
        assertEquals(emptyList<Effect>(), machine.onPlayWhenReadyChanged(true))
        assertFalse(machine.focusHeld.not())
    }

    @Test
    fun `短暂失焦整轮只归还一次设备并在焦点恢复时续播`() {
        startPlayingWithFocus()
        assertEquals(
            listOf(Effect.PauseEngine, Effect.ReleaseUsbDevice),
            machine.onFocusChange(FocusEvent.LossTransient, true),
        )
        assertFalse(machine.focusHeld)
        // 同一轮里再来短暂失焦：引擎已暂停，既不重复解绑设备也不重复发暂停
        assertEquals(
            emptyList<Effect>(),
            machine.onFocusChange(FocusEvent.LossTransient, false),
        )
        assertEquals(emptyList<Effect>(), machine.onPlayWhenReadyChanged(false))
        // 焦点回来：先收回设备再恢复，引擎真正起播后不再重申请焦点
        assertEquals(
            listOf(Effect.ReclaimUsbDevice, Effect.ResumeEngine),
            machine.onFocusChange(FocusEvent.Gain, false),
        )
        assertTrue(machine.focusHeld)
        assertEquals(emptyList<Effect>(), machine.onPlayWhenReadyChanged(true))
    }

    @Test
    fun `短暂失焦前用户本就未在播放则恢复时不自动起播`() {
        assertEquals(emptyList<Effect>(), machine.onFocusChange(FocusEvent.LossTransient, false))
        assertEquals(listOf(Effect.ReclaimUsbDevice), machine.onFocusChange(FocusEvent.Gain, false))
    }

    @Test
    fun `GAIN后异步恢复尚未生效又遇新一轮短暂失焦仍能续播`() {
        startPlayingWithFocus()
        machine.onFocusChange(FocusEvent.LossTransient, true)
        // GAIN 派发 ResumeEngine，引擎线程尚未执行 play，playWhenReady 仍是 false
        assertEquals(
            listOf(Effect.ReclaimUsbDevice, Effect.ResumeEngine),
            machine.onFocusChange(FocusEvent.Gain, false),
        )
        // 新一轮通知紧跟着到达：不能因为此刻引擎字段是 false 就把续播意图覆盖掉
        assertEquals(
            listOf(Effect.PauseEngine, Effect.ReleaseUsbDevice),
            machine.onFocusChange(FocusEvent.LossTransient, false),
        )
        machine.onPlayWhenReadyChanged(false)
        assertEquals(
            listOf(Effect.ReclaimUsbDevice, Effect.ResumeEngine),
            machine.onFocusChange(FocusEvent.Gain, false),
        )
    }

    @Test
    fun `焦点恢复后迟到的焦点暂停回调不被误判成用户暂停`() {
        startPlayingWithFocus()
        machine.onFocusChange(FocusEvent.LossTransient, true)
        machine.onFocusChange(FocusEvent.Gain, false)
        // 迟到的焦点暂停 false 回调在 GAIN 之后才送达主线程
        assertEquals(emptyList<Effect>(), machine.onPlayWhenReadyChanged(false))
        // 随后排在前面的恢复命令生效，引擎回报 true：应正常保持播放，且不重复申请焦点
        assertEquals(emptyList<Effect>(), machine.onPlayWhenReadyChanged(true))
        assertTrue(machine.focusHeld)
    }

    @Test
    fun `焦点申请延迟授予时保持暂停并在系统授予GAIN后恢复`() {
        startPlayingWithFocus()
        machine.onFocusChange(FocusEvent.LossTransient, true)
        machine.onFocusChange(FocusEvent.Gain, false)
        // 假设恢复后又发生起播动作触发申请，系统返回延迟授予
        assertEquals(listOf(Effect.PauseEngine), machine.onFocusRequestResult(FocusRequestResult.Delayed))
        // 延迟授予期间引擎尝试起播也会被拦下，直到系统回调 GAIN
        assertEquals(listOf(Effect.PauseEngine), machine.onPlayWhenReadyChanged(true))
        assertEquals(
            listOf(Effect.ReclaimUsbDevice, Effect.ResumeEngine),
            machine.onFocusChange(FocusEvent.Gain, false),
        )
    }

    @Test
    fun `焦点申请被拒时不自动播放且用户再次起播可重新申请`() {
        startPlayingWithFocus()
        assertEquals(listOf(Effect.PauseEngine), machine.onFocusRequestResult(FocusRequestResult.Failed))
        assertFalse(machine.focusHeld)
        assertEquals(listOf(Effect.RequestFocus), machine.onPlayWhenReadyChanged(true))
        assertEquals(listOf(Effect.ReclaimUsbDevice), machine.onFocusRequestResult(FocusRequestResult.Granted))
        assertEquals(emptyList<Effect>(), machine.onPlayWhenReadyChanged(true))
    }

    @Test
    fun `失焦期间明确用户暂停后不再自动续播`() {
        startPlayingWithFocus()
        machine.onFocusChange(FocusEvent.LossTransient, true)
        machine.onUserPause()
        assertEquals(listOf(Effect.ReclaimUsbDevice), machine.onFocusChange(FocusEvent.Gain, false))
        assertFalse(machine.focusHeld.not())
    }

    @Test
    fun `非焦点暂停与曲末结束都取消自动续播`() {
        startPlayingWithFocus()
        machine.onFocusChange(FocusEvent.LossTransient, true)
        // 失焦期间引擎自己因曲末或异常停了（非焦点暂停标记已被其他事件配对或曲末标记）
        machine.onPlayWhenReadyChanged(false, endOfItem = true)
        assertEquals(listOf(Effect.ReclaimUsbDevice), machine.onFocusChange(FocusEvent.Gain, false))
    }

    @Test
    fun `永久失焦暂停并放弃焦点且GAIN不自动续播`() {
        startPlayingWithFocus()
        assertEquals(
            listOf(Effect.PauseEngine, Effect.ReleaseUsbDevice, Effect.AbandonFocus),
            machine.onFocusChange(FocusEvent.Loss, true),
        )
        assertFalse(machine.focusHeld)
        machine.onPlayWhenReadyChanged(false)
        assertEquals(listOf(Effect.ReclaimUsbDevice), machine.onFocusChange(FocusEvent.Gain, false))
    }

    @Test
    fun `独占模式彻底退出焦点体系关闭后按播放意图补占焦点`() {
        startPlayingWithFocus()
        assertEquals(listOf(Effect.AbandonFocus), machine.setExclusiveMode(true, wantsPlayback = true))
        assertFalse(machine.focusHeld)
        // 独占期间失焦与申请结果一律不触发暂停
        assertEquals(emptyList<Effect>(), machine.onFocusChange(FocusEvent.LossTransient, true))
        assertEquals(emptyList<Effect>(), machine.onFocusChange(FocusEvent.Loss, true))
        assertEquals(emptyList<Effect>(), machine.onFocusRequestResult(FocusRequestResult.Granted))
        assertEquals(emptyList<Effect>(), machine.onPlayWhenReadyChanged(false))
        // 回到常规模式且在播：补占焦点
        assertEquals(listOf(Effect.RequestFocus), machine.setExclusiveMode(false, wantsPlayback = true))
        assertEquals(listOf(Effect.ReclaimUsbDevice), machine.onFocusRequestResult(FocusRequestResult.Granted))
    }
}
