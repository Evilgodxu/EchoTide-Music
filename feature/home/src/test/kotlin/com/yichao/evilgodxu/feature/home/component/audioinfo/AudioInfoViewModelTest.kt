package com.yichao.evilgodxu.feature.home.component.audioinfo

import com.yichao.evilgodxu.feature.home.component.player.LevelScale
import com.yichao.evilgodxu.feature.home.component.player.VolumeScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 播放面板状态持有者：链路读数同步与音量刻度读写 */
@OptIn(ExperimentalCoroutinesApi::class)
class AudioInfoViewModelTest {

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
    fun `初始界面状态带创建时读到的刻度`() = runTest(dispatcher) {
        val source = FakeAudioInfoSource()
        val viewModel = AudioInfoViewModel(source)
        runCurrent()

        assertEquals(1, source.readCount)
        assertEquals(4, viewModel.uiState.value.volumeScale?.level)
    }

    @Test
    fun `打开面板后重读音量刻度`() = runTest(dispatcher) {
        val source = FakeAudioInfoSource()
        val viewModel = AudioInfoViewModel(source)
        runCurrent()

        source.scale = LevelScale(level = 10, min = 0, max = 15)
        viewModel.onPanelVisibleChanged(true)
        runCurrent()

        assertEquals(2, source.readCount)
        assertEquals(10, viewModel.uiState.value.volumeScale?.level)
    }

    @Test
    fun `面板可见时外部音量变化实时刷新刻度`() = runTest(dispatcher) {
        val source = FakeAudioInfoSource()
        val viewModel = AudioInfoViewModel(source)
        runCurrent()
        viewModel.onPanelVisibleChanged(true)
        runCurrent()
        val readsBeforeChange = source.readCount

        source.scale = LevelScale(level = 8, min = 0, max = 15)
        source.emitVolumeChange()
        runCurrent()

        assertEquals(readsBeforeChange + 1, source.readCount)
        assertEquals(8, viewModel.uiState.value.volumeScale?.level)
    }

    @Test
    fun `面板隐藏后不再响应外部音量变化`() = runTest(dispatcher) {
        val source = FakeAudioInfoSource()
        val viewModel = AudioInfoViewModel(source)
        runCurrent()
        viewModel.onPanelVisibleChanged(true)
        runCurrent()
        viewModel.onPanelVisibleChanged(false)
        runCurrent()

        source.scale = LevelScale(level = 2, min = 0, max = 15)
        source.emitVolumeChange()
        runCurrent()

        assertEquals(4, viewModel.uiState.value.volumeScale?.level)
    }

    @Test
    fun `拖动到新档位写回源并更新刻度`() = runTest(dispatcher) {
        val source = FakeAudioInfoSource()
        val viewModel = AudioInfoViewModel(source)
        runCurrent()

        viewModel.onVolumeLevelChange(9)
        runCurrent()

        assertEquals(listOf(9), source.writes)
        assertEquals(9, viewModel.uiState.value.volumeScale?.level)
    }

    @Test
    fun `同档位不写回源`() = runTest(dispatcher) {
        val source = FakeAudioInfoSource()
        val viewModel = AudioInfoViewModel(source)
        runCurrent()

        viewModel.onVolumeLevelChange(4)
        runCurrent()

        assertTrue(source.writes.isEmpty())
    }

    @Test
    fun `越界档位钳制到区间`() = runTest(dispatcher) {
        val source = FakeAudioInfoSource()
        val viewModel = AudioInfoViewModel(source)
        runCurrent()

        viewModel.onVolumeLevelChange(99)
        runCurrent()

        assertEquals(listOf(15), source.writes)
        assertEquals(15, viewModel.uiState.value.volumeScale?.level)
    }

    @Test
    fun `源状态变化同步到界面状态且保留音量刻度`() = runTest(dispatcher) {
        val source = FakeAudioInfoSource()
        val viewModel = AudioInfoViewModel(source)
        runCurrent()

        source.replaceState(AudioInfoUiState(decoderName = "FLAC", isPlaying = true))
        runCurrent()

        val state = viewModel.uiState.value
        assertEquals("FLAC", state.decoderName)
        assertTrue(state.isPlaying)
        assertEquals(4, state.volumeScale?.level)
    }
}

private class FakeAudioInfoSource : AudioInfoSource {
    private val _state = MutableStateFlow(AudioInfoUiState())
    private val _volumeChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    var scale: VolumeScale = LevelScale(level = 4, min = 0, max = 15)
    var readCount = 0
    val writes = mutableListOf<Int>()

    override fun snapshot(): AudioInfoUiState = _state.value

    override fun observe(): Flow<AudioInfoUiState> = _state

    override fun observeVolumeChanges(): Flow<Unit> = _volumeChanges

    fun replaceState(state: AudioInfoUiState) {
        _state.value = state
    }

    fun emitVolumeChange() {
        _volumeChanges.tryEmit(Unit)
    }

    override fun readVolumeScale(): VolumeScale {
        readCount++
        return scale
    }

    override fun writeVolumeLevel(step: Int) {
        writes += step
    }
}