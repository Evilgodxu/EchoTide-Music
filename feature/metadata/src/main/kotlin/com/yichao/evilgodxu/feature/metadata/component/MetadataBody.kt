package com.yichao.evilgodxu.feature.metadata.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.yichao.evilgodxu.core.common.ignoreFailure
import com.yichao.evilgodxu.core.ui.AppDialog
import com.yichao.evilgodxu.core.ui.R
import com.yichao.evilgodxu.core.ui.menuEdgePositionProvider
import com.yichao.evilgodxu.core.ui.rememberSyncedTextFieldState
import com.yichao.evilgodxu.core.ui.theme.AppAlpha
import com.yichao.evilgodxu.core.ui.theme.AppMotion
import com.yichao.evilgodxu.core.ui.theme.AppShape
import com.yichao.evilgodxu.feature.metadata.R as MetadataR
import kotlinx.coroutines.delay

// 行水平内边距 10dp，与行底色对齐
internal val ROW_HORIZONTAL_PADDING = 10.dp

// 细边框：聚焦与否同宽，圆角同播放面板条目
private val ENTRY_FIELD_SHAPE = AppShape.Option
private val ENTRY_FIELD_BORDER_WIDTH = 1.dp
private val ENTRY_FIELD_CONTENT_PADDING = 10.dp

// 值字号，编辑与展示一致
private val ENTRY_VALUE_FONT_SIZE = 15.sp

// 反馈浮层停留时长：浮在页面之上，任何滚动位置都能看到
private const val FEEDBACK_LINGER_MS = 2600L

// 动作按钮点击区圆角
private val ACTION_SHAPE = AppShape.Option

// 动作按钮触控 28dp，图标 16dp
private val ACTION_TOUCH_SIZE = 28.dp
private val ACTION_ICON_SIZE = 16.dp

/** 表单分组：标题 + 字段行，不套外层卡片 */
@Composable
internal fun MetadataSection(
    title: String,
    modifier: Modifier = Modifier,
    action: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = modifier.fillMaxWidth().padding(top = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.primary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            action?.invoke()
        }
        content()
    }
}

/** 分组标题动作按钮：执行中显示进度并禁用 */
@Composable
internal fun MetadataSectionAction(
    icon: ImageVector,
    contentDescription: String,
    busy: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(ACTION_TOUCH_SIZE)
            .clip(ACTION_SHAPE)
            .clickable(enabled = enabled && !busy, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(14.dp),
                strokeWidth = 1.5.dp,
                color = MaterialTheme.colorScheme.primary,
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(ACTION_ICON_SIZE),
            )
        }
    }
}

/** 字段行容器：弱化底色，可选点击与长按 */
@Composable
internal fun MetadataRowContainer(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit,
) {
    val base = modifier
        .fillMaxWidth()
        .background(MaterialTheme.colorScheme.surfaceContainerHigh, AppShape.Option)
    val interactive = when {
        onLongClick != null -> base.combinedClickable(
            enabled = enabled,
            onClick = { onClick?.invoke() },
            onLongClick = onLongClick,
        )
        onClick != null -> base.clickable(enabled = enabled, onClick = onClick)
        else -> base
    }
    Row(
        modifier = interactive.padding(horizontal = ROW_HORIZONTAL_PADDING, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** 成块内容容器：与字段行同底色，供整篇歌词复用 */
@Composable
internal fun MetadataBlockContainer(
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val base = modifier
        .fillMaxWidth()
        .background(MaterialTheme.colorScheme.surfaceContainerHigh, AppShape.Option)
    val interactive = when {
        onLongClick != null -> base.combinedClickable(
            enabled = enabled,
            onClick = { onClick?.invoke() },
            onLongClick = onLongClick,
        )
        onClick != null -> base.clickable(enabled = enabled, onClick = onClick)
        else -> base
    }
    Column(
        modifier = interactive.padding(horizontal = ROW_HORIZONTAL_PADDING, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        content = content,
    )
}

/** 可编辑条目：展示态点击后换输入框，空值用弱化文案 */
@Composable
internal fun MetadataEntry(
    label: String,
    value: String,
    editing: Boolean,
    enabled: Boolean,
    onValueChange: (String) -> Unit,
    onStartEdit: () -> Unit,
    onEditDone: () -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = stringResource(R.string.metadata_field_empty),
    singleLine: Boolean = true,
    onClear: (() -> Unit)? = null,
) {
    if (editing) {
        EntryTextField(
            value = value,
            singleLine = singleLine,
            placeholder = placeholder,
            onValueChange = onValueChange,
            onEditDone = onEditDone,
            modifier = modifier,
        )
    } else {
        EntryDisplayRow(
            label = label,
            value = value,
            enabled = enabled,
            onClick = onStartEdit,
            modifier = modifier,
            placeholder = placeholder,
            onClear = onClear,
        )
    }
}

// 只读展示行：左标签右取值，长按弹出清空菜单并二次确认
@Composable
internal fun EntryDisplayRow(
    label: String,
    value: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = stringResource(R.string.metadata_field_empty),
    onClear: (() -> Unit)? = null,
) {
    var menuVisible by remember { mutableStateOf(false) }
    var confirmVisible by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        MetadataRowContainer(
            enabled = enabled,
            onClick = onClick,
            onLongClick = if (onClear != null) ({ menuVisible = true }) else null,
        ) {
            Text(
                text = label,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 12.sp,
                modifier = Modifier.weight(0.9f),
            )
            Text(
                text = value.ifBlank { placeholder },
                color = if (value.isBlank()) {
                    MaterialTheme.colorScheme.onSurfaceVariant
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                fontSize = ENTRY_VALUE_FONT_SIZE,
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1.3f)
                    .padding(start = 8.dp),
            )
        }
        MetadataPopupMenu(visible = menuVisible, onDismiss = { menuVisible = false }) {
            MetadataMenuItem(
                text = stringResource(MetadataR.string.metadata_clear_line),
                enabled = value.isNotBlank(),
                onClick = {
                    menuVisible = false
                    confirmVisible = true
                },
            )
        }
    }
    if (confirmVisible && onClear != null) {
        MetadataConfirmDialog(
            title = stringResource(MetadataR.string.metadata_field_clear_title),
            message = stringResource(MetadataR.string.metadata_field_clear_message, label),
            confirmLabel = stringResource(MetadataR.string.metadata_confirm_clear),
            onConfirm = {
                confirmVisible = false
                onClear()
            },
            onDismiss = { confirmVisible = false },
        )
    }
}

@Composable
internal fun MetadataPopupMenu(
    visible: Boolean,
    onDismiss: () -> Unit,
    content: @Composable RowScope.() -> Unit,
) {
    if (!visible) return
    Popup(
        properties = PopupProperties(
            focusable = true,
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
        ),
        onDismissRequest = onDismiss,
        popupPositionProvider = menuEdgePositionProvider(atTop = true),
    ) {
        Surface(
            shape = AppShape.Option,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 4.dp,
            modifier = Modifier.padding(top = 2.dp),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.Center,
                content = content,
            )
        }
    }
}

@Composable
internal fun MetadataMenuItem(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    destructive: Boolean = false,
) {
    Surface(
        shape = AppShape.Micro,
        color = Color.Transparent,
        enabled = enabled,
        onClick = onClick,
    ) {
        Text(
            text = text,
            color = when {
                !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = AppAlpha.Disabled)
                destructive -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.primary
            },
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
        )
    }
}

// 删除与清空共用的二次确认弹窗
@Composable
internal fun MetadataConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AppDialog(
        onDismiss = onDismiss,
        title = title,
        buttons = {
            MetadataDialogButton(
                text = stringResource(MetadataR.string.metadata_confirm_cancel),
                primary = false,
                onClick = onDismiss,
            )
            MetadataDialogButton(
                text = confirmLabel,
                primary = true,
                onClick = onConfirm,
            )
        },
    ) {
        Text(
            text = message,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun RowScope.MetadataDialogButton(
    text: String,
    primary: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.weight(1f),
        shape = AppShape.Control,
        color = if (primary) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurface.copy(alpha = AppAlpha.DialogButtonSurface)
        },
        onClick = onClick,
    ) {
        Text(
            text = text,
            color = if (primary) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(vertical = 10.dp),
        )
    }
}

/** 输入框：取焦后按「完成」/点击别处退出，1dp 边框；支持换行的框可要求回车确认而非换行 */
@Composable
internal fun EntryTextField(
    value: String,
    singleLine: Boolean,
    placeholder: String,
    onValueChange: (String) -> Unit,
    onEditDone: () -> Unit,
    modifier: Modifier = Modifier,
    fontSize: TextUnit = ENTRY_VALUE_FONT_SIZE,
    maxLines: Int = 1,
    confirmOnEnter: Boolean = false,
    bringIntoViewOnFocus: Boolean = true,
) {
    val focusRequester = remember { FocusRequester() }
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    val textState = rememberSyncedTextFieldState(value, onValueChange)
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val enterConfirms = singleLine || confirmOnEnter
    LaunchedEffect(Unit) {
        ignoreFailure { focusRequester.requestFocus() }
        if (bringIntoViewOnFocus) ignoreFailure { bringIntoViewRequester.bringIntoView() }
    }
    // 键盘可见后再滚动一次，避免被下缘截断；全文编辑需保留原滚动位置
    LaunchedEffect(imeVisible) {
        if (bringIntoViewOnFocus && imeVisible) {
            ignoreFailure { bringIntoViewRequester.bringIntoView() }
        }
    }
    BasicTextField(
        state = textState,
        textStyle = TextStyle(fontSize = fontSize, color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = if (enterConfirms) ImeAction.Done else ImeAction.Default),
        onKeyboardAction = KeyboardActionHandler { onEditDone() },
        lineLimits = if (singleLine) {
            TextFieldLineLimits.SingleLine
        } else {
            TextFieldLineLimits.MultiLine(maxHeightInLines = maxLines)
        },
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (enterConfirms) {
                    Modifier.onPreviewKeyEvent { event ->
                        if (event.key != Key.Enter && event.key != Key.NumPadEnter) return@onPreviewKeyEvent false
                        if (event.type == KeyEventType.KeyDown) onEditDone()
                        true
                    }
                } else {
                    Modifier
                }
            )
            .focusRequester(focusRequester)
            .bringIntoViewRequester(bringIntoViewRequester)
            .border(
                border = BorderStroke(ENTRY_FIELD_BORDER_WIDTH, MaterialTheme.colorScheme.outline),
                shape = ENTRY_FIELD_SHAPE,
            )
            .padding(
                horizontal = ENTRY_FIELD_CONTENT_PADDING,
                vertical = ENTRY_FIELD_CONTENT_PADDING,
            ),
        decorator = TextFieldDecorator { innerTextField ->
            Box {
                if (textState.text.isEmpty() && placeholder.isNotEmpty()) {
                    Text(
                        text = placeholder,
                        fontSize = fontSize,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                innerTextField()
            }
        },
    )
}

// 顶部说明：提示自动保存
@Composable
internal fun MetadataFormHint(text: String) {
    Text(
        text = text,
        fontSize = 12.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp),
    )
}

/** 反馈浮层：从右侧滑入，停留后自动滑出，不随表单滚动移出视野 */
@Composable
internal fun MetadataFeedbackOverlay(
    message: String?,
    messageIsError: Boolean,
    modifier: Modifier = Modifier,
) {
    // 退场动画期间沿用最后一条文案
    var lastMessage by remember { mutableStateOf(message.orEmpty()) }
    var lastIsError by remember { mutableStateOf(messageIsError) }
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(message, messageIsError) {
        if (message == null) {
            visible = false
            return@LaunchedEffect
        }
        lastMessage = message
        lastIsError = messageIsError
        visible = true
        delay(FEEDBACK_LINGER_MS)
        visible = false
    }
    AnimatedVisibility(
        visible = visible,
        enter = slideInHorizontally(animationSpec = tween(AppMotion.Standard)) { it } +
            fadeIn(animationSpec = tween(AppMotion.Standard)),
        exit = slideOutHorizontally(animationSpec = tween(AppMotion.Standard)) { it } +
            fadeOut(animationSpec = tween(AppMotion.Standard)),
        modifier = modifier,
    ) {
        Surface(
            shape = AppShape.Option,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 4.dp,
        ) {
            Text(
                text = lastMessage,
                color = if (lastIsError) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }
}
