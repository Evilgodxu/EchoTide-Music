package com.yichao.evilgodxu.screens.home.component.progress

import com.yichao.evilgodxu.data.music.playback.AudioOutputDevice
import com.yichao.evilgodxu.data.music.playback.AudioSignalPathFormat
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

/** 进度区状态持有者：快照桥接、拖动跳转换算与无损升级请求 */
@OptIn(ExperimentalCoroutinesApi::class)
class ProgressViewModelTest {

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
    fun `初始状态取源当前快照`() = runTest(dispatcher) {
        val source = FakeProgressSource()
        val viewModel = ProgressViewModel(source)
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals(TRACK_ID, state.displayTrackId)
        assertEquals(200_000L, state.durationMs)
        assertEquals(50_000L, state.positionMs)
        assertEquals(190_000L, state.seekableDurationMs)
        assertEquals("audio/flac", state.format?.format)
        assertEquals(AudioOutputDevice.Bluetooth, state.outputDevice)
        assertTrue(state.isMixing)
        assertFalse(state.losslessUpgradeRequested)
    }

    @Test
    fun `源快照变化后界面状态同步更新`() = runTest(dispatcher) {
        val source = FakeProgressSource()
        val viewModel = ProgressViewModel(source)
        runCurrent()

        source.replace(source.state.value.copy(positionMs = 61_000L, isMixing = false))
        runCurrent()

        assertEquals(61_000L, viewModel.uiState.value.positionMs)
        assertFalse(viewModel.uiState.value.isMixing)
    }

    @Test
    fun `点击可升级的格式条发出一次性请求，处理后复位`() = runTest(dispatcher) {
        val source = FakeProgressSource()
        val viewModel = ProgressViewModel(source)
        runCurrent()

        viewModel.onFormatClick()
        runCurrent()
        assertTrue(viewModel.uiState.value.losslessUpgradeRequested)

        viewModel.onLosslessUpgradeHandled()
        runCurrent()
        assertFalse(viewModel.uiState.value.losslessUpgradeRequested)
    }

    @Test
    fun `曲目不可升级时点击格式条不发出请求`() = runTest(dispatcher) {
        val source = FakeProgressSource().apply {
            replace(state.value.copy(canUpgradeLossless = false))
        }
        val viewModel = ProgressViewModel(source)
        runCurrent()

        viewModel.onFormatClick()
        runCurrent()

        assertFalse(viewModel.uiState.value.losslessUpgradeRequested)
    }

    @Test
    fun `松手按比例换算为目标位置并跳转`() = runTest(dispatcher) {
        val source = FakeProgressSource()
        val viewModel = ProgressViewModel(source)

        viewModel.onSeek(0.5f)

        assertEquals(listOf(95_000L), source.seeks)
    }

    @Test
    fun `比例越界时钳制在总时长范围内`() = runTest(dispatcher) {
        val source = FakeProgressSource()
        val viewModel = ProgressViewModel(source)

        viewModel.onSeek(-0.3f)
        viewModel.onSeek(1.4f)

        assertEquals(listOf(0L, 190_000L), source.seeks)
    }

    @Test
    fun `播放器总时长未知时不跳转`() = runTest(dispatcher) {
        val source = FakeProgressSource().apply {
            replace(state.value.copy(seekableDurationMs = 0L))
        }
        val viewModel = ProgressViewModel(source)

        viewModel.onSeek(0.5f)

        assertTrue(source.seeks.isEmpty())
    }

    private companion object {
        const val TRACK_ID = 1L
    }
}

private class FakeProgressSource : ProgressSource {
    val state = MutableStateFlow(
        ProgressUiState(
            displayTrackId = 1L,
            durationMs = 200_000L,
            positionMs = 50_000L,
            seekableDurationMs = 190_000L,
            format = AudioSignalPathFormat(
                format = "audio/flac",
                sampleRate = 44_100,
                outputRate = 48_000,
                bitDepth = 16,
                channels = 2,
                bitrate = 900,
            ),
            outputDevice = AudioOutputDevice.Bluetooth,
            isMixing = true,
            canUpgradeLossless = true,
        )
    )
    val seeks = mutableListOf<Long>()

    fun replace(value: ProgressUiState) {
        state.value = value
    }

    override fun snapshot(): ProgressUiState = state.value

    override fun observe(): Flow<ProgressUiState> = state

    override fun seekTo(positionMs: Long) {
        seeks += positionMs
    }
}