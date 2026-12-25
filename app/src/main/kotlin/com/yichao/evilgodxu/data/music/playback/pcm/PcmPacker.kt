package com.yichao.evilgodxu.data.music.playback.pcm
import java.nio.ByteBuffer

/** 逐样本经 32 位整型中转写出，返回末尾不足一样本的字节数 */
internal fun packIntPcm(
    source: ByteBuffer,
    output: ByteBuffer,
    inputEncoding: Int,
    outputEncoding: Int,
    gain: Float = 1f,
): Int {
    val bytesPerSample = PcmConversion.frameSize(inputEncoding, 1)
    while (source.remaining() >= bytesPerSample) {
        val sample = PcmConversion.readAs32BitIntPcm(source, inputEncoding)
        PcmConversion.write32BitIntPcm(
            output,
            PcmConversion.scalePcm32(sample, gain),
            outputEncoding,
        )
    }
    val leftover = source.remaining()
    if (leftover > 0) {
        // 消费余数，避免重复读取
        source.position(source.limit())
    }
    return leftover
}