package com.yichao.evilgodxu.data.music.metadata

import android.content.Context
import java.io.InputStream
import java.io.PushbackInputStream
import java.nio.charset.StandardCharsets

/**
 * 容器内嵌封面自解析：ID3v2 的 APIC、FLAC 的 PICTURE 块、MP4 的 covr。
 *
 * 走这条路就绕开了 MediaMetadataRetriever——真机实测它的有效并发只有 1.5，
 * 单首封面要 33ms（其中约 15ms 花在 MMR 与平台解析上），而自解析只要 1–2ms。
 * 只在「确定命中」时返回字节：容器不认识、版本不认识、结构异常一律返回 null，
 * 交回原来的 MMR 链路，不猜也不降级。WAV/RIFF 仍走 LosslessContainerTags。
 */
internal object ContainerCoverReader {

    // 头部探测
    private const val PROBE_BYTES = 12

    // ID3 标签整体上限，超出视为异常
    private const val ID3_TAG_CAP = 8 * 1024 * 1024

    // 封面字节上限
    private const val COVER_CAP = 8 * 1024 * 1024

    // FLAC 元数据块：类型 6 即图片块
    private const val FLAC_PICTURE_BLOCK = 6

    /** 读内嵌封面原始字节；不识别或没有返回 null，须在 IO 线程 */
    fun read(context: Context, path: String, audioUri: String): ByteArray? = runCatching {
        val raw = LocalAudioSource.open(context, path, audioUri) ?: return null
        PushbackInputStream(raw.buffered(BUFFER_BYTES), PROBE_BYTES).use { stream ->
            val probe = ByteArray(PROBE_BYTES)
            val read = stream.readFully(probe, PROBE_BYTES)
            if (read < 8) return null
            stream.unread(probe, 0, read)
            when {
                probe.startsWithAscii("ID3") -> readId3(stream)
                probe.startsWithAscii("fLaC") -> readFlac(stream)
                probe.startsWithAscii("MAC ") || probe.startsWithAscii("MACF") -> readApe(context, path, audioUri)
                // MP4 家族：ftyp 在偏移 4
                probe.startsWithAscii("ftyp", 4) -> readMp4(context, path, audioUri)
                else -> null
            }
        }
    }.getOrNull()

    // ID3v2：读出整段标签交给既有帧遍历，APIC 的字段解析那侧已经实现
    private fun readId3(stream: InputStream): ByteArray? {
        val header = ByteArray(ID3_HEADER_BYTES)
        if (stream.readFully(header, ID3_HEADER_BYTES) < ID3_HEADER_BYTES) return null
        if (!header.startsWithAscii("ID3")) return null
        val version = header[3].toInt() and 0xFF
        if (version !in 3..4) return null
        val size = syncsafe(header, 6)
        if (size <= 0 || size > ID3_TAG_CAP) return null
        val body = ByteArray(size)
        if (stream.readFully(body, size) < size) return null
        val tag = ByteArray(ID3_HEADER_BYTES + size)
        header.copyInto(tag)
        body.copyInto(tag, ID3_HEADER_BYTES)
        return Id3v2Tag.readApic(tag, 0)?.takeIf { it.isNotEmpty() && it.size <= COVER_CAP }
    }

    // FLAC：逐块跳过，遇到类型 6 取载荷
    private fun readFlac(stream: InputStream): ByteArray? {
        val magic = ByteArray(4)
        if (stream.readFully(magic, 4) < 4 || !magic.startsWithAscii("fLaC")) return null
        while (true) {
            val header = ByteArray(4)
            if (stream.readFully(header, 4) < 4) return null
            val last = header[0].toInt() and 0x80 != 0
            val type = header[0].toInt() and 0x7F
            val length = ((header[1].toInt() and 0xFF) shl 16) or
                ((header[2].toInt() and 0xFF) shl 8) or
                (header[3].toInt() and 0xFF)
            if (type == FLAC_PICTURE_BLOCK) {
                if (length <= 0 || length > COVER_CAP) return null
                val block = ByteArray(length)
                if (stream.readFully(block, length) < length) return null
                return flacPictureData(block)
            }
            if (!stream.skipFully(length.toLong())) return null
            if (last) return null
        }
    }

    // 图片块：类型4 + mime + 描述 + 宽高深色数各4 + 数据长度4 + 数据
    private fun flacPictureData(block: ByteArray): ByteArray? {
        var p = 4
        if (p + 4 > block.size) return null
        val mimeLength = int32(block, p)
        if (mimeLength < 0) return null
        p += 4 + mimeLength
        if (p + 4 > block.size) return null
        val descriptionLength = int32(block, p)
        if (descriptionLength < 0) return null
        p += 4 + descriptionLength
        // 宽、高、色深、索引色数各 4 字节
        p += 16
        if (p + 4 > block.size) return null
        val dataLength = int32(block, p)
        p += 4
        if (dataLength <= 0 || p + dataLength > block.size) return null
        return block.copyOfRange(p, p + dataLength)
    }

    // APEv2：尾标签里取 Cover Art (Front)
    private fun readApe(context: Context, path: String, audioUri: String): ByteArray? {
        val tail = LocalAudioSource.tail(context, path, audioUri, APE_TAIL_CAP) ?: return null
        val tag = ApeTags.readTag(tail.first, tail.second) { offset, count ->
            LocalAudioSource.read(context, path, audioUri, offset, count)
        } ?: return null
        return ApeTags.readCover(tag)?.takeIf { it.size <= COVER_CAP }
    }
    private fun readMp4(context: Context, path: String, audioUri: String): ByteArray? {
        val size = LocalAudioSource.size(context, path, audioUri) ?: return null
        return Mp4TagReader.readCover(size) { offset, count ->
            LocalAudioSource.read(context, path, audioUri, offset, count)
        }?.takeIf { it.isNotEmpty() && it.size <= COVER_CAP }
    }

    private fun syncsafe(bytes: ByteArray, at: Int): Int =
        ((bytes[at].toInt() and 0x7F) shl 21) or
            ((bytes[at + 1].toInt() and 0x7F) shl 14) or
            ((bytes[at + 2].toInt() and 0x7F) shl 7) or
            (bytes[at + 3].toInt() and 0x7F)

    private fun int32(bytes: ByteArray, at: Int): Int =
        ((bytes[at].toInt() and 0xFF) shl 24) or
            ((bytes[at + 1].toInt() and 0xFF) shl 16) or
            ((bytes[at + 2].toInt() and 0xFF) shl 8) or
            (bytes[at + 3].toInt() and 0xFF)

    private fun ByteArray.startsWithAscii(value: String, at: Int = 0): Boolean {
        if (size < at + value.length) return false
        return String(this, at, value.length, StandardCharsets.ISO_8859_1) == value
    }

    /** 读满 count 字节，返回实际读到的字节数 */
    private fun InputStream.readFully(target: ByteArray, count: Int): Int {
        var total = 0
        while (total < count) {
            val read = read(target, total, count - total)
            if (read < 0) break
            total += read
        }
        return total
    }

    private fun InputStream.skipFully(count: Long): Boolean {
        var skipped = 0L
        while (skipped < count) {
            val step = skip(count - skipped)
            if (step <= 0) return false
            skipped += step
        }
        return true
    }

    private const val ID3_HEADER_BYTES = 10
    private const val APE_TAIL_CAP = 2 * 1024 * 1024
    private const val BUFFER_BYTES = 64 * 1024
}
