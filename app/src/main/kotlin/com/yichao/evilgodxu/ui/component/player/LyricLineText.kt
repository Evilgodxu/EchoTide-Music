package com.yichao.evilgodxu.ui.component.player

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.data.music.model.LyricLine
import com.yichao.evilgodxu.data.music.model.LyricReading
import com.yichao.evilgodxu.data.music.model.LyricWord
import com.yichao.evilgodxu.data.settings.LyricAlignment
import kotlin.math.roundToLong

// 对齐方式统一换算，三条渲染路径共用
internal val LyricAlignment.columnAlignment: Alignment.Horizontal
    get() = if (this == LyricAlignment.START) Alignment.Start else Alignment.CenterHorizontally

internal val LyricAlignment.rowArrangement: Arrangement.Horizontal
    get() = if (this == LyricAlignment.START) Arrangement.Start else Arrangement.Center

// 带间距排布词块时用的对齐
internal val LyricAlignment.rowSpacingAlignment: Alignment.Horizontal
    get() = if (this == LyricAlignment.START) Alignment.Start else Alignment.CenterHorizontally

internal val LyricAlignment.lineTextAlign: TextAlign
    get() = if (this == LyricAlignment.START) TextAlign.Start else TextAlign.Center

// 行缩放：基准 0.98，当前行最高 1.14
internal const val LYRIC_ROW_SCALE_BASE = 0.98f
internal const val LYRIC_ROW_SCALE_AMPLITUDE = 0.16f
internal const val LYRIC_ROW_SCALE_MAX = LYRIC_ROW_SCALE_BASE + LYRIC_ROW_SCALE_AMPLITUDE

// 折行宽度按当前行放大上限预留；所有行同口径折行，放大后仍不越出内容区
internal fun lyricWrapWidthPx(contentWidthPx: Int): Int =
    if (contentWidthPx <= 0) 0 else (contentWidthPx / LYRIC_ROW_SCALE_MAX).toInt().coerceAtLeast(1)

// 折行用固定字重，避免高亮时折行点跳变
internal val LYRIC_WRAP_FONT_WEIGHT = FontWeight.Normal

// 无逐字时序：按字均分点亮，行尾留提前量
@Composable
internal fun LineFillLyricText(
    line: LyricLine,
    nextTimeMs: Long,
    positionMs: Long,
    isCurrent: Boolean,
    fontSize: TextUnit,
    fontWeight: FontWeight,
    activeColor: Color,
    pendingColor: Color,
    widthPx: Int,
    alignment: LyricAlignment,
    modifier: Modifier = Modifier,
) {
    val lineDuration = (nextTimeMs - line.timeMs).coerceAtLeast(1L)
    val totalLen = line.text.length.coerceAtLeast(1)
    // 提前量小于行时长，每字时长仍为正
    val perCharMs = (lineDuration - lyricEndLeadMs(line, nextTimeMs)) / totalLen.toFloat()

    // 当前演唱的字下标，未开唱为 -1
    val currentCharIdx = if (isCurrent && positionMs > line.timeMs) {
        ((positionMs - line.timeMs).toFloat() / perCharMs).toInt().coerceIn(0, totalLen - 1)
    } else {
        -1
    }
    // 行内已播时长折算为字符级进度
    val charProgress = if (isCurrent && positionMs > line.timeMs) {
        (positionMs - line.timeMs).toFloat() / perCharMs
    } else {
        -1f
    }

    // 逐字渲染无法软换行，按宽度手动分行
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = alignment.columnAlignment,
    ) {
        val textMeasurer = rememberTextMeasurer()
        val wrapStyle = LocalTextStyle.current.merge(
            TextStyle(fontSize = fontSize, fontWeight = LYRIC_WRAP_FONT_WEIGHT),
        )
        val rows = remember(line.text, widthPx, wrapStyle) {
            if (widthPx <= 0) listOf(line.text) else wrapLyricText(line.text, widthPx, textMeasurer, wrapStyle)
        }
        var globalIdx = 0
        rows.forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = alignment.rowArrangement,
            ) {
                row.forEach { ch ->
                    val idx = globalIdx++
                    LyricChar(
                        text = ch.toString(),
                        fillFraction = if (charProgress < 0f) 0f else (charProgress - idx).coerceIn(0f, 1f),
                        filling = isCurrent && idx == currentCharIdx,
                        fontSize = fontSize,
                        fontWeight = fontWeight,
                        activeColor = activeColor,
                        pendingColor = pendingColor,
                        shadowBlurRadius = LINE_CHAR_SHADOW_BLUR,
                    )
                }
            }
        }
    }
}

// 单字：待唱层与高亮层共用布局，逐像素对齐
@Composable
internal fun LyricChar(
    text: String,
    fillFraction: Float,
    filling: Boolean,
    fontSize: TextUnit,
    fontWeight: FontWeight,
    activeColor: Color,
    pendingColor: Color,
    shadowBlurRadius: Float,
) {
    // 跳起与回落重叠过渡，形成流动感
    val emphasis = remember { Animatable(0f) }
    LaunchedEffect(filling) {
        emphasis.animateTo(
            targetValue = if (filling) 1f else 0f,
            animationSpec = if (filling) {
                spring(
                    dampingRatio = 0.55f,
                    stiffness = 420f,
                )
            } else {
                tween(
                    durationMillis = LYRIC_JUMP_DOWN_MS,
                    easing = LinearOutSlowInEasing,
                )
            },
        )
    }
    // 位置已按 vsync 推进，直接消费当前帧，不再叠加固定时长补间
    val highlightFraction = fillFraction
    val density = LocalDensity.current
    val floatPx = with(density) { 0.05f * fontSize.toPx() }
    // 样式沿用 LocalTextStyle，保证行高准确
    val textMeasurer = rememberTextMeasurer()
    val currentTextStyle = LocalTextStyle.current
    val layout = remember(text, fontSize, fontWeight, currentTextStyle) {
        textMeasurer.measure(
            AnnotatedString(text),
            currentTextStyle.merge(
                TextStyle(fontSize = fontSize, fontWeight = fontWeight)
            ),
        )
    }
    val glowShadow = Shadow(activeColor.copy(alpha = 0.65f), blurRadius = shadowBlurRadius)
    Box(
        modifier = Modifier
            .graphicsLayer {
                // 弹簧放大带过冲并轻微上浮
                scaleX = 1f + 0.14f * emphasis.value
                scaleY = 1f + 0.14f * emphasis.value
                translationY = -floatPx * emphasis.value
            }
            .size(
                width = with(density) { layout.size.width.toDp() },
                height = with(density) { layout.size.height.toDp() },
            )
            .drawWithContent {
                // 待唱层整字铺待唱色
                drawText(layout, color = pendingColor, topLeft = Offset.Zero)
                // 高亮层按已亮比例裁出，发光随之显示
                clipRect(right = size.width * highlightFraction.coerceIn(0f, 1f)) {
                    drawText(layout, color = activeColor, shadow = glowShadow, topLeft = Offset.Zero)
                }
            }
    )
}

private const val LINE_CHAR_SHADOW_BLUR = 5f

// 回落 320ms，与下一字跳起重叠
private const val LYRIC_JUMP_DOWN_MS = 320

// 按可用宽度分行，行尾回退到最近空格
internal fun wrapLyricText(
    text: String,
    maxWidthPx: Int,
    textMeasurer: TextMeasurer,
    style: TextStyle,
): List<String> {
    if (text.isBlank() || maxWidthPx <= 0) return listOf(text)
    // 整行放得下免测量
    if (textMeasurer.measure(AnnotatedString(text), style).size.width <= maxWidthPx) return listOf(text)
    val rows = mutableListOf<String>()
    var lineStart = 0
    while (lineStart < text.length) {
        // 逐字扩展找到首个超宽位置
        var end = lineStart
        while (end < text.length && textMeasurer.measure(
                AnnotatedString(text.substring(lineStart, end + 1)), style,
            ).size.width <= maxWidthPx
        ) {
            end++
        }
        if (end >= text.length) {
            rows.add(text.substring(lineStart))
            break
        }
        // 行尾在词中时回退到最近空格
        var breakAt = end
        var j = end
        while (j > lineStart) {
            if (text[j - 1].isWhitespace()) {
                breakAt = j
                break
            }
            j--
        }
        // 至少放入一个字符，避免空行
        if (breakAt <= lineStart) breakAt = lineStart + 1
        rows.add(text.substring(lineStart, breakAt))
        lineStart = breakAt
        // 跳过下一行行首空白
        while (lineStart < text.length && text[lineStart].isWhitespace()) lineStart++
    }
    return rows
}

// 滚动过渡 400ms，点亮须先完成
internal const val LYRIC_SCROLL_TRANSITION_MS = 400

// 末行没有下一行时的时长兜底
internal const val LYRIC_LAST_LINE_FALLBACK_MS = 3_000L

// 无时长时末字按平均字时长的 1.2 倍估收尾
private const val LYRIC_LAST_UNIT_DURATION_FACTOR = 1.2f

// 行尾提前量：取末字收尾与滚动前的较小者
internal fun lyricEndLeadMs(line: LyricLine, nextTimeMs: Long): Long {
    val lineDuration = (nextTimeMs - line.timeMs).coerceAtLeast(1L)
    // 行短于两倍过渡时长时余量至多占半行
    val scrollLeadMs = minOf(LYRIC_SCROLL_TRANSITION_MS.toLong(), lineDuration / 2)
    val fillEndMs = minOf(lyricNaturalEndMs(line, nextTimeMs), nextTimeMs - scrollLeadMs)
    // 提前量恒小于行时长，点亮时长仍为正
    return (nextTimeMs - fillEndMs).coerceIn(0L, lineDuration - 1L)
}

// 末字自然收尾：有时长用源终点，否则按平均字时长估
private fun lyricNaturalEndMs(line: LyricLine, nextTimeMs: Long): Long {
    val words = line.words
    if (words.isEmpty()) return nextTimeMs
    val lastWord = words.last()
    if (lastWord.durationMs > 0L) return lastWord.startMs + lastWord.durationMs
    val lastChars = lastWord.text.length.coerceAtLeast(1)
    val leadingChars = words.sumOf { it.text.length } - lastChars
    val avgCharMs = if (leadingChars > 0) {
        (lastWord.startMs - line.timeMs).toFloat() / leadingChars
    } else {
        // 整行只有一个词时按整行均分
        (nextTimeMs - line.timeMs).toFloat() / lastChars
    }
    return lastWord.startMs +
        (lastChars * avgCharMs * LYRIC_LAST_UNIT_DURATION_FACTOR).roundToLong()
}

// 词终点：优先用词时长，否则用下一词起点，末词用行起点
// tailLeadMs 把末词终点提前，使其在切行前亮完
internal fun lyricWordEnds(
    words: List<LyricWord>,
    nextTimeMs: Long,
    tailLeadMs: Long = 0L,
): List<Long> {
    val ends = words.mapIndexed { index, word ->
        if (word.durationMs > 0) {
            word.startMs + word.durationMs
        } else {
            words.getOrNull(index + 1)?.startMs ?: nextTimeMs
        }
    }
    val lastIndex = ends.lastIndex
    if (tailLeadMs <= 0L || lastIndex < 0) return ends
    val leadEnd = nextTimeMs - tailLeadMs
    // 短词贴近行尾时保持原终点，不硬挤提前量
    return if (ends[lastIndex] > leadEnd && leadEnd > words[lastIndex].startMs) {
        ends.toMutableList().also { it[lastIndex] = leadEnd }
    } else {
        ends
    }
}

// 整行已点亮字符占比，按词内时长折算
internal fun lyricWordFillFraction(
    words: List<LyricWord>,
    wordEnds: List<Long>,
    positionMs: Long,
): Float {
    val totalChars = words.sumOf { it.text.length }
    if (totalChars <= 0) return 0f
    var filledChars = 0f
    words.forEachIndexed { index, word ->
        val start = word.startMs
        // 至少 1ms 区间，零时长词不除零
        val end = wordEnds[index].coerceAtLeast(start + 1)
        val charCount = word.text.length
        filledChars += when {
            positionMs >= end -> charCount.toFloat()
            positionMs >= start -> (positionMs - start).toFloat() / (end - start) * charCount
            else -> 0f
        }
    }
    return (filledChars / totalChars).coerceIn(0f, 1f)
}

// 逐字歌词：按词起止做卡拉OK式点亮，末词按行尾提前量收窄
@Composable
internal fun WordSplitLyricText(
    line: LyricLine,
    nextTimeMs: Long,
    positionMs: Long,
    isCurrent: Boolean,
    fontSize: TextUnit,
    fontWeight: FontWeight,
    activeColor: Color,
    pendingColor: Color,
    widthPx: Int,
    alignment: LyricAlignment,
    modifier: Modifier = Modifier,
) {
    // 词终点与迷你条共用同一换算
    val wordEnds = remember(line.words, nextTimeMs, line.timeMs) {
        lyricWordEnds(line.words, nextTimeMs, tailLeadMs = lyricEndLeadMs(line, nextTimeMs))
    }

    // 按宽度分行，英文词保持完整
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = alignment.columnAlignment,
    ) {
        val textMeasurer = rememberTextMeasurer()
        // 折行量宽用固定字重
        val wrapStyle = LocalTextStyle.current.merge(
            TextStyle(fontSize = fontSize, fontWeight = LYRIC_WRAP_FONT_WEIGHT),
        )
        val rows = remember(line.words, widthPx, wrapStyle) {
            if (widthPx <= 0) listOf(line.words) else wrapLyricWords(line.words, widthPx, textMeasurer, wrapStyle)
        }
        var globalIdx = 0
        rows.forEach { rowWords ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = alignment.rowArrangement,
            ) {
                rowWords.forEach { word ->
                    val index = globalIdx++
                    val wordStart = word.startMs
                    // 至少 1ms 区间，零时长词不除零
                    val wordEnd = wordEnds[index].coerceAtLeast(wordStart + 1)
                    val isWordSung = isCurrent && positionMs >= wordEnd
                    val isWordCurrent = isCurrent && positionMs >= wordStart && positionMs < wordEnd
                    val charCount = word.text.length.coerceAtLeast(1)
                    // 当前词内已唱字符进度
                    val wordCharProgress = if (isWordCurrent) {
                        (positionMs - wordStart).toFloat() / (wordEnd - wordStart) * charCount
                    } else {
                        0f
                    }
                    val currentCharIdx = if (isWordCurrent) {
                        wordCharProgress.toInt().coerceIn(0, charCount - 1)
                    } else {
                        -1
                    }
                    // 词内逐字渲染，词间空格随词文本保留
                    Row(
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        word.text.forEachIndexed { charIdx, ch ->
                            // 仅当前演唱字的当前字触发跳动
                            val isFilling = isWordCurrent && charIdx == currentCharIdx
                            LyricChar(
                                text = ch.toString(),
                                fillFraction = when {
                                    isWordSung -> 1f
                                    isWordCurrent -> (wordCharProgress - charIdx).coerceIn(0f, 1f)
                                    else -> 0f
                                },
                                filling = isFilling,
                                fontSize = fontSize,
                                fontWeight = fontWeight,
                                activeColor = activeColor,
                                pendingColor = pendingColor,
                                shadowBlurRadius = WORD_CHAR_SHADOW_BLUR,
                            )
                        }
                    }
                }
            }
        }
    }
}

private const val WORD_CHAR_SHADOW_BLUR = 7f

// 按宽度分配词，词保持完整
private fun wrapLyricWords(
    words: List<LyricWord>,
    maxWidthPx: Int,
    textMeasurer: TextMeasurer,
    style: TextStyle,
): List<List<LyricWord>> {
    val rows = mutableListOf<List<LyricWord>>()
    val row = mutableListOf<LyricWord>()
    var rowWidth = 0
    words.forEach { word ->
        val wordWidth = textMeasurer.measure(AnnotatedString(word.text), style).size.width
        // 放不下则换行，超宽词独占一行
        if (row.isNotEmpty() && rowWidth + wordWidth > maxWidthPx) {
            rows.add(row.toList())
            row.clear()
            rowWidth = 0
        }
        row.add(word)
        rowWidth += wordWidth
    }
    if (row.isNotEmpty()) rows.add(row)
    return rows
}

// 读音字号相对主歌词的比例：小于译文，放在词上方
internal const val LYRIC_READING_SIZE_RATIO = 0.54f

// 译文与正文的字号比例
internal const val LYRIC_TRANSLATION_SIZE_RATIO = 0.68f

// 注音、译文与正文的间距，两侧共用同一值
internal val LYRIC_AUX_SPACING = 2.dp

// 辅助文字行高相对字号的比例：不继承正文行高，避免行盒留白撑开字面间距
internal const val LYRIC_AUX_LINE_HEIGHT_RATIO = 1.5f

// 辅助文字行高，按字号比例换算
internal fun lyricAuxLineHeight(fontSize: TextUnit): TextUnit =
    (fontSize.value * LYRIC_AUX_LINE_HEIGHT_RATIO).sp

// 词块横向间距
// 词块之间不另加间距：平台逐字读音按字成块，留白会像给每个字插了空格
private val READING_CHUNK_GAP = 0.dp

// 词块读音阴影
private const val READING_SHADOW_BLUR = 5f

// 词块起止时间：按主歌词逐字时间换算，无逐字时按整行进度平分
internal data class LyricChunkTiming(val startMs: Long, val endMs: Long)

internal fun lyricReadingChunkTimings(
    line: LyricLine,
    chunks: List<LyricReading>,
    nextTimeMs: Long,
): List<LyricChunkTiming> {
    val textLen = line.text.length
    if (textLen == 0 || chunks.isEmpty()) return emptyList()
    val starts = LongArray(textLen)
    val ends = LongArray(textLen)
    val words = line.words
    if (words.isNotEmpty() && words.sumOf { it.text.length } == textLen) {
        val wordEnds = lyricWordEnds(words, nextTimeMs, tailLeadMs = lyricEndLeadMs(line, nextTimeMs))
        var charIdx = 0
        words.forEachIndexed { index, word ->
            val count = word.text.length
            val start = word.startMs
            // 细到单字的线性插值，末字收尾至少占 1ms
            val end = wordEnds[index].coerceAtLeast(start + count)
            for (charInWord in 0 until count) {
                starts[charIdx] = start + (end - start) * charInWord / count
                ends[charIdx] = start + (end - start) * (charInWord + 1) / count
                charIdx++
            }
        }
    } else {
        val lineStart = line.timeMs
        val lineEnd = (nextTimeMs - lyricEndLeadMs(line, nextTimeMs)).coerceAtLeast(lineStart + textLen)
        for (i in 0 until textLen) {
            starts[i] = lineStart + (lineEnd - lineStart) * i / textLen
            ends[i] = lineStart + (lineEnd - lineStart) * (i + 1) / textLen
        }
    }
    var cursor = 0
    return chunks.map { chunk ->
        val from = cursor.coerceIn(0, textLen - 1)
        val to = (cursor + chunk.text.length).coerceIn(from + 1, textLen)
        cursor += chunk.text.length
        LyricChunkTiming(
            startMs = starts[from],
            endMs = ends[to - 1].coerceAtLeast(starts[from] + 1),
        )
    }
}

// 单词块宽：原文与读音取较宽者
private fun readingChunkWidth(
    chunk: LyricReading,
    textMeasurer: TextMeasurer,
    jpStyle: TextStyle,
    readingStyle: TextStyle,
): Int {
    val jpWidth = if (chunk.text.isEmpty()) 0 else textMeasurer.measure(AnnotatedString(chunk.text), jpStyle).size.width
    val readingWidth = if (chunk.reading.isEmpty()) 0 else textMeasurer.measure(AnnotatedString(chunk.reading), readingStyle).size.width
    return maxOf(jpWidth, readingWidth)
}

// 词块能否完整放下：超宽的词块退回整行读音布局，避免横向溢出
internal fun readingChunksFit(
    chunks: List<LyricReading>,
    maxWidthPx: Int,
    textMeasurer: TextMeasurer,
    jpStyle: TextStyle,
    readingStyle: TextStyle,
): Boolean = chunks.all { readingChunkWidth(it, textMeasurer, jpStyle, readingStyle) <= maxWidthPx }

// 按宽度分行，词块整体保持完整
private fun wrapReadingChunks(
    chunks: List<LyricReading>,
    maxWidthPx: Int,
    gapPx: Int,
    textMeasurer: TextMeasurer,
    jpStyle: TextStyle,
    readingStyle: TextStyle,
): List<List<LyricReading>> {
    val rows = mutableListOf<List<LyricReading>>()
    val row = mutableListOf<LyricReading>()
    var rowWidth = 0
    chunks.forEach { chunk ->
        val chunkWidth = readingChunkWidth(chunk, textMeasurer, jpStyle, readingStyle)
        if (row.isNotEmpty() && rowWidth + gapPx + chunkWidth > maxWidthPx) {
            rows += row.toList()
            row.clear()
            rowWidth = 0
        }
        if (row.isNotEmpty()) rowWidth += gapPx
        row += chunk
        rowWidth += chunkWidth
    }
    if (row.isNotEmpty()) rows += row
    return rows
}

// 整段文字从左到右按比例点亮，读音与词块原文共用
@Composable
internal fun LyricFillText(
    text: String,
    fillFraction: Float,
    fontSize: TextUnit,
    fontWeight: FontWeight,
    activeColor: Color,
    pendingColor: Color,
    shadowBlurRadius: Float,
    modifier: Modifier = Modifier,
    // 未指定时沿用当前文本样式行高
    lineHeight: TextUnit = TextUnit.Unspecified,
) {
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val currentTextStyle = LocalTextStyle.current
    val layout = remember(text, fontSize, fontWeight, currentTextStyle, lineHeight) {
        textMeasurer.measure(
            AnnotatedString(text),
            currentTextStyle.merge(
                TextStyle(fontSize = fontSize, fontWeight = fontWeight, lineHeight = lineHeight),
            ),
        )
    }
    val glowShadow = Shadow(activeColor.copy(alpha = 0.65f), blurRadius = shadowBlurRadius)
    Box(
        modifier = modifier
            .size(
                width = with(density) { layout.size.width.toDp() },
                height = with(density) { layout.size.height.toDp() },
            )
            .drawWithContent {
                drawText(layout, color = pendingColor, topLeft = Offset.Zero)
                clipRect(right = size.width * fillFraction.coerceIn(0f, 1f)) {
                    drawText(layout, color = activeColor, shadow = glowShadow, topLeft = Offset.Zero)
                }
            }
    )
}

// 词块式读音（方案 D）：原文在上、读音小字标注在词上方，整块一起点亮
@Composable
internal fun ReadingRubyLyricText(
    line: LyricLine,
    chunks: List<LyricReading>,
    nextTimeMs: Long,
    positionMs: Long,
    isCurrent: Boolean,
    wordByWordEnabled: Boolean,
    fontSize: TextUnit,
    fontWeight: FontWeight,
    activeColor: Color,
    pendingColor: Color,
    widthPx: Int,
    alignment: LyricAlignment,
    modifier: Modifier = Modifier,
) {
    val readingSize = (fontSize.value * LYRIC_READING_SIZE_RATIO).sp
    val readingLineHeight = lyricAuxLineHeight(readingSize)
    val textMeasurer = rememberTextMeasurer()
    val currentTextStyle = LocalTextStyle.current
    val jpWrapStyle = remember(currentTextStyle, fontSize) {
        currentTextStyle.merge(TextStyle(fontSize = fontSize, fontWeight = LYRIC_WRAP_FONT_WEIGHT))
    }
    val readingWrapStyle = remember(currentTextStyle, readingSize, readingLineHeight) {
        currentTextStyle.merge(
            TextStyle(
                fontSize = readingSize,
                fontWeight = FontWeight.Normal,
                lineHeight = readingLineHeight,
            ),
        )
    }
    val gapPx = with(LocalDensity.current) { READING_CHUNK_GAP.roundToPx() }
    val rows = remember(chunks, widthPx, gapPx, jpWrapStyle, readingWrapStyle) {
        if (widthPx <= 0) {
            listOf(chunks)
        } else {
            wrapReadingChunks(chunks, widthPx, gapPx, textMeasurer, jpWrapStyle, readingWrapStyle)
        }
    }
    val timings = remember(line, chunks, nextTimeMs) { lyricReadingChunkTimings(line, chunks, nextTimeMs) }
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = alignment.columnAlignment,
    ) {
        var globalIdx = 0
        rows.forEach { rowChunks ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(READING_CHUNK_GAP, alignment.rowSpacingAlignment),
                verticalAlignment = Alignment.Bottom,
            ) {
                rowChunks.forEach { chunk ->
                    val index = globalIdx++
                    val fillFraction = when {
                        !isCurrent -> 0f
                        !wordByWordEnabled -> 1f
                        else -> timings.getOrNull(index)?.let { timing ->
                            ((positionMs - timing.startMs).toFloat() /
                                (timing.endMs - timing.startMs).coerceAtLeast(1L)).coerceIn(0f, 1f)
                        } ?: 0f
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        if (chunk.reading.isNotEmpty()) {
                            LyricFillText(
                                text = chunk.reading,
                                fillFraction = fillFraction,
                                fontSize = readingSize,
                                fontWeight = FontWeight.Normal,
                                activeColor = activeColor,
                                pendingColor = pendingColor,
                                shadowBlurRadius = READING_SHADOW_BLUR,
                                // 与译文同口径：按字号行高 + 统一间距贴住正文
                                lineHeight = readingLineHeight,
                                modifier = Modifier.padding(bottom = LYRIC_AUX_SPACING),
                            )
                        }
                        LyricFillText(
                            text = chunk.text,
                            fillFraction = fillFraction,
                            fontSize = fontSize,
                            fontWeight = fontWeight,
                            activeColor = activeColor,
                            pendingColor = pendingColor,
                            shadowBlurRadius = WORD_CHAR_SHADOW_BLUR,
                        )
                    }
                }
            }
        }
    }
}

// 整行读音：小字放在主歌词上方，无词块对齐时使用
@Composable
internal fun ReadingLineLyricText(
    reading: String,
    isCurrent: Boolean,
    fontSize: TextUnit,
    activeColor: Color,
    pendingColor: Color,
    alignment: LyricAlignment,
    widthPx: Int,
    modifier: Modifier = Modifier,
) {
    val readingSize = (fontSize.value * LYRIC_READING_SIZE_RATIO).sp
    Text(
        text = reading,
        fontSize = readingSize,
        fontWeight = FontWeight.Normal,
        color = if (isCurrent) activeColor else pendingColor,
        style = if (isCurrent) {
            TextStyle(shadow = Shadow(activeColor.copy(alpha = 0.65f), blurRadius = READING_SHADOW_BLUR))
        } else {
            TextStyle()
        },
        lineHeight = lyricAuxLineHeight(readingSize),
        textAlign = alignment.lineTextAlign,
        softWrap = true,
        modifier = modifier
            .then(
                if (widthPx > 0) {
                    Modifier.width(with(LocalDensity.current) { widthPx.toDp() })
                } else {
                    Modifier.fillMaxWidth()
                }
            )
            .padding(bottom = LYRIC_AUX_SPACING),
    )
}
