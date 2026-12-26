package com.yichao.evilgodxu.core.audio.mp4

import com.yichao.evilgodxu.core.audio.container.AacStreamFormat
import com.yichao.evilgodxu.core.audio.container.AlacStreamFormat
import com.yichao.evilgodxu.core.audio.container.AudioStreamFormat
import com.yichao.evilgodxu.core.audio.container.DemuxException
import com.yichao.evilgodxu.core.audio.stream.PlausibleSampleRate
import com.yichao.evilgodxu.core.audio.stream.bitDepth

/** MP4 音频样本入口（stsd）解析：mp4a/esds 与 alac cookie */
object Mp4Codec {

    private const val MP4A_ENTRY_HEADER_BYTES = 36
    private const val ALAC_COOKIE_BYTES = 24

    private val AAC_SAMPLE_RATES = intArrayOf(
        96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000,
        22_050, 16_000, 12_000, 11_025, 8_000, 7_350,
    )

    // Media3 AacUtil channel configuration table，-1 表示非法
    private val AAC_CHANNEL_COUNTS = intArrayOf(
        0, 1, 2, 3, 4, 5, 6, 8, -1, -1, -1, 7, 8, -1, 8, -1,
    )

    /**
     * 解析 stsd 的首个样本入口。返回 null 表示加密或不支持的编码，交给后备提取器。
     * 已识别入口但描述结构损坏时抛 [DemuxException.MalformedContainer]。
     */
    fun parseFirstEntry(data: ByteArray, stsd: Mp4Box): AudioStreamFormat? {
        val cursor = Mp4Cursor(data, stsd.payloadStart, stsd.end)
        cursor.skip(4) // version/flags
        val entryCount = cursor.u32()
        if (entryCount <= 0L) return null
        var offset = cursor.position
        while (offset < stsd.end) {
            val entry = readBox(data, offset, stsd.end)
            if (entry.type == Mp4Type.mp4a) {
                return parseMp4a(data, entry)
            }
            if (entry.type == Mp4Type.alac) {
                return parseAlac(data, entry)
            }
            offset = entry.end
        }
        return null
    }

    private fun parseMp4a(data: ByteArray, entry: Mp4Box): AacStreamFormat? {
        if (entry.size < MP4A_ENTRY_HEADER_BYTES) {
            malformedBox("mp4a 样本入口过短：${entry.size}")
        }
        var offset = entry.start + MP4A_ENTRY_HEADER_BYTES
        while (offset < entry.end) {
            val child = readBox(data, offset, entry.end)
            when (child.type) {
                Mp4Type.sinf -> return null
                Mp4Type.esds -> {
                    val result = parseEsds(data, child) ?: return null
                    return result
                }

                else -> Unit
            }
            offset = child.end
        }
        return null
    }

    private fun parseEsds(data: ByteArray, box: Mp4Box): AacStreamFormat? {
        val cursor = Mp4Cursor(data, box.payloadStart, box.end)
        cursor.skip(4) // version/flags
        if (cursor.u8() != 0x03) malformedBox("esds 缺少 ES_Descriptor")
        skipDescriptorSize(cursor)
        cursor.skip(2) // ES_ID
        val flags = cursor.u8()
        if ((flags and 0x80) != 0) cursor.skip(2)
        if ((flags and 0x40) != 0) {
            val urlLength = cursor.u8()
            cursor.skip(urlLength)
        }
        if ((flags and 0x20) != 0) cursor.skip(2)
        if (cursor.u8() != 0x04) malformedBox("esds 缺少 DecoderConfigDescriptor")
        skipDescriptorSize(cursor)
        val objectTypeIndication = cursor.u8()
        if (!isAacObjectTypeIndication(objectTypeIndication)) return null
        cursor.skip(1) // streamType/upstream/reserved
        cursor.skip(3) // bufferSizeDB
        cursor.skip(4) // maxBitrate
        cursor.skip(4) // avgBitrate
        if (cursor.u8() != 0x05) malformedBox("esds 缺少 DecoderSpecificInfo")
        val dsiSize = readDescriptorSize(cursor)
        val asc = cursor.readBytes(dsiSize)
        return parseAudioSpecificConfig(asc)
    }

    private fun isAacObjectTypeIndication(value: Int): Boolean =
        value == 0x40 || value == 0x66 || value == 0x67 || value == 0x68

    fun parseAudioSpecificConfig(asc: ByteArray): AacStreamFormat {
        if (asc.isEmpty()) malformedBox("AudioSpecificConfig 为空")
        val reader = MsbBitReader(asc)
        val audioObjectType = readAudioObjectType(reader)
        val samplingFrequencyIndex = reader.readBits(4)
        val sampleRate = samplingFrequencyFor(reader, samplingFrequencyIndex)
        val channelConfiguration = reader.readBits(4)
        var effectiveObjectType = audioObjectType
        var effectiveSampleRate = sampleRate
        var effectiveChannelConfiguration = channelConfiguration
        if (audioObjectType == AUDIO_OBJECT_TYPE_SBR || audioObjectType == AUDIO_OBJECT_TYPE_PS) {
            val extensionIndex = reader.readBits(4)
            effectiveSampleRate = samplingFrequencyFor(reader, extensionIndex)
            effectiveObjectType = readAudioObjectType(reader)
            if (effectiveObjectType == AUDIO_OBJECT_TYPE_ER_BSAC) {
                effectiveChannelConfiguration = reader.readBits(4)
            }
        }
        if (effectiveChannelConfiguration !in AAC_CHANNEL_COUNTS.indices) {
            malformedBox("AudioSpecificConfig 声道配置非法：$effectiveChannelConfiguration")
        }
        val channelCount = AAC_CHANNEL_COUNTS[effectiveChannelConfiguration]
        if (channelCount <= 0) {
            malformedBox("AudioSpecificConfig 声道数为 0")
        }
        if (!PlausibleSampleRate.accepts(effectiveSampleRate)) {
            malformedBox("AudioSpecificConfig 采样率非法：$effectiveSampleRate")
        }
        return AacStreamFormat(
            sampleRate = effectiveSampleRate,
            channelCount = channelCount,
            audioObjectType = audioObjectType,
            samplingFrequencyIndex = samplingFrequencyIndex,
            channelConfiguration = channelConfiguration,
            rawAudioSpecificConfig = asc,
        )
    }

    private fun readAudioObjectType(reader: MsbBitReader): Int {
        val value = reader.readBits(5)
        return if (value == AUDIO_OBJECT_TYPE_ESCAPE) 32 + reader.readBits(6) else value
    }

    private fun samplingFrequencyFor(reader: MsbBitReader, index: Int): Int = when {
        index == 0x0F -> {
            if (reader.bitsLeft < 24) malformedBox("AudioSpecificConfig 显式采样率越界")
            reader.readBits(24)
        }

        index < AAC_SAMPLE_RATES.size -> AAC_SAMPLE_RATES[index]
        else -> malformedBox("AudioSpecificConfig 采样率索引非法：$index")
    }

    private fun parseAlac(data: ByteArray, entry: Mp4Box): AlacStreamFormat? {
        if (entry.size < MP4A_ENTRY_HEADER_BYTES) {
            malformedBox("alac 样本入口过短：${entry.size}")
        }
        val entrySampleRate = audioSampleEntryRate(data, entry)
        var offset = entry.start + MP4A_ENTRY_HEADER_BYTES
        while (offset < entry.end) {
            val child = readBox(data, offset, entry.end)
            if (child.type == Mp4Type.sinf) return null
            if (child.type == Mp4Type.alac) {
                val payload = Mp4Cursor(data, child.payloadStart, child.end)
                payload.skip(4) // version/flags
                if (payload.remaining < ALAC_COOKIE_BYTES) {
                    malformedBox("alac magic cookie 过短：${payload.remaining}")
                }
                // 容器头可能失真（曾见 ALAC cookie 报 1 Hz），cookie 不可信时退回样本入口采样率
                return parseAlacCookie(payload.readBytes(ALAC_COOKIE_BYTES), entrySampleRate)
            }
            offset = child.end
        }
        return null
    }

    /** 样本入口固定字段里的 16.16 采样率高 16 位；越界或为零返回 0 交回退逻辑判定 */
    private fun audioSampleEntryRate(data: ByteArray, entry: Mp4Box): Int {
        val at = entry.payloadStart + 24
        if (at < 0 || at + 2 > entry.end || at + 2 > data.size) return 0
        return ((data[at].toInt() and 0xFF) shl 8) or (data[at + 1].toInt() and 0xFF)
    }

    fun parseAlacCookie(cookie: ByteArray, fallbackSampleRate: Int? = null): AlacStreamFormat {
        if (cookie.size < ALAC_COOKIE_BYTES) malformedBox("alac magic cookie 过短：${cookie.size}")
        val frameLength = readInt32Be(cookie, 0)
        val compatibleVersion = cookie[4].toInt() and 0xFF
        val bitDepth = cookie[5].toInt() and 0xFF
        val pb = cookie[6].toInt() and 0xFF
        val mb = cookie[7].toInt() and 0xFF
        val kb = cookie[8].toInt() and 0xFF
        val channelCount = cookie[9].toInt() and 0xFF
        val maxFrameBytes = readInt32Be(cookie, 12)
        val cookieSampleRate = readInt32Be(cookie, 20)
        val valid = compatibleVersion == 0 &&
            frameLength >= 1 &&
            frameLength.toLong() * channelCount <= MAX_SAMPLES_PER_FRAME &&
            bitDepth in SUPPORTED_BIT_DEPTHS &&
            channelCount in 1..MAX_CHANNELS &&
            kb in MIN_KB..MAX_KB &&
            maxFrameBytes > 0
        if (!valid) malformedBox("alac magic cookie 参数非法")
        val sampleRate = when {
            PlausibleSampleRate.accepts(cookieSampleRate) -> cookieSampleRate
            fallbackSampleRate != null && PlausibleSampleRate.acceptsFallback(fallbackSampleRate) -> fallbackSampleRate
            else -> malformedBox("alac magic cookie 采样率非法：$cookieSampleRate")
        }
        return AlacStreamFormat(
            sampleRate = sampleRate,
            channelCount = channelCount,
            frameLength = frameLength,
            bitDepth = bitDepth,
            pb = pb,
            mb = mb,
            kb = kb,
            maxFrameBytes = maxFrameBytes,
        )
    }

    private fun skipDescriptorSize(cursor: Mp4Cursor) {
        readDescriptorSize(cursor)
    }

    private fun readDescriptorSize(cursor: Mp4Cursor): Int {
        var current = cursor.u8()
        var size = current and 0x7F
        var count = 1
        while ((current and 0x80) != 0) {
            if (count >= 4) malformedBox("esds 描述符长度字段过长")
            current = cursor.u8()
            if (size > (Int.MAX_VALUE ushr 7)) malformedBox("esds 描述符长度溢出")
            size = (size shl 7) or (current and 0x7F)
            count++
        }
        return size
    }

    private fun readInt32Be(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)

    private const val AUDIO_OBJECT_TYPE_SBR = 5
    private const val AUDIO_OBJECT_TYPE_ER_BSAC = 22
    private const val AUDIO_OBJECT_TYPE_PS = 29
    private const val AUDIO_OBJECT_TYPE_ESCAPE = 31
    private const val MAX_SAMPLES_PER_FRAME = 1 shl 20
    private const val MAX_CHANNELS = 8
    private const val MIN_KB = 1
    private const val MAX_KB = 31
    private val SUPPORTED_BIT_DEPTHS = setOf(16, 20, 24, 32)
}

/** 大端位读取器，用于 AudioSpecificConfig */
private class MsbBitReader(private val bytes: ByteArray) {
    private val totalBits: Int = bytes.size * 8
    private var position: Int = 0

    val bitsLeft: Int get() = totalBits - position

    fun readBits(count: Int): Int {
        if (count < 0 || count > 24) throw DemuxException.MalformedContainer("ASC 位读取长度非法：$count")
        if (bitsLeft < count) throw DemuxException.MalformedContainer("AudioSpecificConfig 数据不足")
        var value = 0
        repeat(count) {
            val byteIndex = position ushr 3
            val bitIndex = 7 - (position and 7)
            val bit = (bytes[byteIndex].toInt() ushr bitIndex) and 1
            value = (value shl 1) or bit
            position++
        }
        return value
    }
}
