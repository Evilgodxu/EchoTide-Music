package com.yichao.evilgodxu.feature.home.component.timer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 首页定时关闭状态持有者：对话框交互与倒计时动作 */
@OptIn(ExperimentalCoroutinesApi::class)
class HomeTimerViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `初始状态取源快照且对话框收起`() = runTest(dispatcher) {
        val source = FakeHomeTimerSource()
        val viewModel = HomeTimerViewModel(source)
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(15, state.minutes)
        assertEquals(0, state.remainingMinutes)
        assertFalse(state.dialogVisible)
    }

    @Test
    fun `源快照变化后分钟与剩余时间同步`() = runTest(dispatcher) {
        val source = FakeHomeTimerSource()
        val viewModel = HomeTimerViewModel(source)
        runCurrent()

        source.replace(source.state.value.copy(minutes = 30, remainingMinutes = 12))
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(30, state.minutes)
        assertEquals(12, state.remainingMinutes)
    }

    @Test
    fun `打开与关闭配置对话框`() = runTest(dispatcher) {
        val source = FakeHomeTimerSource()
        val viewModel = HomeTimerViewModel(source)
        runCurrent()

        viewModel.onDialogOpen()
        runCurrent()
        assertTrue(viewModel.uiState.value.dialogVisible)

        viewModel.onDialogDismiss()
        runCurrent()
        assertFalse(viewModel.uiState.value.dialogVisible)
    }

    @Test
    fun `调整分钟数转发到源`() = runTest(dispatcher) {
        val source = FakeHomeTimerSource()
        val viewModel = HomeTimerViewModel(source)
        runCurrent()

        viewModel.onMinutesChange(25)
        runCurrent()

        assertEquals(listOf(25), source.setMinutesCalls)
        assertEquals(25, viewModel.uiState.value.minutes)
    }

    @Test
    fun `确认按当前分钟启动倒计时并收起对话框`() = runTest(dispatcher) {
        val source = FakeHomeTimerSource()
        val viewModel = HomeTimerViewModel(source)
        runCurrent()
        viewModel.onDialogOpen()
        runCurrent()

        viewModel.onConfirm()
        runCurrent()

        assertEquals(listOf(15), source.startedMinutes)
        assertFalse(viewModel.uiState.value.dialogVisible)
    }

    @Test
    fun `点击剩余时间徽标取消倒计时`() = runTest(dispatcher) {
        val source = FakeHomeTimerSource()
        val viewModel = HomeTimerViewModel(source)
        runCurrent()

        viewModel.onStopTimer()

        assertEquals(1, source.stopCalls)
    }

    @Test
    fun `开启定时开关只弹出对话框不清倒计时`() = runTest(dispatcher) {
        val source = FakeHomeTimerSource()
        val viewModel = HomeTimerViewModel(source)
        runCurrent()

        viewModel.onSwitchChange(true)
        runCurrent()

        assertTrue(viewModel.uiState.value.dialogVisible)
        assertEquals(0, source.stopCalls)
    }

    @Test
    fun `关闭定时开关停止倒计时并收起对话框`() = runTest(dispatcher) {
        val source = FakeHomeTimerSource()
        val viewModel = HomeTimerViewModel(source)
        runCurrent()
        viewModel.onDialogOpen()
        runCurrent()

        viewModel.onSwitchChange(false)
        runCurrent()

        assertFalse(viewModel.uiState.value.dialogVisible)
        assertEquals(1, source.stopCalls)
    }
}

private class FakeHomeTimerSource : HomeTimerSource {
    val state = MutableStateFlow(HomeTimerUiState(minutes = 15, remainingMinutes = 0))
    val setMinutesCalls = mutableListOf<Int>()
    val startedMinutes = mutableListOf<Int>()
    var stopCalls = 0

    fun replace(value: HomeTimerUiState) {
        state.value = value
    }

    override fun snapshot(): HomeTimerUiState = state.value

    override fun observe(): Flow<HomeTimerUiState> = state

    override fun setMinutes(minutes: Int) {
        setMinutesCalls += minutes
        state.value = state.value.copy(minutes = minutes)
    }

    override fun start(minutes: Int) {
        startedMinutes += minutes
        state.value = state.value.copy(remainingMinutes = minutes)
    }

    override fun stop() {
        stopCalls++
        state.value = state.value.copy(remainingMinutes = 0)
    }
}