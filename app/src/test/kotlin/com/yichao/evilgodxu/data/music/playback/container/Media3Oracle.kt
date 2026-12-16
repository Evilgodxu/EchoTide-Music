package com.yichao.evilgodxu.data.music.playback.container

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.SeekMap
import com.yichao.evilgodxu.data.music.playback.pcm.extractAll

internal data class Media3SeekPoint(
    val timeUs: Long,
    val byteOffset: Long,
)

/** Media3 提取结果的中性投影，后续接入各格式对照测试共用 */
internal class Media3OracleStream(
    val pcmEncoding: Int?,
    val sampleRate: Int,
    val channelCount: Int,
    val durationUs: Long,
    val samples: ByteArray,
    val sampleTimes: List<Long>,
    val encoderDelay: Int,
    val encoderPadding: Int,
    private val seekMap: SeekMap,
) {
    /** 查询时刻前后 Media3 给出的合法定位点；单点时合并为列表方便逐点对照 */
    fun seekPoints(timeUs: Long): List<Media3SeekPoint> {
        val points = seekMap.getSeekPoints(timeUs)
        val first = Media3SeekPoint(points.first.timeUs, points.first.position)
        if (points.first == points.second) return listOf(first)
        return listOf(first, Media3SeekPoint(points.second.timeUs, points.second.position))
    }
}

internal fun media3Extract(factory: () -> Extractor, bytes: ByteArray): Media3OracleStream {
    ensureMedia3TestFingerprint()
    val extracted = factory().extractAll(bytes)
    val seekDuration = extracted.seekMap.getDurationUs().takeIf { it != C.TIME_UNSET }
    return Media3OracleStream(
        pcmEncoding = extracted.format.pcmEncoding.takeIf { it != Format.NO_VALUE },
        sampleRate = extracted.format.sampleRate,
        channelCount = extracted.format.channelCount,
        durationUs = seekDuration ?: extracted.durationUs,
        samples = extracted.samples,
        sampleTimes = extracted.sampleTimes,
        encoderDelay = extracted.format.encoderDelay.takeIf { it != Format.NO_VALUE } ?: 0,
        encoderPadding = extracted.format.encoderPadding.takeIf { it != Format.NO_VALUE } ?: 0,
        seekMap = extracted.seekMap,
    )
}

/**
 * Media3 1.11.1 的 ParsableByteArray 在类初始化时用 android.os.Build.FINGERPRINT 判测试环境，
 * 本地 JVM 单测的 android 桩里该字段为 null 会让 equalsIgnoreCase 抛 NPE；对照前补一个非空标记。
 */
private fun ensureMedia3TestFingerprint() {
    try {
        val field = Class.forName("android.os.Build").getDeclaredField("FINGERPRINT")
        if (field.get(null) != null) return
        field.isAccessible = true
        field.set(null, "robolectric")
    } catch (_: Throwable) {
        try {
            val unsafeClass = Class.forName("sun.misc.Unsafe")
            val unsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
            val field = Class.forName("android.os.Build").getDeclaredField("FINGERPRINT")
            val base = unsafeClass.getMethod("staticFieldBase", java.lang.reflect.Field::class.java)
                .invoke(unsafe, field)
            val offset = unsafeClass.getMethod("staticFieldOffset", java.lang.reflect.Field::class.java)
                .invoke(unsafe, field) as Long
            unsafeClass.getMethod("putObject", Any::class.java, Long::class.javaPrimitiveType, Any::class.java)
                .invoke(unsafe, base, offset, "robolectric")
        } catch (_: Throwable) {
            // 字段不可写时保持原状，仍由对照用例暴露真实环境问题
        }
    }
}
