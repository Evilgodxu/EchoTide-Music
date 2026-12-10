package com.yichao.evilgodxu.data.music.playback.opus

/**
 * OpusHead 里解码需要的字段。
 *
 * 解码核固定输出 48 kHz，所以不关心原始采样率；容器层用 preSkip 与 outputGain。
 * 只接映射族 0/1 的单流 1–2 声道；多流映射交给系统解码器。
 */
internal data class OpusSpecificConfig(
    val channelCount: Int,
    val preSkip: Int,
    val outputGainQ8: Int,
    val mappingFamily: Int,
    val streamCount: Int,
    val coupledCount: Int,
) {

    companion object {

        private const val HEADER_LENGTH = 19

        /** 解析失败或超出支持范围返回 null */
        fun parse(csd: ByteArray): OpusSpecificConfig? {
            if (csd.size < HEADER_LENGTH) return null
            if (csd[0] != 'O'.code.toByte() || csd[1] != 'p'.code.toByte() ||
                csd[2] != 'u'.code.toByte() || csd[3] != 's'.code.toByte() ||
                csd[4] != 'H'.code.toByte() || csd[5] != 'e'.code.toByte() ||
                csd[6] != 'a'.code.toByte() || csd[7] != 'd'.code.toByte()
            ) {
                return null
            }
            val version = csd[8].toInt() and 0xFF
            if (version and 0xF0 != 0) return null
            val channelCount = csd[9].toInt() and 0xFF
            if (channelCount !in 1..2) return null
            val preSkip = (csd[10].toInt() and 0xFF) or ((csd[11].toInt() and 0xFF) shl 8)
            val outputGain = (csd[16].toInt() and 0xFF) or ((csd[17].toInt() and 0xFF) shl 8)
            val mappingFamily = csd[18].toInt() and 0xFF
            if (mappingFamily == 0) {
                return OpusSpecificConfig(
                    channelCount = channelCount,
                    preSkip = preSkip,
                    outputGainQ8 = outputGain.toShort().toInt(),
                    mappingFamily = 0,
                    streamCount = 1,
                    coupledCount = channelCount - 1,
                )
            }
            if (mappingFamily != 1) return null
            if (csd.size < HEADER_LENGTH + 2 + channelCount) return null
            val streamCount = csd[19].toInt() and 0xFF
            val coupledCount = csd[20].toInt() and 0xFF
            if (streamCount != 1 || coupledCount != channelCount - 1) return null
            for (i in 0 until channelCount) {
                if ((csd[HEADER_LENGTH + 2 + i].toInt() and 0xFF) != i) return null
            }
            return OpusSpecificConfig(
                channelCount = channelCount,
                preSkip = preSkip,
                outputGainQ8 = outputGain.toShort().toInt(),
                mappingFamily = 1,
                streamCount = streamCount,
                coupledCount = coupledCount,
            )
        }
    }
}
