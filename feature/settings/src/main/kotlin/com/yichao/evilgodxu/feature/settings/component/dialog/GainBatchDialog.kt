package com.yichao.evilgodxu.feature.settings.component.dialog

import androidx.annotation.StringRes
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.core.model.BatchTaskStage
import com.yichao.evilgodxu.core.model.BatchTaskState
import com.yichao.evilgodxu.core.model.GainBatchState
import com.yichao.evilgodxu.core.ui.AppDialog
import com.yichao.evilgodxu.core.ui.theme.AppAlpha
import com.yichao.evilgodxu.core.ui.theme.AppShape
import com.yichao.evilgodxu.core.ui.theme.AppSpacing
import com.yichao.evilgodxu.core.ui.theme.LocalSuccessColor
import com.yichao.evilgodxu.feature.settings.R

// 进度圈尺寸：与歌词任务进度一致
private val PROGRESS_SIZE = 36.dp
private val PROGRESS_STROKE = 3.dp

/** 批量任务对话框各阶段的文案：任务类型只换这一组资源，交互与布局共用 */
internal data class BatchTaskTexts(
    @StringRes val title: Int,
    @StringRes val confirm: Int,
    @StringRes val empty: Int,
    @StringRes val skipComputed: Int,
    @StringRes val filtering: Int,
    @StringRes val progress: Int,
    @StringRes val done: Int,
    @StringRes val failedHint: Int,
)

internal val GAIN_BATCH_TEXTS = BatchTaskTexts(
    title = R.string.settings_gain_batch_title,
    confirm = R.string.settings_gain_batch_confirm,
    empty = R.string.settings_gain_batch_empty,
    skipComputed = R.string.settings_gain_batch_skip_computed,
    filtering = R.string.settings_gain_batch_filtering,
    progress = R.string.settings_gain_batch_progress,
    done = R.string.settings_gain_batch_done,
    failedHint = R.string.settings_gain_batch_failed_hint,
)

internal val MIX_PROFILE_BATCH_TEXTS = BatchTaskTexts(
    title = R.string.settings_mix_profile_batch_title,
    confirm = R.string.settings_mix_profile_batch_confirm,
    empty = R.string.settings_mix_profile_batch_empty,
    skipComputed = R.string.settings_mix_profile_batch_skip_computed,
    filtering = R.string.settings_mix_profile_batch_filtering,
    progress = R.string.settings_mix_profile_batch_progress,
    done = R.string.settings_mix_profile_batch_done,
    failedHint = R.string.settings_mix_profile_batch_failed_hint,
)

/** 增益重算对话框：沿用通用批量任务对话框 */
@Composable
internal fun GainBatchDialog(
    state: GainBatchState,
    onStart: () -> Unit,
    onToggleSkipComputed: () -> Unit,
    onDismiss: () -> Unit,
) {
    BatchTaskDialog(state, GAIN_BATCH_TEXTS, onStart, onToggleSkipComputed, onDismiss)
}

/**
 * 批量任务对话框：确认 → 处理中 → 完成，三个阶段的卡片与按钮同款。
 * 处理中收起即后台继续，入口行仍显示进度。
 */
@Composable
internal fun BatchTaskDialog(
    state: BatchTaskState,
    texts: BatchTaskTexts,
    onStart: () -> Unit,
    onToggleSkipComputed: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!state.visible) return
    when (state.stage) {
        BatchTaskStage.CONFIRM -> ConfirmContent(state, texts, onStart, onToggleSkipComputed, onDismiss)
        BatchTaskStage.RUNNING -> RunningContent(state, texts, onDismiss)
        BatchTaskStage.FINISHED -> FinishedContent(state, texts, onDismiss)
    }
}

// 开跑前交代范围：整库逐首解码不轻，先给出曲目数
@Composable
private fun ConfirmContent(
    state: BatchTaskState,
    texts: BatchTaskTexts,
    onStart: () -> Unit,
    onToggleSkipComputed: () -> Unit,
    onDismiss: () -> Unit,
) {
    val empty = state.total <= 0
    AppDialog(
        onDismiss = onDismiss,
        title = stringResource(texts.title),
        scrollable = false,
        buttons = {
            DialogButton(
                text = stringResource(R.string.settings_gain_batch_cancel),
                onClick = onDismiss,
            )
            DialogButton(
                text = stringResource(R.string.settings_gain_batch_start),
                primary = true,
                enabled = !empty,
                onClick = onStart,
            )
        },
    ) {
        Text(
            text = if (empty) {
                stringResource(texts.empty)
            } else {
                stringResource(texts.confirm, state.total)
            },
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(AppSpacing.Gap))
        SkipComputedToggle(
            label = stringResource(texts.skipComputed),
            skipComputed = state.skipComputed,
            onToggle = onToggleSkipComputed,
        )
    }
}

// 细轮廓表明当前取舍：浅绿跳过已计算曲目，浅红表示全部重算
@Composable
private fun SkipComputedToggle(label: String, skipComputed: Boolean, onToggle: () -> Unit) {
    val outlineColor = if (skipComputed) {
        LocalSuccessColor.current.copy(alpha = AppAlpha.Secondary)
    } else {
        MaterialTheme.colorScheme.error.copy(alpha = AppAlpha.Secondary)
    }
    Text(
        text = label,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 12.sp,
        modifier = Modifier
            .clip(AppShape.Control)
            .border(1.dp, outlineColor, AppShape.Control)
            .toggleable(value = skipComputed, role = Role.Switch, onValueChange = { onToggle() })
            .padding(horizontal = AppSpacing.RowVertical, vertical = AppSpacing.Gap),
    )
}

// 处理中：进度圈 + 计数 + 当前曲名
@Composable
private fun RunningContent(state: BatchTaskState, texts: BatchTaskTexts, onBackground: () -> Unit) {
    AppDialog(
        onDismiss = onBackground,
        title = stringResource(texts.title),
        scrollable = false,
        buttons = {
            DialogButton(
                text = stringResource(R.string.settings_gain_batch_background),
                onClick = onBackground,
            )
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val fraction = state.fraction
            if (fraction == null) {
                CircularProgressIndicator(
                    modifier = Modifier.size(PROGRESS_SIZE),
                    strokeWidth = PROGRESS_STROKE,
                )
            } else {
                CircularProgressIndicator(
                    progress = { fraction },
                    modifier = Modifier.size(PROGRESS_SIZE),
                    strokeWidth = PROGRESS_STROKE,
                )
            }
            Spacer(Modifier.height(AppSpacing.Gap))
            Text(
                text = if (state.filtering) {
                    stringResource(texts.filtering)
                } else {
                    stringResource(
                        texts.progress,
                        (state.done + 1).coerceAtMost(state.total),
                        state.total,
                    )
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
            )
            Text(
                text = state.currentTitle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

// 完成：给出成功与失败数
@Composable
private fun FinishedContent(state: BatchTaskState, texts: BatchTaskTexts, onDismiss: () -> Unit) {
    AppDialog(
        onDismiss = onDismiss,
        title = stringResource(texts.title),
        scrollable = false,
        buttons = {
            DialogButton(
                text = stringResource(R.string.settings_gain_batch_close),
                primary = true,
                onClick = onDismiss,
            )
        },
    ) {
        Text(
            text = stringResource(
                texts.done,
                state.total - state.failed,
                state.failed,
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        if (state.failed > 0) {
            Spacer(Modifier.height(AppSpacing.Gap))
            Text(
                text = stringResource(texts.failedHint),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

// 对话框按钮：与导入框同款，主按钮用主色
@Composable
private fun RowScope.DialogButton(
    text: String,
    primary: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.weight(1f),
        shape = AppShape.Control,
        color = when {
            !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f)
            primary -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
        },
        enabled = enabled,
        onClick = onClick,
    ) {
        Text(
            text = text,
            color = when {
                !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                primary -> MaterialTheme.colorScheme.onPrimary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(vertical = 10.dp),
        )
    }
}