package com.yichao.evilgodxu.data.music.playback.flac

/**
 * FLAC 的 STREAMINFO 参数，来自容器的 csd。
 * 帧内字段可覆盖块长与位深，故这里只作默认值与缓冲上限。
 * 解析失败返回 null，上层据此放弃接管。
 */
internal class FlacSpecificConfig(
    val sampleRate: Int,
    val channelCount: Int,
    val bitsPerSample: Int,
    val minBlockSize: Int,
    val maxBlockSize: Int,
    val totalSamples: Long,
) {
    companion object {
        private const val STREAMINFO_BYTES = 34
        private const val MIN_BLOCK_BYTES = 16
        private const val MAX_BLOCK_BYTES = 65_535
        private const val MIN_SAMPLE_RATE = 1
        private const val MAX_SAMPLE_RATE = 1_048_575
        private const val MIN_CHANNELS = 1
        private const val MAX_CHANNELS = 8
        private const val MIN_BITS_PER_SAMPLE = 4
        private const val MAX_BITS_PER_SAMPLE = 32
        private const val METADATA_HEADER_BYTES = 4
        private const val FLAC_MAGIC = "fLaC"

        /**
         * 接受三种形态：裸 STREAMINFO（34 字节）、带 4 字节元数据块头、以及以 fLaC 开头的完整流头。
         */
        fun parse(data: ByteArray): FlacSpecificConfig? {
            var offset = 0
            if (data.size >= FLAC_MAGIC.length &&
                FLAC_MAGIC.indices.all { data[it] == FLAC_MAGIC[it].code.toByte() }
            ) {
                offset = FLAC_MAGIC.length
            }
            if (data.size - offset >= METADATA_HEADER_BYTES) {
                val type = data[offset].toInt() and 0x7F
                val length = readInt(data, offset + 1, 3)
                if (type == STREAMINFO_BLOCK_TYPE && length == STREAMINFO_BYTES) {
                    offset += METADATA_HEADER_BYTES
                }
            }
            if (data.size - offset < STREAMINFO_BYTES) return null

            val minBlockSize = readInt(data, offset, 2)
            val maxBlockSize = readInt(data, offset + 2, 2)
            val packed = readLong(data, offset + 10)
            val sampleRate = (packed ushr 44).toInt()
            val channelCount = ((packed ushr 41) and 0x7).toInt() + 1
            val bitsPerSample = ((packed ushr 36) and 0x1F).toInt() + 1
            val totalSamples = packed and 0xFFFFFFFFFL

            val valid = sampleRate in MIN_SAMPLE_RATE..MAX_SAMPLE_RATE &&
                channelCount in MIN_CHANNELS..MAX_CHANNELS &&
                bitsPerSample in MIN_BITS_PER_SAMPLE..MAX_BITS_PER_SAMPLE &&
                minBlockSize in MIN_BLOCK_BYTES..MAX_BLOCK_BYTES &&
                maxBlockSize in MIN_BLOCK_BYTES..MAX_BLOCK_BYTES &&
                minBlockSize <= maxBlockSize
            if (!valid) return null

            return FlacSpecificConfig(
                sampleRate = sampleRate,
                channelCount = channelCount,
                bitsPerSample = bitsPerSample,
                minBlockSize = minBlockSize,
                maxBlockSize = maxBlockSize,
                totalSamples = totalSamples,
            )
        }

        private fun readInt(data: ByteArray, offset: Int, length: Int): Int {
            var value = 0
            for (index in 0 until length) {
                value = (value shl 8) or (data[offset + index].toInt() and 0xFF)
            }
            return value
        }

        private fun readLong(data: ByteArray, offset: Int): Long {
            var value = 0L
            for (index in 0 until 8) {
                value = (value shl 8) or (data[offset + index].toLong() and 0xFF)
            }
            return value
        }

        /** 元数据块类型 0 即 STREAMINFO */
        private const val STREAMINFO_BLOCK_TYPE = 0
    }
}
