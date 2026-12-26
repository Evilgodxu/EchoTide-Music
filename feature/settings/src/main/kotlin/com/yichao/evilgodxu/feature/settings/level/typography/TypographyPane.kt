package com.yichao.evilgodxu.feature.settings.level.typography

import android.app.Application
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.yichao.evilgodxu.core.data.settings.LyricAlignment
import com.yichao.evilgodxu.core.data.settings.LyricContentMode
import com.yichao.evilgodxu.core.data.settings.LyricLayoutDefaults
import com.yichao.evilgodxu.core.ui.AppIcons
import com.yichao.evilgodxu.core.ui.GroupCard
import com.yichao.evilgodxu.core.ui.theme.EchoTideTheme
import com.yichao.evilgodxu.feature.settings.R
import com.yichao.evilgodxu.feature.settings.component.SettingsScrollColumn
import kotlin.math.roundToInt

/** 排版层级：自持 ViewModel，返回仍保留 */
@Composable
internal fun TypographyPane(innerPadding: PaddingValues) {
    val application = LocalContext.current.applicationContext as Application
    val viewModel: TypographyViewModel = viewModel(
        factory = viewModelFactory {
            initializer { TypographyViewModel(environment = AndroidTypographyEnvironment(application)) }
        },
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    TypographyGroups(
        uiState = uiState,
        innerPadding = innerPadding,
        onHomePortraitFontSizeChange = viewModel::adjustHomePortraitFontSize,
        onHomePortraitLinesChange = viewModel::adjustHomePortraitLines,
        onHomePortraitLineSpacingChange = viewModel::adjustHomePortraitLineSpacing,
        onHomePortraitAlignmentChange = viewModel::selectHomePortraitAlignment,
        onHomePortraitFadeChange = viewModel::adjustHomePortraitFade,
        onHomePortraitFadeInsetChange = viewModel::adjustHomePortraitFadeInset,
        onLandscapeFontSizeChange = viewModel::adjustLandscapeFontSize,
        onLandscapeLinesChange = viewModel::adjustLandscapeLines,
        onLandscapeLineSpacingChange = viewModel::adjustLandscapeLineSpacing,
        onLandscape3DChange = viewModel::adjustLandscape3D,
        onLandscapeFadeChange = viewModel::adjustLandscapeFade,
        onLandscapeFadeInsetChange = viewModel::adjustLandscapeFadeInset,
        onContentModeChange = viewModel::selectContentMode,
    )
}

// 两场景独立调节；竖屏含对齐，横屏含 3D
@Composable
internal fun TypographyGroups(
    uiState: TypographyUiState,
    // 内边距透传，避让标题栏
    innerPadding: PaddingValues,
    onHomePortraitFontSizeChange: (Int) -> Unit,
    onHomePortraitLinesChange: (Int) -> Unit,
    onHomePortraitLineSpacingChange: (Int) -> Unit,
    onHomePortraitAlignmentChange: (LyricAlignment) -> Unit,
    onHomePortraitFadeChange: (Int) -> Unit,
    onHomePortraitFadeInsetChange: (Int) -> Unit,
    onLandscapeFontSizeChange: (Int) -> Unit,
    onLandscapeLinesChange: (Int) -> Unit,
    onLandscapeLineSpacingChange: (Int) -> Unit,
    onLandscape3DChange: (Int) -> Unit,
    onLandscapeFadeChange: (Int) -> Unit,
    onLandscapeFadeInsetChange: (Int) -> Unit,
    onContentModeChange: (LyricContentMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsScrollColumn(innerPadding = innerPadding, modifier = modifier) {
        // 显示内容两场景共用，避免重复调节
        GroupCard(title = stringResource(R.string.typography_section_content)) {
            ContentModeRow(
                title = stringResource(R.string.typography_content_mode),
                selected = uiState.contentMode,
                onSelect = onContentModeChange,
            )
        }
        // 首页竖屏：独立调节
        GroupCard(title = stringResource(R.string.typography_section_home_portrait)) {
            StepperRow(
                title = stringResource(R.string.typography_font_size),
                valueText = "${uiState.homePortrait.fontSizeSp} sp",
                decreaseEnabled = uiState.homePortrait.fontSizeSp > LyricLayoutDefaults.FONT_SIZE_MIN_SP,
                increaseEnabled = uiState.homePortrait.fontSizeSp < LyricLayoutDefaults.FONT_SIZE_MAX_SP,
                onDecrease = { onHomePortraitFontSizeChange(-1) },
                onIncrease = { onHomePortraitFontSizeChange(1) },
            )
            StepperRow(
                title = stringResource(R.string.typography_visible_lines),
                valueText = "${uiState.homePortrait.visibleLines}",
                decreaseEnabled = presetCanDecrease(
                    LyricLayoutDefaults.HOME_PORTRAIT_LINE_PRESETS, uiState.homePortrait.visibleLines,
                ),
                increaseEnabled = presetCanIncrease(
                    LyricLayoutDefaults.HOME_PORTRAIT_LINE_PRESETS, uiState.homePortrait.visibleLines,
                ),
                onDecrease = { onHomePortraitLinesChange(-1) },
                onIncrease = { onHomePortraitLinesChange(1) },
            )
            StepperRow(
                title = stringResource(R.string.typography_line_spacing),
                valueText = "${uiState.homePortrait.lineSpacingDp} dp",
                decreaseEnabled = uiState.homePortrait.lineSpacingDp > LyricLayoutDefaults.LINE_SPACING_MIN_DP,
                increaseEnabled = uiState.homePortrait.lineSpacingDp < LyricLayoutDefaults.LINE_SPACING_MAX_DP,
                onDecrease = { onHomePortraitLineSpacingChange(-1) },
                onIncrease = { onHomePortraitLineSpacingChange(1) },
            )
            AlignmentRow(
                title = stringResource(R.string.typography_alignment),
                selected = uiState.homePortrait.alignment,
                onSelect = onHomePortraitAlignmentChange,
            )
            // 渐隐与留白以半行为档，留白自内缘起算
            FadeRows(
                fadeLines = uiState.homePortrait.fadeLines,
                fadeInsetLines = uiState.homePortrait.fadeInsetLines,
                onFadeChange = onHomePortraitFadeChange,
                onFadeInsetChange = onHomePortraitFadeInsetChange,
            )
        }
        // 首页横屏：独立调节，含 3D 强度
        GroupCard(title = stringResource(R.string.typography_section_home_landscape)) {
            StepperRow(
                title = stringResource(R.string.typography_font_size),
                valueText = "${uiState.homeLandscape.fontSizeSp} sp",
                decreaseEnabled = uiState.homeLandscape.fontSizeSp > LyricLayoutDefaults.FONT_SIZE_MIN_SP,
                increaseEnabled = uiState.homeLandscape.fontSizeSp < LyricLayoutDefaults.FONT_SIZE_MAX_SP,
                onDecrease = { onLandscapeFontSizeChange(-1) },
                onIncrease = { onLandscapeFontSizeChange(1) },
            )
            StepperRow(
                title = stringResource(R.string.typography_visible_lines),
                valueText = "${uiState.homeLandscape.visibleLines}",
                decreaseEnabled = presetCanDecrease(
                    LyricLayoutDefaults.LANDSCAPE_LINE_PRESETS, uiState.homeLandscape.visibleLines,
                ),
                increaseEnabled = presetCanIncrease(
                    LyricLayoutDefaults.LANDSCAPE_LINE_PRESETS, uiState.homeLandscape.visibleLines,
                ),
                onDecrease = { onLandscapeLinesChange(-1) },
                onIncrease = { onLandscapeLinesChange(1) },
            )
            StepperRow(
                title = stringResource(R.string.typography_line_spacing),
                valueText = "${uiState.homeLandscape.lineSpacingDp} dp",
                decreaseEnabled = uiState.homeLandscape.lineSpacingDp > LyricLayoutDefaults.LINE_SPACING_MIN_DP,
                increaseEnabled = uiState.homeLandscape.lineSpacingDp < LyricLayoutDefaults.LINE_SPACING_MAX_DP,
                onDecrease = { onLandscapeLineSpacingChange(-1) },
                onIncrease = { onLandscapeLineSpacingChange(1) },
            )
            StepperRow(
                title = stringResource(R.string.typography_3d_intensity),
                valueText = "${(uiState.homeLandscape.threeDIntensity * 100).roundToInt()}%",
                decreaseEnabled = uiState.homeLandscape.threeDIntensity > LyricLayoutDefaults.THREE_D_MIN,
                increaseEnabled = uiState.homeLandscape.threeDIntensity < LyricLayoutDefaults.THREE_D_MAX,
                onDecrease = { onLandscape3DChange(-1) },
                onIncrease = { onLandscape3DChange(1) },
            )
            FadeRows(
                fadeLines = uiState.homeLandscape.fadeLines,
                fadeInsetLines = uiState.homeLandscape.fadeInsetLines,
                onFadeChange = onLandscapeFadeChange,
                onFadeInsetChange = onLandscapeFadeInsetChange,
            )
        }
    }
}

// 行数是否可在预设列表中继续减小/增大
private fun presetCanDecrease(presets: List<Int>, current: Int): Boolean =
    presets.indexOf(current) > 0

private fun presetCanIncrease(presets: List<Int>, current: Int): Boolean {
    val index = presets.indexOf(current)
    return index >= 0 && index < presets.lastIndex
}

// 调节行：标题 + 减号 / 数值 / 加号
@Composable
private fun StepperRow(
    title: String,
    valueText: String,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    decreaseEnabled: Boolean = true,
    increaseEnabled: Boolean = true,
    // 数值用加减号，选项用箭头
    decreaseIcon: ImageVector = AppIcons.Remove,
    increaseIcon: ImageVector = AppIcons.Add,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            fontSize = 16.sp,
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
        IconButton(
            onClick = onDecrease,
            enabled = decreaseEnabled,
            modifier = Modifier.size(34.dp),
        ) {
            Icon(
                imageVector = decreaseIcon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
        }
        Text(
            text = valueText,
            fontSize = 15.sp,
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier.widthIn(min = 156.dp),
        )
        IconButton(
            onClick = onIncrease,
            enabled = increaseEnabled,
            modifier = Modifier.size(34.dp),
        ) {
            Icon(
                imageVector = increaseIcon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

// 对齐：START ↔ CENTER，边界箭头置灰
@Composable
private fun AlignmentRow(
    title: String,
    selected: LyricAlignment,
    onSelect: (LyricAlignment) -> Unit,
) {
    StepperRow(
        title = title,
        valueText = stringResource(selected.labelRes()),
        decreaseEnabled = selected != LyricAlignment.START,
        increaseEnabled = selected != LyricAlignment.CENTER,
        decreaseIcon = AppIcons.ArrowBack,
        increaseIcon = AppIcons.ArrowForward,
        onDecrease = { onSelect(LyricAlignment.START) },
        onIncrease = { onSelect(LyricAlignment.CENTER) },
    )
}

private fun LyricAlignment.labelRes(): Int = when (this) {
    LyricAlignment.START -> R.string.typography_align_start
    LyricAlignment.CENTER -> R.string.typography_align_center
}

// 显示内容：按固定顺序切换，首尾箭头置灰
@Composable
private fun ContentModeRow(
    title: String,
    selected: LyricContentMode,
    onSelect: (LyricContentMode) -> Unit,
) {
    val options = LyricContentMode.entries
    val index = options.indexOf(selected).coerceAtLeast(0)
    StepperRow(
        title = title,
        valueText = stringResource(selected.labelRes()),
        decreaseEnabled = index > 0,
        increaseEnabled = index < options.lastIndex,
        decreaseIcon = AppIcons.ArrowBack,
        increaseIcon = AppIcons.ArrowForward,
        onDecrease = { onSelect(options[index - 1]) },
        onIncrease = { onSelect(options[index + 1]) },
    )
}

private fun LyricContentMode.labelRes(): Int = when (this) {
    LyricContentMode.ORIGINAL_ONLY -> R.string.typography_content_original
    LyricContentMode.WITH_TRANSLATION -> R.string.typography_content_translation
    LyricContentMode.WITH_READING -> R.string.typography_content_reading
    LyricContentMode.ALL -> R.string.typography_content_all
}

// 渐隐与留白两行共用组装
@Composable
private fun FadeRows(
    fadeLines: Float,
    fadeInsetLines: Float,
    onFadeChange: (Int) -> Unit,
    onFadeInsetChange: (Int) -> Unit,
) {
    StepperRow(
        title = stringResource(R.string.typography_fade),
        valueText = stringResource(R.string.typography_line_value, halfLinesText(fadeLines)),
        decreaseEnabled = fadeLines > LyricLayoutDefaults.FADE_LINES_MIN,
        increaseEnabled = fadeLines < LyricLayoutDefaults.FADE_LINES_MAX,
        onDecrease = { onFadeChange(-1) },
        onIncrease = { onFadeChange(1) },
    )
    StepperRow(
        title = stringResource(R.string.typography_fade_inset),
        valueText = stringResource(R.string.typography_line_value, halfLinesText(fadeInsetLines)),
        decreaseEnabled = fadeInsetLines > LyricLayoutDefaults.FADE_INSET_LINES_MIN,
        increaseEnabled = fadeInsetLines < LyricLayoutDefaults.FADE_INSET_LINES_MAX,
        onDecrease = { onFadeInsetChange(-1) },
        onIncrease = { onFadeInsetChange(1) },
    )
}

// 整档不带小数位，半档保留一位
private fun halfLinesText(value: Float): String =
    if (value % 1f == 0f) value.toInt().toString() else value.toString()

@Preview(name = "歌词排版 · 窄窗", widthDp = 412, heightDp = 860, showBackground = true)
@Composable
private fun TypographyGroupsPreview() {
    EchoTideTheme {
        TypographyGroups(
            uiState = TypographyUiState(),
            innerPadding = PaddingValues(0.dp),
            onHomePortraitFontSizeChange = {},
            onHomePortraitLinesChange = {},
            onHomePortraitLineSpacingChange = {},
            onHomePortraitAlignmentChange = {},
            onHomePortraitFadeChange = {},
            onHomePortraitFadeInsetChange = {},
            onLandscapeFontSizeChange = {},
            onLandscapeLinesChange = {},
            onLandscapeLineSpacingChange = {},
            onLandscape3DChange = {},
            onLandscapeFadeChange = {},
            onLandscapeFadeInsetChange = {},
            onContentModeChange = {},
        )
    }
}
