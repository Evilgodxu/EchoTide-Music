package com.yichao.evilgodxu.feature.settings.level.typography

import android.app.Application
import com.yichao.evilgodxu.core.data.settings.LandscapeLyricLayoutParams
import com.yichao.evilgodxu.core.data.settings.LyricContentMode
import com.yichao.evilgodxu.core.data.settings.LyricLayoutDefaults
import com.yichao.evilgodxu.core.data.settings.LyricLayoutParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** 排版状态容器：仓库回流、即时更新与整份落盘 */
@OptIn(ExperimentalCoroutinesApi::class)
class TypographyViewModelTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(environment: FakeTypographyEnvironment) =
        TypographyViewModel(environment)

    @Test
    fun `初始化从环境回流三份排版状态`() = runTest(dispatcher) {
        val portrait = LyricLayoutDefaults.HOME_PORTRAIT_LAYOUT.copy(fontSizeSp = 22)
        val landscape = LyricLayoutDefaults.LANDSCAPE_LAYOUT.copy(visibleLines = 9)
        val environment = FakeTypographyEnvironment().apply {
            portraitState.value = portrait
            landscapeState.value = landscape
            modeState.value = LyricContentMode.WITH_TRANSLATION
        }

        val viewModel = viewModel(environment)
        advanceUntilIdle()

        assertEquals(portrait, viewModel.uiState.value.homePortrait)
        assertEquals(landscape, viewModel.uiState.value.homeLandscape)
        assertEquals(LyricContentMode.WITH_TRANSLATION, viewModel.uiState.value.contentMode)
    }

    @Test
    fun `调整竖屏字号即时更新并整份落盘`() = runTest(dispatcher) {
        val environment = FakeTypographyEnvironment()
        val viewModel = viewModel(environment)
        advanceUntilIdle()
        val initial = viewModel.uiState.value.homePortrait

        viewModel.adjustHomePortraitFontSize(1)

        assertEquals(initial.fontSizeSp + 1, viewModel.uiState.value.homePortrait.fontSizeSp)
        advanceUntilIdle()
        assertEquals(initial.copy(fontSizeSp = initial.fontSizeSp + 1), environment.savedPortraits.last())
    }

    @Test
    fun `调整竖屏可见行数按预设档位步进`() = runTest(dispatcher) {
        val environment = FakeTypographyEnvironment()
        val viewModel = viewModel(environment)
        advanceUntilIdle()

        viewModel.adjustHomePortraitLines(1)

        assertEquals(9, viewModel.uiState.value.homePortrait.visibleLines)
        advanceUntilIdle()
        assertEquals(9, environment.savedPortraits.last().visibleLines)
    }

    @Test
    fun `选择内容模式即时更新并保存`() = runTest(dispatcher) {
        val environment = FakeTypographyEnvironment()
        val viewModel = viewModel(environment)
        advanceUntilIdle()

        viewModel.selectContentMode(LyricContentMode.ORIGINAL_ONLY)

        assertEquals(LyricContentMode.ORIGINAL_ONLY, viewModel.uiState.value.contentMode)
        advanceUntilIdle()
        assertEquals(listOf(LyricContentMode.ORIGINAL_ONLY), environment.savedModes)
    }

    @Test
    fun `横屏 3D 调整保留其它字段并落盘`() = runTest(dispatcher) {
        val environment = FakeTypographyEnvironment()
        val viewModel = viewModel(environment)
        advanceUntilIdle()
        val initial = viewModel.uiState.value.homeLandscape

        viewModel.adjustLandscape3D(1)

        assertEquals(1.25f, viewModel.uiState.value.homeLandscape.threeDIntensity, 0.0001f)
        advanceUntilIdle()
        assertEquals(initial.copy(threeDIntensity = 1.25f), environment.savedLandscapes.last())
    }

    @Test
    fun `环境状态流变化会回流到页面状态`() = runTest(dispatcher) {
        val environment = FakeTypographyEnvironment()
        val viewModel = viewModel(environment)
        advanceUntilIdle()

        environment.portraitState.value = environment.portraitState.value.copy(fontSizeSp = 21)
        advanceUntilIdle()

        assertEquals(21, viewModel.uiState.value.homePortrait.fontSizeSp)
    }
}

private class FakeTypographyEnvironment : TypographyEnvironment {
    val portraitState = MutableStateFlow(LyricLayoutDefaults.HOME_PORTRAIT_LAYOUT)
    val landscapeState = MutableStateFlow(LyricLayoutDefaults.LANDSCAPE_LAYOUT)
    val modeState = MutableStateFlow(LyricLayoutDefaults.CONTENT_MODE)
    val savedPortraits = mutableListOf<LyricLayoutParams>()
    val savedLandscapes = mutableListOf<LandscapeLyricLayoutParams>()
    val savedModes = mutableListOf<LyricContentMode>()

    override fun homePortraitLayout(): Flow<LyricLayoutParams> = portraitState

    override fun landscapeLayout(): Flow<LandscapeLyricLayoutParams> = landscapeState

    override fun contentMode(): Flow<LyricContentMode> = modeState

    override suspend fun saveContentMode(mode: LyricContentMode) {
        savedModes += mode
        modeState.value = mode
    }

    override suspend fun saveHomePortrait(layout: LyricLayoutParams) {
        savedPortraits += layout
        portraitState.value = layout
    }

    override suspend fun saveLandscape(layout: LandscapeLyricLayoutParams) {
        savedLandscapes += layout
        landscapeState.value = layout
    }
}