package com.yichao.evilgodxu.screens.spectrum

import android.app.Application
import com.yichao.evilgodxu.data.music.analysis.Spectrogram
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.playback.AudioSignalPathFormat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 频谱页状态流转：不可分析分流、并行读取与进度回流 */
@OptIn(ExperimentalCoroutinesApi::class)
class SpectrumViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun localTrack() = MusicTrack(
        id = 1L,
        path = "/music/a.flac",
        audioUri = "file:///music/a.flac",
        title = "曲目",
        artist = "歌手",
        duration = 1_000L,
        albumId = 0L,
    )

    @Test
    fun `目标曲目缺失时直接结束加载态`() = runTest(dispatcher) {
        val environment = FakeSpectrumEnvironment()
        val viewModel = SpectrumViewModel(Application(), targetTrack = null, environment = environment)

        assertFalse(viewModel.uiState.value.analyzing)
        assertEquals("", viewModel.uiState.value.title)
        assertEquals(0, environment.infoCalls)
        assertEquals(0, environment.decodeCalls)
    }

    @Test
    fun `在线流不可分析且不触发读取与解码`() = runTest(dispatcher) {
        val online = localTrack().copy(path = "", audioUri = "https://example.com/a.flac", isOnlinePlay = true)
        val environment = FakeSpectrumEnvironment()
        val viewModel = SpectrumViewModel(Application(), targetTrack = online, environment = environment)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.analyzing)
        assertEquals("", viewModel.uiState.value.title)
        assertEquals(0, environment.infoCalls)
        assertEquals(0, environment.decodeCalls)
    }

    @Test
    fun `本地曲目并行读取信息与解码并回填结果`() = runTest(dispatcher) {
        val format = AudioSignalPathFormat(
            format = "FLAC",
            sampleRate = 48_000,
            outputRate = 48_000,
            bitDepth = 24,
            channels = 2,
            bitrate = 1_500,
        )
        val spectrogram = Spectrogram(ByteArray(4), columns = 2, rows = 2, sampleRate = 48_000)
        val environment = FakeSpectrumEnvironment().apply {
            info = SpectrumTrackInfo(signalFormat = format, sizeBytes = 12_345L)
            this.spectrogram = spectrogram
        }
        val viewModel = SpectrumViewModel(Application(), targetTrack = localTrack(), environment = environment)

        assertEquals("曲目", viewModel.uiState.value.title)
        assertEquals("歌手", viewModel.uiState.value.artist)
        assertEquals(1_000L, viewModel.uiState.value.durationMs)
        assertTrue(viewModel.uiState.value.analyzing)

        advanceUntilIdle()

        assertEquals(format, viewModel.uiState.value.signalFormat)
        assertEquals(12_345L, viewModel.uiState.value.sizeBytes)
        assertEquals(spectrogram, viewModel.uiState.value.spectrogram)
        assertEquals(0.4f, viewModel.uiState.value.progress, 0.0001f)
        assertFalse(viewModel.uiState.value.analyzing)
        assertEquals(1, environment.infoCalls)
        assertEquals(1, environment.decodeCalls)
    }

    @Test
    fun `解码进度先回流且结果为空时结束加载态`() = runTest(dispatcher) {
        val decodeSignal = CompletableDeferred<Spectrogram?>()
        val environment = FakeSpectrumEnvironment().apply { decodeGate = decodeSignal }
        val viewModel = SpectrumViewModel(Application(), targetTrack = localTrack(), environment = environment)

        runCurrent()
        assertTrue(viewModel.uiState.value.analyzing)
        assertEquals(0.4f, viewModel.uiState.value.progress, 0.0001f)

        decodeSignal.complete(null)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.analyzing)
        assertNull(viewModel.uiState.value.spectrogram)
    }

    @Test
    fun `信息读取晚到仍回填格式与体积`() = runTest(dispatcher) {
        val infoSignal = CompletableDeferred<SpectrumTrackInfo>()
        val environment = FakeSpectrumEnvironment().apply { infoGate = infoSignal }
        val viewModel = SpectrumViewModel(Application(), targetTrack = localTrack(), environment = environment)

        runCurrent()
        assertNull(viewModel.uiState.value.signalFormat)

        val format = AudioSignalPathFormat("FLAC", 44_100, 44_100, 16, 2, 900)
        infoSignal.complete(SpectrumTrackInfo(signalFormat = format, sizeBytes = 9_999L))
        advanceUntilIdle()

        assertEquals(format, viewModel.uiState.value.signalFormat)
        assertEquals(9_999L, viewModel.uiState.value.sizeBytes)
    }
}

private class FakeSpectrumEnvironment : SpectrumEnvironment {
    var info = SpectrumTrackInfo()
    var spectrogram: Spectrogram? = null
    var infoGate: CompletableDeferred<SpectrumTrackInfo>? = null
    var decodeGate: CompletableDeferred<Spectrogram?>? = null
    var infoCalls = 0
    var decodeCalls = 0

    override suspend fun readTrackInfo(track: MusicTrack): SpectrumTrackInfo {
        infoCalls++
        return infoGate?.await() ?: info
    }

    override suspend fun decode(track: MusicTrack, onProgress: (Float) -> Unit): Spectrogram? {
        decodeCalls++
        onProgress(0.4f)
        return decodeGate?.await() ?: spectrogram
    }
}
