package com.yichao.evilgodxu.data.music.playback.aac

import androidx.media3.common.util.ParsableBitArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.AacUtil

/**
 * AAC 的 AudioSpecificConfig。
 * 只接管 AAC-LC（AOT=2）与 1–2 声道；HE-AAC（AOT=5/29）交给系统解码器。
 *
 * 播放链的 csd 是裸 ASC；分析链的 MediaExtractor 有的容器给的是 esds 盒，
 * 两种形态都要能识别。
 */
@UnstableApi
internal class AacSpecificConfig(
    val sampleRate: Int,
    val channelCount: Int,
) {
    companion object {
        private val SUPPORTED_SAMPLE_RATES = setOf(
            7350, 8000, 11025, 12000, 16000, 22050,
            24000, 32000, 44100, 48000, 64000, 88200, 96000,
        )

        fun parse(data: ByteArray): AacSpecificConfig? {
            if (data.isEmpty()) return null
            parseAsc(data)?.let { return it }
            var index = 0
            while (index + 2 < data.size) {
                if (data[index].toInt() and 0xFF != 0x05) {
                    index++
                    continue
                }
                var cursor = index + 1
                var length = 0
                var terminated = false
                while (cursor < data.size) {
                    val value = data[cursor++].toInt() and 0xFF
                    length = (length shl 7) or (value and 0x7F)
                    if (value and 0x80 == 0) {
                        terminated = true
                        break
                    }
                }
                if (terminated && length in 2..(data.size - cursor)) {
                    parseAsc(data.copyOfRange(cursor, cursor + length))?.let { return it }
                }
                index++
            }
            return null
        }

        private fun parseAsc(data: ByteArray): AacSpecificConfig? {
            if (data.size < 2) return null
            val parsed = runCatching {
                AacUtil.parseAudioSpecificConfig(ParsableBitArray(data), true)
            }.getOrNull() ?: return null
            val objectType = parsed.codecs.substringAfterLast('.', "").toIntOrNull() ?: return null
            if (objectType != 2) return null
            if (parsed.channelCount !in 1..2) return null
            if (parsed.sampleRateHz !in SUPPORTED_SAMPLE_RATES) return null
            return AacSpecificConfig(
                sampleRate = parsed.sampleRateHz,
                channelCount = parsed.channelCount,
            )
        }
    }
}
