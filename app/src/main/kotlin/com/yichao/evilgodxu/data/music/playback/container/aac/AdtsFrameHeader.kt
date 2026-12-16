package com.yichao.evilgodxu.data.music.playback.container.aac

/** ADTS 头部携带的 MPEG 版本标识 */
internal enum class AdtsMpegVersion {
    Mpeg4,
    Mpeg2,
}

/** 一致流所共享的 ADTS 固定字段；定位重同步时只接受同规格帧 */
internal data class AdtsStreamSignature(
    val version: AdtsMpegVersion,
    val profile: Int,
    val samplingFrequencyIndex: Int,
    val channelConfiguration: Int,
)

/** 一次 ADTS 帧头解析结果；扫描、求均值与解复用共用同一实例 */
internal class AdtsFrameHeader {
    var version: AdtsMpegVersion = AdtsMpegVersion.Mpeg4
    var profile: Int = 0
    var samplingFrequencyIndex: Int = 0
    var channelConfiguration: Int = 0
    var protectionAbsent: Boolean = true
    var frameLength: Int = 0
    var rawDataBlocks: Int = 0
    var sampleRate: Int = 0
    var channelCount: Int = 0

    val headerBytes: Int
        get() = if (protectionAbsent) AdtsHeaders.MIN_HEADER_BYTES else AdtsHeaders.CRC_HEADER_BYTES

    val payloadBytes: Int
        get() = frameLength - headerBytes

    /** 采样率、声道配置与至少 1 字节载荷都有效，可作为音频帧交付 */
    val isUsable: Boolean
        get() = sampleRate > 0 && channelCount > 0 && payloadBytes > 0
}

/** ADTS 帧头解析：7 字节固定头字段，CRC 存在时头部为 9 字节但字段仍在前 7 字节 */
internal object AdtsHeaders {

    const val MIN_HEADER_BYTES = 7
    const val CRC_HEADER_BYTES = 9

    fun isSyncPrefix(firstByte: Int, secondByte: Int): Boolean =
        firstByte == 0xFF && (secondByte and 0xF6) == 0xF0

    fun parse(bytes: ByteArray, offset: Int, out: AdtsFrameHeader): Boolean {
        if (offset < 0 || offset + MIN_HEADER_BYTES > bytes.size) return false
        val b0 = bytes[offset].toInt() and 0xFF
        val b1 = bytes[offset + 1].toInt() and 0xFF
        if (!isSyncPrefix(b0, b1)) return false
        val b2 = bytes[offset + 2].toInt() and 0xFF
        val b3 = bytes[offset + 3].toInt() and 0xFF
        val b4 = bytes[offset + 4].toInt() and 0xFF
        val b5 = bytes[offset + 5].toInt() and 0xFF
        val b6 = bytes[offset + 6].toInt() and 0xFF
        val samplingIndex = (b2 ushr 2) and 0xF
        val channelConfig = ((b2 and 0x1) shl 2) or ((b3 ushr 6) and 0x3)
        out.version = if ((b1 and 0x8) != 0) AdtsMpegVersion.Mpeg2 else AdtsMpegVersion.Mpeg4
        out.profile = (b2 ushr 6) and 0x3
        out.samplingFrequencyIndex = samplingIndex
        out.channelConfiguration = channelConfig
        out.protectionAbsent = (b1 and 0x1) != 0
        out.frameLength = ((b3 and 0x3) shl 11) or (b4 shl 3) or ((b5 ushr 5) and 0x7)
        out.rawDataBlocks = b6 and 0x3
        out.sampleRate = SAMPLE_RATES.getOrElse(samplingIndex) { 0 }
        out.channelCount = CHANNEL_COUNTS.getOrElse(channelConfig) { 0 }
        return true
    }

    fun signatureOf(header: AdtsFrameHeader): AdtsStreamSignature = AdtsStreamSignature(
        version = header.version,
        profile = header.profile,
        samplingFrequencyIndex = header.samplingFrequencyIndex,
        channelConfiguration = header.channelConfiguration,
    )

    fun matches(header: AdtsFrameHeader, signature: AdtsStreamSignature): Boolean =
        header.version == signature.version &&
            header.profile == signature.profile &&
            header.samplingFrequencyIndex == signature.samplingFrequencyIndex &&
            header.channelConfiguration == signature.channelConfiguration

    fun sameSignature(first: AdtsFrameHeader, second: AdtsFrameHeader): Boolean =
        first.version == second.version &&
            first.profile == second.profile &&
            first.samplingFrequencyIndex == second.samplingFrequencyIndex &&
            first.channelConfiguration == second.channelConfiguration

    private val SAMPLE_RATES = intArrayOf(
        96_000, 88_200, 64_000, 48_000, 44_100, 32_000, 24_000,
        22_050, 16_000, 12_000, 11_025, 8_000, 7_350,
    )

    /** 声道配置 0 由 PCE 在载荷中定义，头部单独无法确定声道数 */
    private val CHANNEL_COUNTS = intArrayOf(0, 1, 2, 3, 4, 5, 6, 8)
}
