package com.yichao.evilgodxu.screens.settings.level.typography

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.data.settings.homePortraitLyricLayoutFlow
import com.yichao.evilgodxu.data.settings.landscapeLyricLayoutFlow
import com.yichao.evilgodxu.data.settings.LandscapeLyricLayoutParams
import com.yichao.evilgodxu.data.settings.LyricAlignment
import com.yichao.evilgodxu.data.settings.LyricContentMode
import com.yichao.evilgodxu.data.settings.LyricLayoutDefaults
import com.yichao.evilgodxu.data.settings.LyricLayoutParams
import com.yichao.evilgodxu.data.settings.lyricContentModeFlow
import com.yichao.evilgodxu.data.settings.saveHomePortraitLyricLayout
import com.yichao.evilgodxu.data.settings.saveLandscapeLyricLayout
import com.yichao.evilgodxu.data.settings.saveLyricContentMode
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** 排版页平台能力出口：读写都经 DataStore 仓库，ViewModel 不持 Context */
internal interface TypographyEnvironment {
    fun homePortraitLayout(): Flow<LyricLayoutParams>

    fun landscapeLayout(): Flow<LandscapeLyricLayoutParams>

    fun contentMode(): Flow<LyricContentMode>

    suspend fun saveContentMode(mode: LyricContentMode)

    suspend fun saveHomePortrait(layout: LyricLayoutParams)

    suspend fun saveLandscape(layout: LandscapeLyricLayoutParams)
}

internal class AndroidTypographyEnvironment(private val context: Context) : TypographyEnvironment {
    override fun homePortraitLayout(): Flow<LyricLayoutParams> = context.homePortraitLyricLayoutFlow()

    override fun landscapeLayout(): Flow<LandscapeLyricLayoutParams> = context.landscapeLyricLayoutFlow()

    override fun contentMode(): Flow<LyricContentMode> = context.lyricContentModeFlow()

    override suspend fun saveContentMode(mode: LyricContentMode) {
        context.saveLyricContentMode(mode)
    }

    override suspend fun saveHomePortrait(layout: LyricLayoutParams) {
        context.saveHomePortraitLyricLayout(
            fontSizeSp = layout.fontSizeSp,
            visibleLines = layout.visibleLines,
            lineSpacingDp = layout.lineSpacingDp,
            alignment = layout.alignment,
            fadeLines = layout.fadeLines,
            fadeInsetLines = layout.fadeInsetLines,
        )
    }

    override suspend fun saveLandscape(layout: LandscapeLyricLayoutParams) {
        context.saveLandscapeLyricLayout(
            fontSizeSp = layout.fontSizeSp,
            visibleLines = layout.visibleLines,
            lineSpacingDp = layout.lineSpacingDp,
            threeDIntensity = layout.threeDIntensity,
            fadeLines = layout.fadeLines,
            fadeInsetLines = layout.fadeInsetLines,
        )
    }
}

// 排版 ViewModel：状态即时更新，落盘经环境提交
class TypographyViewModel internal constructor(
    application: Application,
    private val environment: TypographyEnvironment,
) : AndroidViewModel(application) {

    constructor(application: Application) : this(application, AndroidTypographyEnvironment(application))

    private val _uiState = MutableStateFlow(TypographyUiState())
    val uiState: StateFlow<TypographyUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            environment.homePortraitLayout().collect { layout ->
                _uiState.update { it.copy(homePortrait = layout) }
            }
        }
        viewModelScope.launch {
            environment.landscapeLayout().collect { layout ->
                _uiState.update { it.copy(homeLandscape = layout) }
            }
        }
        viewModelScope.launch {
            environment.contentMode().collect { mode ->
                _uiState.update { it.copy(contentMode = mode) }
            }
        }
    }

    fun selectContentMode(mode: LyricContentMode) {
        _uiState.update { it.copy(contentMode = mode) }
        viewModelScope.launch {
            environment.saveContentMode(mode)
        }
    }

    fun adjustHomePortraitFontSize(delta: Int) {
        val current = _uiState.value.homePortrait
        applyHomePortrait(current.copy(fontSizeSp = adjustLyricFontSize(current.fontSizeSp, delta)))
    }

    fun adjustHomePortraitLines(delta: Int) {
        val current = _uiState.value.homePortrait
        applyHomePortrait(
            current.copy(
                visibleLines = adjustLyricLines(
                    LyricLayoutDefaults.HOME_PORTRAIT_LINE_PRESETS, current.visibleLines, delta,
                ),
            ),
        )
    }

    fun adjustHomePortraitLineSpacing(delta: Int) {
        val current = _uiState.value.homePortrait
        applyHomePortrait(current.copy(lineSpacingDp = adjustLyricLineSpacing(current.lineSpacingDp, delta)))
    }

    fun selectHomePortraitAlignment(alignment: LyricAlignment) {
        applyHomePortrait(_uiState.value.homePortrait.copy(alignment = alignment))
    }

    fun adjustHomePortraitFade(delta: Int) {
        val current = _uiState.value.homePortrait
        applyHomePortrait(
            current.copy(
                fadeLines = stepHalfLines(
                    current.fadeLines, delta,
                    LyricLayoutDefaults.FADE_LINES_MIN, LyricLayoutDefaults.FADE_LINES_MAX,
                ),
            ),
        )
    }

    fun adjustHomePortraitFadeInset(delta: Int) {
        val current = _uiState.value.homePortrait
        applyHomePortrait(
            current.copy(
                fadeInsetLines = stepHalfLines(
                    current.fadeInsetLines, delta,
                    LyricLayoutDefaults.FADE_INSET_LINES_MIN, LyricLayoutDefaults.FADE_INSET_LINES_MAX,
                ),
            ),
        )
    }

    fun adjustLandscapeFontSize(delta: Int) {
        val current = _uiState.value.homeLandscape
        applyLandscape(current.copy(fontSizeSp = adjustLyricFontSize(current.fontSizeSp, delta)))
    }

    fun adjustLandscapeLines(delta: Int) {
        val current = _uiState.value.homeLandscape
        applyLandscape(
            current.copy(
                visibleLines = adjustLyricLines(
                    LyricLayoutDefaults.LANDSCAPE_LINE_PRESETS, current.visibleLines, delta,
                ),
            ),
        )
    }

    fun adjustLandscapeLineSpacing(delta: Int) {
        val current = _uiState.value.homeLandscape
        applyLandscape(current.copy(lineSpacingDp = adjustLyricLineSpacing(current.lineSpacingDp, delta)))
    }

    fun adjustLandscape3D(delta: Int) {
        val current = _uiState.value.homeLandscape
        applyLandscape(current.copy(threeDIntensity = adjustLyricThreeD(current.threeDIntensity, delta)))
    }

    fun adjustLandscapeFade(delta: Int) {
        val current = _uiState.value.homeLandscape
        applyLandscape(
            current.copy(
                fadeLines = stepHalfLines(
                    current.fadeLines, delta,
                    LyricLayoutDefaults.FADE_LINES_MIN, LyricLayoutDefaults.FADE_LINES_MAX,
                ),
            ),
        )
    }

    fun adjustLandscapeFadeInset(delta: Int) {
        val current = _uiState.value.homeLandscape
        applyLandscape(
            current.copy(
                fadeInsetLines = stepHalfLines(
                    current.fadeInsetLines, delta,
                    LyricLayoutDefaults.FADE_INSET_LINES_MIN, LyricLayoutDefaults.FADE_INSET_LINES_MAX,
                ),
            ),
        )
    }

    // 竖屏整份提交，避免字段取错
    private fun applyHomePortrait(layout: LyricLayoutParams) {
        _uiState.update { it.copy(homePortrait = layout) }
        viewModelScope.launch {
            environment.saveHomePortrait(layout)
        }
    }

    // 横屏整份提交
    private fun applyLandscape(layout: LandscapeLyricLayoutParams) {
        _uiState.update { it.copy(homeLandscape = layout) }
        viewModelScope.launch {
            environment.saveLandscape(layout)
        }
    }
}

// 字号步进并夹到可调范围
internal fun adjustLyricFontSize(current: Int, delta: Int): Int =
    (current + delta).coerceIn(LyricLayoutDefaults.FONT_SIZE_MIN_SP, LyricLayoutDefaults.FONT_SIZE_MAX_SP)

// 可见行数只在预设档位间移动，非预设值保持不动
internal fun adjustLyricLines(presets: List<Int>, current: Int, delta: Int): Int {
    val index = presets.indexOf(current)
    if (index < 0) return current
    return presets[(index + delta).coerceIn(0, presets.lastIndex)]
}

// 行距按固定步长加减并夹到范围
internal fun adjustLyricLineSpacing(current: Int, delta: Int): Int =
    (current + delta * LyricLayoutDefaults.LINE_SPACING_STEP_DP).coerceIn(
        LyricLayoutDefaults.LINE_SPACING_MIN_DP,
        LyricLayoutDefaults.LINE_SPACING_MAX_DP,
    )

// 3D 强度按档位折算后加减，避免浮点漂移
internal fun adjustLyricThreeD(current: Float, delta: Int): Float {
    val steps = ((LyricLayoutDefaults.THREE_D_MAX - LyricLayoutDefaults.THREE_D_MIN) /
        LyricLayoutDefaults.THREE_D_STEP).toInt()
    val currentStep = ((current - LyricLayoutDefaults.THREE_D_MIN) /
        LyricLayoutDefaults.THREE_D_STEP).roundToInt()
    return LyricLayoutDefaults.THREE_D_MIN +
        (currentStep + delta).coerceIn(0, steps) * LyricLayoutDefaults.THREE_D_STEP
}

// 渐隐按半行档位折算再加减，夹到区间
internal fun stepHalfLines(current: Float, delta: Int, min: Float, max: Float): Float {
    val step = LyricLayoutDefaults.FADE_STEP_LINES
    return (((current / step).roundToInt() + delta) * step).coerceIn(min, max)
}