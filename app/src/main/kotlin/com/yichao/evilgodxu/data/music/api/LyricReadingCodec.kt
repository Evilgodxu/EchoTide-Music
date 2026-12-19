package com.yichao.evilgodxu.data.music.api

import com.yichao.evilgodxu.data.music.model.LyricLine
import com.yichao.evilgodxu.data.music.model.LyricReading

// 读音块 [rd]：整行读音直接写文本，词块读音写「原文=读音|原文=读音」
// 原文与读音里的 =、|、\ 用反斜杠转义

/** [rd] 解析结果；readings 非空时优先于整行 reading */
internal data class ReadingContent(
    val reading: String? = null,
    val readings: List<LyricReading> = emptyList(),
)

// 无有效读音时的统一空结果
private val EMPTY_READING = ReadingContent()

// 空内容、与原文相同或只剩空块，都视为无读音
internal fun parseReadingBlock(text: String, payload: String?): ReadingContent {
    val raw = payload?.trim().orEmpty()
    if (raw.isEmpty()) return EMPTY_READING
    if (!raw.containsUnescaped(READING_PAIR_SEP)) {
        val whole = unescapeReading(raw).trim()
        return if (whole.isEmpty() || whole == text) EMPTY_READING else ReadingContent(reading = whole)
    }
    val segments = raw.splitUnescaped(READING_CHUNK_SEP)
    val pairs = segments.map { segment ->
        val eq = segment.indexOfUnescaped(READING_PAIR_SEP)
        if (eq < 0) return@map null
        val original = unescapeReading(segment.substring(0, eq)).trim()
        val reading = unescapeReading(segment.substring(eq + 1)).trim()
        original.takeIf { it.isNotEmpty() }?.let { it to reading }
    }
    val valid = pairs.filterNotNull()
    // 原文片段必须按顺序出现在正文里，否则降级为整行读音，避免错位注音
    if (valid.size != pairs.size || !coversInOrder(text, valid.map { it.first })) {
        val fallback = valid.map { it.second }.filter { it.isNotEmpty() }.joinToString(" ").trim()
        return if (fallback.isEmpty() || fallback == text) EMPTY_READING else ReadingContent(reading = fallback)
    }
    // 等号后为空或读音与原文相同的块视为未填
    val effective = valid
        .filter { it.second.isNotEmpty() && it.second != it.first }
        .map { LyricReading(text = it.first, reading = it.second) }
    return if (effective.isEmpty()) EMPTY_READING else ReadingContent(readings = effective)
}

// 词块原文按顺序在正文中找得到即可，之间允许未注音的间隙
private fun coversInOrder(text: String, parts: List<String>): Boolean {
    var cursor = 0
    parts.forEach { part ->
        val start = text.indexOf(part, cursor)
        if (start < 0) return false
        cursor = start + part.length
    }
    return true
}

// 去空白并丢弃无效块；readings 与 reading 只保留一种
internal fun LyricLine.normalizedReading(): LyricLine {
    val chunks = readings
        .map { LyricReading(it.text.trim(), it.reading.trim()) }
        .filter { it.text.isNotEmpty() && it.reading.isNotEmpty() && it.reading != it.text }
    val whole = reading?.trim()?.takeIf { it.isNotEmpty() && it != text }
    return if (chunks.isEmpty()) {
        copy(reading = whole, readings = emptyList())
    } else {
        copy(reading = null, readings = chunks)
    }
}

// 展示用词块：把读音词块之间未注音的原文补成无读音块，保证覆盖整行
internal fun readingDisplayChunks(line: LyricLine): List<LyricReading> {
    if (line.readings.isEmpty() || line.text.isEmpty()) return emptyList()
    val chunks = mutableListOf<LyricReading>()
    var cursor = 0
    line.readings.forEach { chunk ->
        if (chunk.text.isEmpty()) return@forEach
        val start = line.text.indexOf(chunk.text, cursor)
        if (start < 0) return@forEach
        if (start > cursor) chunks += LyricReading(line.text.substring(cursor, start), "")
        chunks += chunk
        cursor = start + chunk.text.length
    }
    if (cursor < line.text.length) chunks += LyricReading(line.text.substring(cursor), "")
    // 一块都对不上时返回空，由整行读音兜底
    return chunks.takeIf { list -> list.any { it.reading.isNotEmpty() } }.orEmpty()
}

// 序列化为 [rd] 内容；无有效读音返回 null
internal fun encodeReadingBlock(line: LyricLine): String? {
    val chunks = line.readings
        .map { LyricReading(it.text.trim(), it.reading.trim()) }
        .filter { it.text.isNotEmpty() && it.reading.isNotEmpty() && it.reading != it.text }
    if (chunks.isNotEmpty()) {
        return chunks.joinToString(READING_CHUNK_SEP.toString()) { chunk ->
            "${escapeReading(chunk.text)}$READING_PAIR_SEP${escapeReading(chunk.reading)}"
        }
    }
    val whole = line.reading?.trim()?.takeIf { it.isNotEmpty() && it != line.text } ?: return null
    return escapeReading(whole)
}

// 原文字段改动后保留读音：词块对不上新正文时降级为整行读音
internal fun reconcileReading(line: LyricLine, newText: String): LyricLine {
    if (line.reading == null && line.readings.isEmpty()) return line.copy(text = newText)
    val content = parseReadingBlock(newText, encodeReadingBlock(line))
    return line.copy(text = newText, reading = content.reading, readings = content.readings)
}

// 编辑态预填：已有词块带出原文与等号，整行读音原样给出；
// 没有读音时，能按假名/汉字切块就预填「原文=」，否则直接给原文方便手改
internal fun readingEditorDraft(line: LyricLine): String {
    val chunks = readingDisplayChunks(line)
    if (chunks.isNotEmpty()) {
        return chunks.joinToString(READING_CHUNK_SEP.toString()) { chunk ->
            val reading = chunk.reading.takeIf { it.isNotEmpty() }?.let(::escapeReading).orEmpty()
            "${escapeReading(chunk.text)}$READING_PAIR_SEP$reading"
        }
    }
    line.reading?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    val parts = defaultReadingChunks(line.text) ?: return line.text
    return parts.joinToString(READING_CHUNK_SEP.toString()) { "${escapeReading(it)}$READING_PAIR_SEP" }
}

// 自动切块仅处理含假名的行：汉字开始新块，平假名后接片假名也断开
// 中文、英文等没有可靠切分线索，返回 null 让编辑态直接给原文
internal fun defaultReadingChunks(text: String): List<String>? {
    val hasKana = text.any {
        val script = it.readingScript()
        script == KANA_SCRIPT_HIRAGANA || script == KANA_SCRIPT_KATAKANA
    }
    if (text.isEmpty() || !hasKana) return null
    val chunks = mutableListOf<String>()
    val current = StringBuilder()
    var prevScript = KANA_SCRIPT_NONE
    text.forEach { ch ->
        val script = ch.readingScript()
        val boundary = current.isNotEmpty() && (
            (script == KANA_SCRIPT_KANJI && prevScript != KANA_SCRIPT_KANJI) ||
                (script == KANA_SCRIPT_KATAKANA && prevScript == KANA_SCRIPT_HIRAGANA)
        )
        if (boundary) {
            chunks += current.toString()
            current.clear()
        }
        current.append(ch)
        if (script != KANA_SCRIPT_NONE) prevScript = script
    }
    if (current.isNotEmpty()) chunks += current.toString()
    return chunks.filter { it.isNotBlank() }
}

private const val KANA_SCRIPT_NONE = 0
private const val KANA_SCRIPT_HIRAGANA = 1
private const val KANA_SCRIPT_KATAKANA = 2
private const val KANA_SCRIPT_KANJI = 3

private fun Char.readingScript(): Int = when {
    this == 'ー' || this == '・' -> KANA_SCRIPT_NONE
    this in '\u3040'..'\u309F' -> KANA_SCRIPT_HIRAGANA
    this in '\u30A1'..'\u30FA' -> KANA_SCRIPT_KATAKANA
    this in '\u4E00'..'\u9FFF' || this in '\u3400'..'\u4DBF' -> KANA_SCRIPT_KANJI
    else -> KANA_SCRIPT_NONE
}

private const val READING_PAIR_SEP = '='
private const val READING_CHUNK_SEP = '|'

private fun String.containsUnescaped(target: Char): Boolean = indexOfUnescaped(target) >= 0

private fun String.indexOfUnescaped(target: Char): Int {
    var escaped = false
    for (i in indices) {
        val ch = this[i]
        when {
            escaped -> escaped = false
            ch == '\\' -> escaped = true
            ch == target -> return i
        }
    }
    return -1
}

private fun String.splitUnescaped(separator: Char): List<String> {
    val parts = mutableListOf<String>()
    var start = 0
    var escaped = false
    for (i in indices) {
        val ch = this[i]
        when {
            escaped -> escaped = false
            ch == '\\' -> escaped = true
            ch == separator -> {
                parts += substring(start, i)
                start = i + 1
            }
        }
    }
    parts += substring(start)
    return parts
}

private fun unescapeReading(raw: String): String {
    if ('\\' !in raw) return raw
    val out = StringBuilder(raw.length)
    var escaped = false
    raw.forEach { ch ->
        when {
            escaped -> {
                out.append(ch)
                escaped = false
            }
            ch == '\\' -> escaped = true
            else -> out.append(ch)
        }
    }
    if (escaped) out.append('\\')
    return out.toString()
}

private fun escapeReading(raw: String): String {
    if (raw.none { it == '\\' || it == READING_PAIR_SEP || it == READING_CHUNK_SEP }) return raw
    return buildString(raw.length) {
        raw.forEach { ch ->
            if (ch == '\\' || ch == READING_PAIR_SEP || ch == READING_CHUNK_SEP) append('\\')
            append(ch)
        }
    }
}