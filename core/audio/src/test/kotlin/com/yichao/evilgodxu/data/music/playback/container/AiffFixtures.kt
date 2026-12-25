package com.yichao.evilgodxu.data.music.playback.container

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/** 构造 FORM/AIFF 与 FORM/AIFC 字节，块顺序与填充规则与写入方一致 */
internal object AiffFixtures {

    /** AIFF 采样率为 IEEE 754 80 位扩展精度，大端 */
    fun extended80(sampleRate: Int): ByteArray {
        require(sampleRate > 0)
        val bits = 32 - Integer.numberOfLeadingZeros(sampleRate)
        val exponent = (bits - 1) + 16383
        val mantissa = sampleRate.toLong() shl (64 - bits)
        val out = ByteArray(10)
        out[0] = ((exponent shr 8) and 0x7F).toByte()
        out[1] = (exponent and 0xFF).toByte()
        for (i in 0 until 8) {
            out[2 + i] = (mantissa ushr (56 - i * 8)).toByte()
        }
        return out
    }

    fun commChunk(
        channels: Int = 2,
        sampleFrames: Int,
        sampleRate: Int = 48_000,
        bitsPerSample: Int = 16,
        compression: String? = null,
        compressionName: String = "none",
    ): ByteArray {
        val out = ByteArrayOutputStream()
        out.write((channels shr 8) and 0xFF)
        out.write(channels and 0xFF)
        out.write((sampleFrames ushr 24) and 0xFF)
        out.write((sampleFrames ushr 16) and 0xFF)
        out.write((sampleFrames ushr 8) and 0xFF)
        out.write(sampleFrames and 0xFF)
        out.write((bitsPerSample shr 8) and 0xFF)
        out.write(bitsPerSample and 0xFF)
        out.write(extended80(sampleRate))
        if (compression != null) {
            out.write(compression.toByteArray(StandardCharsets.US_ASCII))
            val name = compressionName.toByteArray(StandardCharsets.US_ASCII)
            out.write(name.size)
            out.write(name)
        }
        return chunk("COMM", out.toByteArray())
    }

    fun ssndChunk(audio: ByteArray, offset: Int = 0, blockSize: Int = 0): ByteArray {
        val out = ByteArrayOutputStream()
        out.writeIntBe(offset)
        out.writeIntBe(blockSize)
        out.write(ByteArray(offset))
        out.write(audio)
        return chunk("SSND", out.toByteArray())
    }

    fun textChunk(id: String, text: String): ByteArray =
        chunk(id, text.toByteArray(StandardCharsets.UTF_8))

    fun chunk(id: String, body: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(id.toByteArray(StandardCharsets.US_ASCII))
        out.writeIntBe(body.size)
        out.write(body)
        if (body.size and 1 != 0) out.write(0)
        return out.toByteArray()
    }

    fun aiff(vararg chunks: ByteArray, formType: String = "AIFF"): ByteArray = file(formType, *chunks)

    fun aifc(vararg chunks: ByteArray): ByteArray = file("AIFC", *chunks)

    private fun file(formType: String, vararg chunks: ByteArray): ByteArray {
        val body = ByteArrayOutputStream()
        body.write(formType.toByteArray(StandardCharsets.US_ASCII))
        chunks.forEach(body::write)
        val out = ByteArrayOutputStream()
        out.write("FORM".toByteArray(StandardCharsets.US_ASCII))
        out.writeIntBe(body.size())
        out.write(body.toByteArray())
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.writeIntBe(value: Int) {
        write((value ushr 24) and 0xFF)
        write((value ushr 16) and 0xFF)
        write((value ushr 8) and 0xFF)
        write(value and 0xFF)
    }
}