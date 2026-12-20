package com.yichao.evilgodxu.syncplayback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// 同步播放状态机：跟随、匹配取消、接管退出
class SyncPlaybackMachineTest {

    private fun snapshot(
        trackKey: String,
        isPlaying: Boolean = true,
        positionMs: Long = 0L,
        updatedAtMs: Long = 0L,
        speed: Float = 1f,
    ) = SyncSourceSnapshot(
        trackKey = trackKey,
        isPlaying = isPlaying,
        basePositionMs = positionMs,
        positionUpdatedAtMs = updatedAtMs,
        playbackSpeed = if (isPlaying) speed else 0f,
    )

    private fun enabledMachine(): SyncPlaybackMachine = SyncPlaybackMachine().apply { setEnabled(true) }

    @Test
    fun `默认关闭且外部会话变化被忽略`() {
        val machine = SyncPlaybackMachine()

        assertFalse(machine.enabled)
        assertEquals(SyncPlaybackPhase.WAITING, machine.phase)
        assertEquals(emptyList<SyncMachineEffect>(), machine.onExternalChanged(snapshot("a")))
        assertEquals(SyncPlaybackPhase.WAITING, machine.phase)
        assertFalse(machine.beginMatching("a", sourceWasPlaying = true))
    }

    @Test
    fun `开启后随外部会话在等待与跟随间切换`() {
        val machine = enabledMachine()

        assertEquals(emptyList<SyncMachineEffect>(), machine.onExternalChanged(snapshot("a")))
        assertEquals(SyncPlaybackPhase.FOLLOWING, machine.phase)

        assertEquals(emptyList<SyncMachineEffect>(), machine.onExternalChanged(null))
        assertEquals(SyncPlaybackPhase.WAITING, machine.phase)
    }

    @Test
    fun `只有跟随时才能开始匹配`() {
        val machine = enabledMachine()

        assertFalse(machine.beginMatching("a", sourceWasPlaying = true))
        machine.onExternalChanged(snapshot("a"))
        assertTrue(machine.beginMatching("a", sourceWasPlaying = true))
        assertEquals(SyncPlaybackPhase.MATCHING, machine.phase)
        assertFalse(machine.beginMatching("a", sourceWasPlaying = true))
    }

    @Test
    fun `匹配期间相同曲目继续播放不取消`() {
        val machine = enabledMachine()
        machine.onExternalChanged(snapshot("a"))
        machine.beginMatching("a", sourceWasPlaying = true)

        assertEquals(emptyList<SyncMachineEffect>(), machine.onExternalChanged(snapshot("a")))
        assertEquals(SyncPlaybackPhase.MATCHING, machine.phase)
    }

    @Test
    fun `匹配期间外部切歌取消接管并回到跟随`() {
        val machine = enabledMachine()
        machine.onExternalChanged(snapshot("a"))
        machine.beginMatching("a", sourceWasPlaying = true)

        assertEquals(listOf(SyncMachineEffect.CancelMatching), machine.onExternalChanged(snapshot("b")))
        assertEquals(SyncPlaybackPhase.FOLLOWING, machine.phase)
    }

    @Test
    fun `匹配期间外部暂停取消接管并保持跟随`() {
        val machine = enabledMachine()
        machine.onExternalChanged(snapshot("a"))
        machine.beginMatching("a", sourceWasPlaying = true)

        assertEquals(listOf(SyncMachineEffect.CancelMatching), machine.onExternalChanged(snapshot("a", isPlaying = false)))
        assertEquals(SyncPlaybackPhase.FOLLOWING, machine.phase)
    }

    @Test
    fun `匹配期间外部会话消失取消接管并回到等待`() {
        val machine = enabledMachine()
        machine.onExternalChanged(snapshot("a"))
        machine.beginMatching("a", sourceWasPlaying = true)

        assertEquals(listOf(SyncMachineEffect.CancelMatching), machine.onExternalChanged(null))
        assertEquals(SyncPlaybackPhase.WAITING, machine.phase)
    }

    @Test
    fun `匹配期间由我们暂停源应用不取消接管`() {
        val machine = enabledMachine()
        machine.onExternalChanged(snapshot("a"))
        machine.beginMatching("a", sourceWasPlaying = true)
        machine.markSourcePausedByUs()

        assertEquals(emptyList<SyncMachineEffect>(), machine.onExternalChanged(snapshot("a", isPlaying = false)))
        assertEquals(SyncPlaybackPhase.MATCHING, machine.phase)
        assertTrue(machine.completeMatching())
        assertEquals(SyncPlaybackPhase.TAKEN_OVER, machine.phase)
    }

    @Test
    fun `匹配失败按最新外部会话回到跟随或等待`() {
        val following = enabledMachine()
        following.onExternalChanged(snapshot("a"))
        following.beginMatching("a", sourceWasPlaying = true)
        following.failMatching(hasExternalSession = true)
        assertEquals(SyncPlaybackPhase.FOLLOWING, following.phase)

        val waiting = enabledMachine()
        waiting.onExternalChanged(snapshot("a"))
        waiting.beginMatching("a", sourceWasPlaying = true)
        waiting.failMatching(hasExternalSession = false)
        assertEquals(SyncPlaybackPhase.WAITING, waiting.phase)
    }

    @Test
    fun `接管期间源会话暂停不算退出`() {
        val machine = enabledMachine()
        machine.onExternalChanged(snapshot("a"))
        machine.beginMatching("a", sourceWasPlaying = true)
        machine.markSourcePausedByUs()
        machine.completeMatching()

        assertEquals(emptyList<SyncMachineEffect>(), machine.onExternalChanged(snapshot("a", isPlaying = false)))
        assertEquals(SyncPlaybackPhase.TAKEN_OVER, machine.phase)
    }

    @Test
    fun `接管期间源应用重新播放退出接管回到跟随`() {
        val machine = enabledMachine()
        machine.onExternalChanged(snapshot("a"))
        machine.beginMatching("a", sourceWasPlaying = true)
        machine.markSourcePausedByUs()
        machine.completeMatching()
        machine.onExternalChanged(snapshot("a", isPlaying = false))

        assertEquals(listOf(SyncMachineEffect.ExitTakeover), machine.onExternalChanged(snapshot("a", isPlaying = true)))
        assertEquals(SyncPlaybackPhase.FOLLOWING, machine.phase)
    }

    @Test
    fun `接管期间外部切歌退出接管`() {
        val machine = enabledMachine()
        machine.onExternalChanged(snapshot("a"))
        machine.beginMatching("a", sourceWasPlaying = true)
        machine.completeMatching()

        assertEquals(listOf(SyncMachineEffect.ExitTakeover), machine.onExternalChanged(snapshot("b")))
        assertEquals(SyncPlaybackPhase.FOLLOWING, machine.phase)
    }

    @Test
    fun `接管期间源会话消失不影响接管`() {
        val machine = enabledMachine()
        machine.onExternalChanged(snapshot("a"))
        machine.beginMatching("a", sourceWasPlaying = true)
        machine.completeMatching()

        assertEquals(emptyList<SyncMachineEffect>(), machine.onExternalChanged(null))
        assertEquals(SyncPlaybackPhase.TAKEN_OVER, machine.phase)
    }

    @Test
    fun `主动退出接管按外部会话是否存在决定阶段`() {
        val withSource = enabledMachine()
        withSource.onExternalChanged(snapshot("a"))
        withSource.beginMatching("a", sourceWasPlaying = true)
        withSource.completeMatching()
        assertTrue(withSource.exitTakeover(hasExternalSession = true))
        assertEquals(SyncPlaybackPhase.FOLLOWING, withSource.phase)
        assertFalse(withSource.exitTakeover(hasExternalSession = true))

        val withoutSource = enabledMachine()
        withoutSource.onExternalChanged(snapshot("a"))
        withoutSource.beginMatching("a", sourceWasPlaying = true)
        withoutSource.completeMatching()
        assertTrue(withoutSource.exitTakeover(hasExternalSession = false))
        assertEquals(SyncPlaybackPhase.WAITING, withoutSource.phase)
    }

    @Test
    fun `关闭开关清空匹配与接管记录并停止响应外部变化`() {
        val machine = enabledMachine()
        machine.onExternalChanged(snapshot("a"))
        machine.beginMatching("a", sourceWasPlaying = true)
        machine.completeMatching()

        machine.setEnabled(false)
        assertFalse(machine.enabled)
        assertEquals(SyncPlaybackPhase.WAITING, machine.phase)
        assertEquals(emptyList<SyncMachineEffect>(), machine.onExternalChanged(snapshot("b")))
        assertFalse(machine.completeMatching())
    }

    @Test
    fun `进度快照按倍速外推且暂停时不外推`() {
        val playing = snapshot("a", positionMs = 10_000L, updatedAtMs = 1_000L, speed = 1.5f)
        assertEquals(10_000L, playing.positionAt(1_000L))
        assertEquals(17_500L, playing.positionAt(6_000L))

        val paused = snapshot("a", isPlaying = false, positionMs = 42_000L, updatedAtMs = 1_000L)
        assertEquals(42_000L, paused.positionAt(60_000L))
    }
}