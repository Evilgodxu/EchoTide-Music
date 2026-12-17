package com.yichao.evilgodxu.data.music.metadata

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * APEv2 标签读写：字段、封面、歌词统一放在文件尾的 APE Tag 中。
 *
 * 只解析尾标签（含可选头部），重写时保留未知条目并把整段标签替换为新的尾标签。
 */
internal object ApeTags {

    class Item(val key: String, val flags: Int, val value: ByteArray)

    class Tag(val items: List<Item>) {
        fun text(key: String): String? {
            val item = items.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: return null
            if (itemType(item.flags) != TYPE_TEXT) return null
            return decodeText(item.value)
        }

        fun findFirst(keys: List<String>): Item? {
            for (key in keys) {
                items.firstOrNull { it.key.equals(key, ignoreCase = true) }?.let { return it }
            }
            return null
        }
    }

    /** 文件头是否 APE 容器；前缀探测只认魔数在开头的情形 */
    fun matches(header: ByteArray): Boolean =
        header.startsWithAscii("MAC ") || header.startsWithAscii("MACF")

    /** 从尾窗解析 APEv2 标签；无标签或结构非法返回 null */
    fun readTag(
        tail: ByteArray?,
        tailOffset: Long,
        readAt: ((Long, Int) -> ByteArray?)?,
    ): Tag? {
        if (tail == null || tail.size < FOOTER_BYTES) return null
        val footer = tail.copyOfRange(tail.size - FOOTER_BYTES, tail.size)
        if (!footer.startsWithAscii(TAG_MAGIC)) return null
        val version = u32(footer, 8)
        if (version !in SUPPORTED_VERSIONS) return null
        val tagSize = u32(footer, 12).toLong() and 0xFFFF_FFFFL
        if (tagSize < FOOTER_BYTES || tagSize > MAX_TAG_BYTES) return null
        val itemCount = u32(footer, 16)
        val fileEnd = tailOffset + tail.size
        val tagStart = fileEnd - tagSize
        val bodyLength = (tagSize - FOOTER_BYTES).toInt()
        val body = if (tagStart >= tailOffset) {
            val from = (tagStart - tailOffset).toInt()
            if (from < 0 || from + bodyLength > tail.size - FOOTER_BYTES) return null
            tail.copyOfRange(from, from + bodyLength)
        } else {
            val reader = readAt ?: return null
            val bytes = reader(tagStart, bodyLength) ?: return null
            if (bytes.size < bodyLength) return null
            bytes.copyOfRange(0, bodyLength)
        }
        val items = parseItems(body, itemCount) ?: return null
        return Tag(items)
    }

    fun readFields(tag: Tag): TrackTagFields? {
        val result = LinkedHashMap<TagField, String>()
        FIELD_ALIASES.forEach { (field, keys) ->
            val item = tag.findFirst(keys) ?: return@forEach
            if (itemType(item.flags) != TYPE_TEXT) return@forEach
            val value = decodeText(item.value) ?: return@forEach
            if (value.isNotBlank()) result[field] = value
        }
        return result.takeIf { it.isNotEmpty() }?.let { values ->
            TrackTagFields.build { values.forEach { (field, value) -> put(field, value) } }
        }
    }

    fun readLyrics(tag: Tag): String? {
        val item = tag.findFirst(LYRICS_KEYS) ?: return null
        if (itemType(item.flags) != TYPE_TEXT) return null
        return decodeText(item.value)?.takeIf { it.isNotBlank() }
    }

    fun readCover(tag: Tag): ByteArray? {
        val item = tag.findFirst(COVER_KEYS) ?: return null
        val value = item.value
        if (value.isEmpty()) return null
        val zero = value.indexOf(0.toByte())
        val image = if (zero in 1 until value.size - 1) {
            value.copyOfRange(zero + 1, value.size)
        } else if (IMAGE_MAGICS.any { value.startsWithBytes(it) }) {
            value
        } else {
            return null
        }
        return image.takeIf { it.isNotEmpty() }
    }

    /** 生成覆盖字段、封面后的重写方案；无有效字段且无封面时只剥除旧标签 */
    fun plan(
        source: TagSource,
        fields: TrackTagFields,
        cover: ByteArray?,
        removeCover: Boolean,
    ): RewritePlan? {
        val fileSize = source.size
        if (fileSize == TagSource.UNKNOWN_SIZE || fileSize < FOOTER_BYTES) return null
        val footer = source.readAt(fileSize - FOOTER_BYTES, FOOTER_BYTES) ?: return null
        if (footer.size < FOOTER_BYTES) return null
        var bodyEnd = fileSize
        var existing: List<Item> = emptyList()
        if (footer.startsWithAscii(TAG_MAGIC)) {
            val version = u32(footer, 8)
            if (version !in SUPPORTED_VERSIONS) return null
            val tagSize = u32(footer, 12).toLong() and 0xFFFF_FFFFL
            if (tagSize < FOOTER_BYTES || tagSize > MAX_TAG_BYTES || tagSize > fileSize) return null
            val itemsStart = fileSize - tagSize
            val flags = u32(footer, 20)
            val hasHeader = (flags ushr 31) and 1 == 1
            var stripStart = itemsStart
            if (hasHeader && itemsStart >= FOOTER_BYTES) {
                val header = source.readAt(itemsStart - FOOTER_BYTES, FOOTER_BYTES)
                if (header != null && header.startsWithAscii(TAG_MAGIC)) {
                    stripStart = itemsStart - FOOTER_BYTES
                }
            }
            bodyEnd = stripStart
            val bodyLength = (tagSize - FOOTER_BYTES).toInt()
            if (bodyLength > 0) {
                val body = source.readAt(itemsStart, bodyLength) ?: return null
                if (body.size < bodyLength) return null
                val count = u32(footer, 16)
                existing = parseItems(body.copyOfRange(0, bodyLength), count) ?: return null
            }
        }
        val items = buildItems(existing, fields, cover, removeCover)
        val tagBytes = if (items.isEmpty()) ByteArray(0) else encodeTag(items)
        return RewritePlan(ByteArray(0), 0L, bodyEnd, tagBytes)
    }

    private fun buildItems(
        existing: List<Item>,
        fields: TrackTagFields,
        cover: ByteArray?,
        removeCover: Boolean,
    ): List<Item> {
        val replacedKeys = HashSet<String>()
        val entries = fields.entries()
        entries.forEach { (field, value) ->
            FIELD_ALIASES[field]?.forEach { replacedKeys += it.uppercase() }
            if (value.isBlank()) return@forEach
        }
        if (cover != null || removeCover) COVER_KEYS.forEach { replacedKeys += it.uppercase() }
        val result = ArrayList<Item>()
        existing.forEach { item ->
            val upper = item.key.uppercase()
            val isRemovedCover = removeCover && item.key.startsWith("Cover Art (", ignoreCase = true)
            if (upper !in replacedKeys && !isRemovedCover) {
                result += Item(item.key, item.flags and 0x6, item.value)
            }
        }
        entries.forEach { (field, value) ->
            if (value.isEmpty()) return@forEach
            val key = FIELD_ALIASES[field]?.firstOrNull() ?: return@forEach
            result += Item(key, 0, value.toByteArray(StandardCharsets.UTF_8))
        }
        if (cover != null && cover.isNotEmpty()) {
            val fileName = if (cover.startsWithBytes(PNG_MAGIC)) "cover.png" else "cover.jpg"
            val prefix = (fileName + "\u0000").toByteArray(StandardCharsets.US_ASCII)
            val value = ByteArray(prefix.size + cover.size)
            prefix.copyInto(value)
            cover.copyInto(value, prefix.size)
            result += Item(COVER_KEYS.first(), TYPE_BINARY shl 1, value)
        }
        return result
    }

    private fun encodeTag(items: List<Item>): ByteArray {
        val body = ByteArrayOutputStream()
        items.forEach { item ->
            val keyBytes = item.key.toByteArray(StandardCharsets.US_ASCII)
            body.write(intLE(item.value.size))
            val itemFlags = (item.flags and 0x6) or 0
            body.write(intLE(itemFlags))
            body.write(keyBytes)
            body.write(0)
            body.write(item.value)
        }
        val bodyBytes = body.toByteArray()
        val total = bodyBytes.size + FOOTER_BYTES
        val out = ByteArrayOutputStream(total)
        out.write(bodyBytes)
        val footer = ByteArray(FOOTER_BYTES)
        TAG_MAGIC.toByteArray(StandardCharsets.US_ASCII).copyInto(footer, 0)
        writeU32(footer, 8, TAG_VERSION)
        writeU32(footer, 12, total)
        writeU32(footer, 16, items.size)
        writeU32(footer, 20, 0)
        out.write(footer)
        return out.toByteArray()
    }

    private fun parseItems(body: ByteArray, count: Int): List<Item>? {
        val items = ArrayList<Item>()
        var p = 0
        while (p < body.size) {
            if (p + ITEM_HEADER_BYTES > body.size) return null
            val size = u32(body, p).toLong() and 0xFFFF_FFFFL
            val flags = u32(body, p + 4)
            p += ITEM_HEADER_BYTES
            val keyStart = p
            while (p < body.size && body[p] != 0.toByte() && p - keyStart <= MAX_KEY_LENGTH) p++
            if (p >= body.size || p == keyStart || p - keyStart > MAX_KEY_LENGTH) return null
            val key = String(body, keyStart, p - keyStart, StandardCharsets.ISO_8859_1)
            p++
            if (size < 0 || size > (body.size - p).toLong()) return null
            val valueLength = size.toInt()
            items += Item(key, flags, body.copyOfRange(p, p + valueLength))
            p += valueLength
            // 条目数只作参考：兼容带填充的标签，读到块尾即止
            if (items.size > MAX_ITEMS) return null
        }
        if (count >= 0 && items.size != count && items.size > count) return null
        return items
    }

    private fun decodeText(bytes: ByteArray): String? {
        var end = bytes.size
        while (end > 0 && bytes[end - 1] == 0.toByte()) end--
        if (end <= 0) return null
        // 多值以 NUL 分隔；文本字段取首个非空值
        var start = 0
        while (start < end) {
            var stop = start
            while (stop < end && bytes[stop] != 0.toByte()) stop++
            if (stop > start) {
                val value = String(bytes, start, stop - start, StandardCharsets.UTF_8)
                if (value.isNotBlank()) return value
            }
            start = stop + 1
        }
        return null
    }

    private fun itemType(flags: Int): Int = (flags ushr 1) and 0x3

    private fun ByteArray.startsWithAscii(value: String): Boolean {
        if (size < value.length) return false
        for (index in value.indices) {
            if (this[index] != value[index].code.toByte()) return false
        }
        return true
    }

    private fun ByteArray.startsWithBytes(magic: ByteArray): Boolean {
        if (size < magic.size) return false
        for (index in magic.indices) {
            if (this[index] != magic[index]) return false
        }
        return true
    }

    private fun u32(bytes: ByteArray, at: Int): Int =
        (bytes[at].toInt() and 0xFF) or
            ((bytes[at + 1].toInt() and 0xFF) shl 8) or
            ((bytes[at + 2].toInt() and 0xFF) shl 16) or
            ((bytes[at + 3].toInt() and 0xFF) shl 24)

    private fun intLE(value: Int): ByteArray = ByteArray(4) { index ->
        (value ushr (index * 8)).toByte()
    }

    private fun writeU32(target: ByteArray, at: Int, value: Int) {
        target[at] = (value and 0xFF).toByte()
        target[at + 1] = ((value ushr 8) and 0xFF).toByte()
        target[at + 2] = ((value ushr 16) and 0xFF).toByte()
        target[at + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private val FIELD_ALIASES: Map<TagField, List<String>> = mapOf(
        TagField.TITLE to listOf("Title"),
        TagField.ARTIST to listOf("Artist"),
        TagField.ALBUM_ARTIST to listOf("Album Artist", "AlbumArtist"),
        TagField.ALBUM to listOf("Album"),
        TagField.DATE to listOf("Year", "Date"),
        TagField.LANGUAGE to listOf("Language"),
        TagField.GENRE to listOf("Genre"),
        TagField.TRACK_NUMBER to listOf("Track"),
        TagField.DISC_NUMBER to listOf("Disc"),
        TagField.LYRICIST to listOf("Lyricist"),
        TagField.COMPOSER to listOf("Composer"),
        TagField.COPYRIGHT to listOf("Copyright"),
        TagField.COMMENT to listOf("Comment"),
        TagField.RATING to listOf("Rating"),
        TagField.REPLAY_GAIN_TRACK_GAIN to listOf("REPLAYGAIN_TRACK_GAIN"),
        TagField.REPLAY_GAIN_TRACK_PEAK to listOf("REPLAYGAIN_TRACK_PEAK"),
        TagField.REPLAY_GAIN_ALBUM_GAIN to listOf("REPLAYGAIN_ALBUM_GAIN"),
        TagField.REPLAY_GAIN_ALBUM_PEAK to listOf("REPLAYGAIN_ALBUM_PEAK"),
        TagField.REPLAY_GAIN_REFERENCE_LOUDNESS to listOf("REPLAYGAIN_REFERENCE_LOUDNESS"),
        TagField.LYRICS to listOf("Lyrics"),
    )

    private val LYRICS_KEYS = listOf("Lyrics", "Unsynced Lyrics")
    private val COVER_KEYS = listOf("Cover Art (Front)")
    private val PNG_MAGIC = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
    private val IMAGE_MAGICS = listOf(
        byteArrayOf(0xFF.toByte(), 0xD8.toByte()),
        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47),
        "GIF8".toByteArray(StandardCharsets.US_ASCII),
        "RIFF".toByteArray(StandardCharsets.US_ASCII),
    )

    private const val TAG_MAGIC = "APETAGEX"
    private const val TAG_VERSION = 2000
    private const val FOOTER_BYTES = 32
    private const val ITEM_HEADER_BYTES = 8
    private const val MAX_KEY_LENGTH = 255
    private const val MAX_ITEMS = 4096
    private const val MAX_TAG_BYTES = 32L * 1024 * 1024
    private const val TYPE_TEXT = 0
    private const val TYPE_BINARY = 1
    private val SUPPORTED_VERSIONS = setOf(1000, 2000)
}