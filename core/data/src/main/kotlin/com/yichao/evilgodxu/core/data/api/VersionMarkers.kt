package com.yichao.evilgodxu.core.data.api

// 版本标记归一化：搜索排序与歌词/封面候选匹配共用
enum class TrackVersionKind(val queryTerm: String) {
    REMIX("Remix"),
    DJ("DJ版"),
    LIVE("Live"),
    COVER("翻唱"),
    INSTRUMENTAL("伴奏"),
    ACOUSTIC("弹唱"),
    PIANO("钢琴版"),
    GUITAR("吉他版"),
    FEMALE("女声版"),
    MALE("男声版"),
    CHILD("童声版"),
    SPED_UP("Sped Up"),
    SLOWED("Slowed"),
    NIGHTCORE("Nightcore"),
    EIGHT_D("8D"),
    OTHER(""),
}

private val CJK_VERSION_MARKERS = linkedMapOf(
    "深情版" to TrackVersionKind.OTHER,
    "女声版" to TrackVersionKind.FEMALE,
    "男声版" to TrackVersionKind.MALE,
    "童声" to TrackVersionKind.CHILD,
    "翻唱" to TrackVersionKind.COVER,
    "现场" to TrackVersionKind.LIVE,
    "弹唱" to TrackVersionKind.ACOUSTIC,
    "伴奏" to TrackVersionKind.INSTRUMENTAL,
    "演唱会" to TrackVersionKind.LIVE,
    "钢琴" to TrackVersionKind.PIANO,
    "吉他" to TrackVersionKind.GUITAR,
    "纯音乐" to TrackVersionKind.INSTRUMENTAL,
    "dj版" to TrackVersionKind.DJ,
    "live版" to TrackVersionKind.LIVE,
    "重唱" to TrackVersionKind.OTHER,
)

private val LATIN_VERSION_MARKER_PATTERN =
    Regex("""\b(live|remix|cover|acoustic|instrumental|karaoke|sped\s*up|slowed|nightcore|8d|dj|version|ver\.?|edit)\b""")

private val TRAILING_LATIN_VERSION_PATTERN =
    Regex("""\b(live|remix|cover|acoustic|instrumental|karaoke|sped\s*up|slowed|nightcore|8d|dj|version|ver\.?|edit)\s*$""")

private val BRACKET_GROUP_PATTERN = Regex("""[\(（\[【{]([^\)）\]】}]*)[\)）\]】}]""")

private val TITLE_DASH_PATTERN = Regex("""\s+[-–—]\s+""")

private val COVER_PREFIX_PATTERN = Regex("""^(?:翻唱|cover)\s*[:：\-]\s*""", RegexOption.IGNORE_CASE)

private val NON_WORD_PATTERN = Regex("""[^\p{L}\p{N}]+""")

private val TRAILING_SEPARATORS = charArrayOf(' ', '-', '–', '—', '_', ':', '：')

// 只看括号内、连接符后缀与标题末尾，避免把 Live Forever 这类正标题误判成版本标注
fun versionKindsOf(title: String): Set<TrackVersionKind> {
    val lower = title.lowercase().trim()
    if (lower.isEmpty()) return emptySet()
    val kinds = mutableSetOf<TrackVersionKind>()
    BRACKET_GROUP_PATTERN.findAll(lower).forEach { kinds += kindsInText(it.groupValues[1]) }
    TITLE_DASH_PATTERN.find(lower)?.let { kinds += kindsInText(lower.substring(it.range.last + 1)) }
    TRAILING_LATIN_VERSION_PATTERN.find(lower)?.let { kinds += kindOfLatinMarker(it.groupValues[1]) }
    CJK_VERSION_MARKERS.entries.firstOrNull { lower.endsWith(it.key) }?.let { kinds += it.value }
    return kinds
}

fun versionSearchTerms(title: String): List<String> =
    versionKindsOf(title).map { it.queryTerm }.filter { it.isNotBlank() }.distinct()

// 去掉括号备注、尾部版本词与「翻唱：」前缀后的核心歌名
fun coreTitleOf(title: String): String {
    val trimmed = title.trim()
    if (trimmed.isEmpty()) return ""
    val withoutBrackets = BRACKET_GROUP_PATTERN.replace(trimmed, " ").trim()
    val source = withoutBrackets.ifBlank { trimmed }
    val dashParts = source.split(TITLE_DASH_PATTERN).map { it.trim() }.filter { it.isNotEmpty() }
    val coreParts = if (dashParts.size > 1 && isVersionOnly(dashParts.last())) dashParts.dropLast(1) else dashParts
    return stripTrailingVersionMarker(coreParts.joinToString(" ").ifBlank { source })
}

fun stripTrailingVersionMarker(raw: String): String {
    var text = COVER_PREFIX_PATTERN.replace(raw.trim(), "").trimEnd(*TRAILING_SEPARATORS)
    var changed = true
    while (changed && text.isNotEmpty()) {
        changed = false
        val lower = text.lowercase()
        val cjk = CJK_VERSION_MARKERS.keys.firstOrNull { lower.endsWith(it) }
        if (cjk != null && text.length > cjk.length) {
            text = text.dropLast(cjk.length).trimEnd(*TRAILING_SEPARATORS)
            changed = true
            continue
        }
        val latin = TRAILING_LATIN_VERSION_PATTERN.find(lower)
        if (latin != null && latin.range.first > 0) {
            text = text.substring(0, latin.range.first).trimEnd(*TRAILING_SEPARATORS)
            changed = true
        }
    }
    return text
}

private fun isVersionOnly(text: String): Boolean {
    var rest = text.lowercase()
    CJK_VERSION_MARKERS.keys.forEach { rest = rest.replace(it, " ") }
    rest = LATIN_VERSION_MARKER_PATTERN.replace(rest, " ")
    return rest.replace(NON_WORD_PATTERN, "").isEmpty() && versionKindsOf(text).isNotEmpty()
}

private fun kindsInText(text: String): Set<TrackVersionKind> {
    val kinds = mutableSetOf<TrackVersionKind>()
    CJK_VERSION_MARKERS.forEach { (marker, kind) -> if (text.contains(marker)) kinds += kind }
    LATIN_VERSION_MARKER_PATTERN.findAll(text).forEach { kinds += kindOfLatinMarker(it.groupValues[1]) }
    return kinds
}

private fun kindOfLatinMarker(marker: String): TrackVersionKind =
    when (marker.replace(Regex("""\s+"""), "")) {
        "live" -> TrackVersionKind.LIVE
        "remix" -> TrackVersionKind.REMIX
        "cover" -> TrackVersionKind.COVER
        "acoustic" -> TrackVersionKind.ACOUSTIC
        "instrumental", "karaoke" -> TrackVersionKind.INSTRUMENTAL
        "spedup" -> TrackVersionKind.SPED_UP
        "slowed" -> TrackVersionKind.SLOWED
        "nightcore" -> TrackVersionKind.NIGHTCORE
        "8d" -> TrackVersionKind.EIGHT_D
        "dj" -> TrackVersionKind.DJ
        else -> TrackVersionKind.OTHER
    }