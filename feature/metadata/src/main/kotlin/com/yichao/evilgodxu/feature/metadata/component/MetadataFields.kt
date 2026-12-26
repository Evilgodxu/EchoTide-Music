package com.yichao.evilgodxu.feature.metadata.component

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.core.model.LyricLine
import com.yichao.evilgodxu.core.ui.AppIcons
import com.yichao.evilgodxu.core.ui.theme.AppAlpha
import com.yichao.evilgodxu.feature.metadata.MetadataEditTarget
import com.yichao.evilgodxu.feature.metadata.R
import kotlin.math.roundToInt

// 字号层级：翻译行略小
private val LYRIC_ORIGINAL_FONT_SIZE = 15.sp
private val LYRIC_TRANSLATION_FONT_SIZE = 13.sp

// 全文编辑字号略小，一屏容纳更多行
private val LYRIC_WHOLE_FONT_SIZE = 13.sp

// 切换图标 20dp，不撑高头部
private val LYRIC_MODE_TOGGLE_ICON_SIZE = 20.dp

// 原文行最多 4 行，便于完整核对
private const val LYRIC_RAW_MAX_LINES = 4

// 读音行最多 4 行，长句词块可换行
private const val LYRIC_READING_MAX_LINES = 4

// 读音块之间的展示分隔
private const val READING_CHUNK_SEPARATOR = " "

// 空白翻译行保留点击高度
private val LYRIC_TRANSLATION_MIN_HEIGHT = 30.dp

// 组间 6dp，区分行分组
private val LYRIC_GROUP_GAP = 6.dp

// 菜单上移 32dp，避开手指
private val LYRIC_WHOLE_MENU_UP_SHIFT = 32.dp

// 覆盖一次键盘弹起动画窗口，期间保持全文编辑前的滚动位置
private const val WHOLE_SCROLL_HOLD_NANOS = 400_000_000L

/** 歌词分组：逐行编辑（原文 + 翻译）或全文编辑，可切换 */
@Composable
internal fun LyricsSection(
    lines: List<LyricLine>,
    unparsable: Boolean,
    editing: MetadataEditTarget?,
    lyricLineDraft: String?,
    wholeMode: Boolean,
    enabled: Boolean,
    scrollState: ScrollState,
    onRawChange: (String) -> Unit,
    onTranslationChange: (Int, String) -> Unit,
    onCopyWhole: () -> Unit,
    onDeleteWhole: () -> Unit,
    onDeleteLine: (Int) -> Unit,
    onClearReading: (Int) -> Unit,
    onClearTranslation: (Int) -> Unit,
    onWholeModeToggle: () -> Unit,
    onStartEdit: (MetadataEditTarget) -> Unit,
    onEditDone: () -> Unit,
) {
    // 全文输入框替换卡片后，在键盘就位前抵消取焦/光标自动滚动，之后交还用户滚动
    val wholeScrollBeforeEdit = remember { intArrayOf(-1) }
    LaunchedEffect(editing, wholeMode) {
        if (editing != MetadataEditTarget.LyricsWhole || !wholeMode) {
            wholeScrollBeforeEdit[0] = -1
            return@LaunchedEffect
        }
        val target = wholeScrollBeforeEdit[0]
        if (target < 0) return@LaunchedEffect
        val start = withFrameNanos { it }
        var now = start
        while (now - start < WHOLE_SCROLL_HOLD_NANOS) {
            if (scrollState.value != target) scrollState.scrollTo(target)
            now = withFrameNanos { it }
        }
        wholeScrollBeforeEdit[0] = -1
    }

    MetadataSection(title = stringResource(R.string.metadata_section_lyrics)) {
        if (lines.isEmpty()) {
            Text(
                text = stringResource(
                    if (unparsable) R.string.metadata_lyrics_invalid else R.string.metadata_lyrics_empty
                ),
                fontSize = 14.sp,
                color = if (unparsable) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.padding(start = ROW_HORIZONTAL_PADDING, top = 4.dp, bottom = 4.dp),
            )
            return@MetadataSection
        }
        LyricsHeader(
            lineCount = lines.size,
            wholeMode = wholeMode,
            enabled = enabled,
            onToggle = onWholeModeToggle,
        )
        if (wholeMode) {
            if (editing == MetadataEditTarget.LyricsWhole) {
                EntryTextField(
                    value = lyricLineDraft.orEmpty(),
                    singleLine = false,
                    placeholder = "",
                    onValueChange = onRawChange,
                    onEditDone = onEditDone,
                    fontSize = LYRIC_WHOLE_FONT_SIZE,
                    maxLines = Int.MAX_VALUE,
                    bringIntoViewOnFocus = false,
                )
            } else {
                LyricsWholeCard(
                    lines = lines,
                    enabled = enabled,
                    onClick = {
                        wholeScrollBeforeEdit[0] = scrollState.value
                        onStartEdit(MetadataEditTarget.LyricsWhole)
                    },
                    onCopy = onCopyWhole,
                    onDelete = onDeleteWhole,
                )
            }
            return@MetadataSection
        }
        lines.forEachIndexed { index, line ->
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = if (index == 0) 0.dp else LYRIC_GROUP_GAP),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (editing == MetadataEditTarget.LyricLineAt(index)) {
                    EntryTextField(
                        value = lyricLineDraft.orEmpty(),
                        singleLine = false,
                        placeholder = "",
                        onValueChange = onRawChange,
                        onEditDone = onEditDone,
                        fontSize = LYRIC_ORIGINAL_FONT_SIZE,
                        maxLines = LYRIC_RAW_MAX_LINES,
                        confirmOnEnter = true,
                    )
                } else {
                    LyricOriginalRow(
                        text = line.text,
                        enabled = enabled,
                        onClick = { onStartEdit(MetadataEditTarget.LyricLineAt(index)) },
                        onDeleteLine = { onDeleteLine(index) },
                    )
                }
                if (editing == MetadataEditTarget.LyricReadingAt(index)) {
                    EntryTextField(
                        value = lyricLineDraft.orEmpty(),
                        singleLine = false,
                        placeholder = stringResource(R.string.metadata_lyrics_reading_hint),
                        onValueChange = onRawChange,
                        onEditDone = onEditDone,
                        fontSize = LYRIC_TRANSLATION_FONT_SIZE,
                        maxLines = LYRIC_READING_MAX_LINES,
                        confirmOnEnter = true,
                    )
                } else {
                    LyricReadingRow(
                        line = line,
                        enabled = enabled,
                        onClick = { onStartEdit(MetadataEditTarget.LyricReadingAt(index)) },
                        onClearReading = { onClearReading(index) },
                    )
                }
                if (editing == MetadataEditTarget.LyricTranslationAt(index)) {
                    EntryTextField(
                        value = line.translation.orEmpty(),
                        singleLine = true,
                        placeholder = stringResource(R.string.metadata_lyrics_translation_hint),
                        onValueChange = { onTranslationChange(index, it) },
                        onEditDone = onEditDone,
                        fontSize = LYRIC_TRANSLATION_FONT_SIZE,
                    )
                } else {
                    LyricTranslationRow(
                        translation = line.translation,
                        enabled = enabled,
                        onClick = { onStartEdit(MetadataEditTarget.LyricTranslationAt(index)) },
                        onClearTranslation = { onClearTranslation(index) },
                    )
                }
            }
        }
    }
}

// 头部：行数概览 + 模式切换
@Composable
private fun LyricsHeader(
    lineCount: Int,
    wholeMode: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = ROW_HORIZONTAL_PADDING),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = pluralStringResource(R.plurals.metadata_lyrics_line_count, lineCount, lineCount),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // 图标标识当前模式
        Icon(
            imageVector = if (wholeMode) AppIcons.ChecklistRtl else AppIcons.EditNote,
            contentDescription = stringResource(
                if (wholeMode) R.string.metadata_lyrics_whole_edit else R.string.metadata_lyrics_line_edit
            ),
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier
                .clickable(enabled = enabled, onClick = onToggle)
                .padding(horizontal = 6.dp, vertical = 2.dp)
                .size(LYRIC_MODE_TOGGLE_ICON_SIZE),
        )
    }
}

// 全文卡片：点击整篇编辑，长按复制或删除全文
@Composable
private fun LyricsWholeCard(
    lines: List<LyricLine>,
    enabled: Boolean,
    onClick: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
) {
    var menuVisible by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    // 菜单锚在按下点上方，避开手指与屏外
    var pressOffset by remember { mutableStateOf(Offset.Zero) }
    Box {
        MetadataBlockContainer(
            modifier = Modifier.pointerInput(Unit) {
                // 只记录按下位置，不消费事件
                awaitEachGesture {
                    pressOffset = awaitFirstDown(requireUnconsumed = false).position
                }
            },
            enabled = enabled,
            onClick = onClick,
            onLongClick = { menuVisible = true },
        ) {
            lines.forEach { line ->
                Text(
                    text = line.text,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = LYRIC_WHOLE_FONT_SIZE,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (menuVisible) {
            // 零尺寸锚点，只借坐标
            Box(
                Modifier.offset {
                    IntOffset(
                        pressOffset.x.roundToInt(),
                        pressOffset.y.roundToInt() - LYRIC_WHOLE_MENU_UP_SHIFT.roundToPx(),
                    )
                },
            ) {
                MetadataPopupMenu(visible = true, onDismiss = { menuVisible = false }) {
                    MetadataMenuItem(
                        text = stringResource(R.string.metadata_lyrics_copy_whole),
                        onClick = {
                            menuVisible = false
                            onCopy()
                        },
                    )
                    MetadataMenuItem(
                        text = stringResource(R.string.metadata_lyrics_delete),
                        destructive = true,
                        onClick = {
                            menuVisible = false
                            confirmDelete = true
                        },
                    )
                }
            }
        }
    }
    if (confirmDelete) {
        MetadataConfirmDialog(
            title = stringResource(R.string.metadata_lyrics_delete_title),
            message = stringResource(R.string.metadata_lyrics_delete_message),
            confirmLabel = stringResource(R.string.metadata_confirm_delete),
            onConfirm = {
                confirmDelete = false
                onDelete()
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

// 原文行只展示文本；长按可删除整行
@Composable
private fun LyricOriginalRow(
    text: String,
    enabled: Boolean,
    onClick: () -> Unit,
    onDeleteLine: () -> Unit,
) {
    var menuVisible by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    Box {
        MetadataRowContainer(
            enabled = enabled,
            onClick = onClick,
            onLongClick = { menuVisible = true },
        ) {
            Text(
                text = text,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = LYRIC_ORIGINAL_FONT_SIZE,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        MetadataPopupMenu(visible = menuVisible, onDismiss = { menuVisible = false }) {
            MetadataMenuItem(
                text = stringResource(R.string.metadata_lyric_delete_line),
                destructive = true,
                onClick = {
                    menuVisible = false
                    confirmDelete = true
                },
            )
        }
    }
    if (confirmDelete) {
        MetadataConfirmDialog(
            title = stringResource(R.string.metadata_lyric_delete_line_title),
            message = stringResource(R.string.metadata_lyric_delete_line_message),
            confirmLabel = stringResource(R.string.metadata_confirm_delete),
            onConfirm = {
                confirmDelete = false
                onDeleteLine()
            },
            onDismiss = { confirmDelete = false },
        )
    }
}

// 读音行：小字号，词块读音按空格排开，空时提示添加；长按可清空本行
@Composable
private fun LyricReadingRow(
    line: LyricLine,
    enabled: Boolean,
    onClick: () -> Unit,
    onClearReading: () -> Unit,
) {
    val readingText = line.readings
        .mapNotNull { it.reading.trim().takeIf(String::isNotEmpty) }
        .joinToString(READING_CHUNK_SEPARATOR)
        .ifEmpty { line.reading?.trim().orEmpty() }
    val empty = readingText.isEmpty()
    var menuVisible by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    Box {
        MetadataRowContainer(
            modifier = Modifier.heightIn(min = LYRIC_TRANSLATION_MIN_HEIGHT),
            enabled = enabled,
            onClick = onClick,
            onLongClick = { menuVisible = true },
        ) {
            Text(
                text = if (empty) stringResource(R.string.metadata_lyrics_reading_empty) else readingText,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (empty) AppAlpha.Secondary else 1f),
                fontSize = LYRIC_TRANSLATION_FONT_SIZE,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        MetadataPopupMenu(visible = menuVisible, onDismiss = { menuVisible = false }) {
            MetadataMenuItem(
                text = stringResource(R.string.metadata_clear_line),
                enabled = !empty,
                onClick = {
                    menuVisible = false
                    confirmClear = true
                },
            )
        }
    }
    if (confirmClear) {
        MetadataConfirmDialog(
            title = stringResource(R.string.metadata_lyric_clear_reading_title),
            message = stringResource(R.string.metadata_lyric_clear_reading_message),
            confirmLabel = stringResource(R.string.metadata_confirm_clear),
            onConfirm = {
                confirmClear = false
                onClearReading()
            },
            onDismiss = { confirmClear = false },
        )
    }
}

// 翻译行：小字号，点击编辑；长按可清空本行
@Composable
private fun LyricTranslationRow(
    translation: String?,
    enabled: Boolean,
    onClick: () -> Unit,
    onClearTranslation: () -> Unit,
) {
    val hasTranslation = !translation.isNullOrBlank()
    var menuVisible by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    Box {
        MetadataRowContainer(
            modifier = Modifier.heightIn(min = LYRIC_TRANSLATION_MIN_HEIGHT),
            enabled = enabled,
            onClick = onClick,
            onLongClick = { menuVisible = true },
        ) {
            Text(
                // 空译文提示添加
                text = if (hasTranslation) translation.orEmpty() else stringResource(R.string.metadata_lyrics_translation_empty),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(
                    alpha = if (!hasTranslation) AppAlpha.Secondary else 1f,
                ),
                fontSize = LYRIC_TRANSLATION_FONT_SIZE,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        MetadataPopupMenu(visible = menuVisible, onDismiss = { menuVisible = false }) {
            MetadataMenuItem(
                text = stringResource(R.string.metadata_clear_line),
                enabled = hasTranslation,
                onClick = {
                    menuVisible = false
                    confirmClear = true
                },
            )
        }
    }
    if (confirmClear) {
        MetadataConfirmDialog(
            title = stringResource(R.string.metadata_lyric_clear_translation_title),
            message = stringResource(R.string.metadata_lyric_clear_translation_message),
            confirmLabel = stringResource(R.string.metadata_confirm_clear),
            onConfirm = {
                confirmClear = false
                onClearTranslation()
            },
            onDismiss = { confirmClear = false },
        )
    }
}
