package com.yichao.evilgodxu.data.music.playback.container

import java.io.ByteArrayOutputStream

/** 构造 RIFF/WAVE 字节，块顺序与填充规则与写入方一致 */
internal object WavFixtures {
    const val WAVE_FORMAT_EXTENSIBLE = 0xFFFE
    const val FLOAT_SUB_FORMAT = 0x0003

    fun riff(vararg chunks: Pair<String, ByteArray>): ByteArray {
        val body = ByteArrayOutputStream()
        body.write("WAVE".toByteArray(Charsets.ISO_8859_1))
        for ((id, data) in chunks) {
            body.write(id.toByteArray(Charsets.ISO_8859_1))
            body.write(le32(data.size.toLong()))
            body.write(data)
            if (data.size and 1 == 1) body.write(0)
        }
        return riffWithBody(body.toByteArray())
    }

    fun riffWithDeclaredDataSize(fmt: ByteArray, payload: ByteArray, declaredSize: Long): ByteArray {
        val body = ByteArrayOutputStream()
        body.write("WAVE".toByteArray(Charsets.ISO_8859_1))
        body.write("fmt ".toByteArray(Charsets.ISO_8859_1))
        body.write(le32(fmt.size.toLong()))
        body.write(fmt)
        body.write("data".toByteArray(Charsets.ISO_8859_1))
        body.write(le32(declaredSize))
        body.write(payload)
        return riffWithBody(body.toByteArray())
    }

    fun riffWithBody(body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray(Charsets.ISO_8859_1))
        out.write(le32(body.size.toLong()))
        out.write(body)
        return out.toByteArray()
    }

    fun fmtChunk(
        tag: Int,
        channels: Int,
        sampleRate: Int,
        bitsPerSample: Int,
        subFormat: Int? = null,
    ): ByteArray {
        val blockAlign = channels * bitsPerSample / 8
        val out = ByteArrayOutputStream()
        out.write(le16(tag))
        out.write(le16(channels))
        out.write(le32(sampleRate.toLong()))
        out.write(le32(sampleRate.toLong() * blockAlign))
        out.write(le16(blockAlign))
        out.write(le16(bitsPerSample))
        if (subFormat != null) {
            out.write(le16(22))
            out.write(le16(bitsPerSample))
            out.write(le32(0))
            out.write(le16(subFormat))
            out.write(ByteArray(14))
        }
        return out.toByteArray()
    }

    fun le16(value: Int): ByteArray =
        byteArrayOf((value and 0xFF).toByte(), ((value shr 8) and 0xFF).toByte())

    fun le32(value: Long): ByteArray = ByteArray(4) { index ->
        ((value shr (8 * index)) and 0xFF).toByte()
    }
}
