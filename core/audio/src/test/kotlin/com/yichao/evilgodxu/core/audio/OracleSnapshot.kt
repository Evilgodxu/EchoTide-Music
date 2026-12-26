package com.yichao.evilgodxu.core.audio

import com.yichao.evilgodxu.core.audio.container.readFully
import java.io.DataInputStream
import java.io.File
import java.security.MessageDigest

/** 对照基准的定位结果 */
internal data class OracleSeekPoint(
    val timeUs: Long,
    val byteOffset: Long,
)

/**
 * 固化的容器解复用基准结果，供各格式对照测试使用。
 *
 * 快照由迁移前的既有实现一次性导出，存放在 `src/test/resources/oracle/`，
 * 测试运行不再依赖任何外部解复用实现。
 */
internal class OracleStream(
    val pcmEncoding: Int?,
    val sampleRate: Int,
    val channelCount: Int,
    val durationUs: Long,
    val samples: ByteArray,
    val sampleTimes: List<Long>,
    val encoderDelay: Int,
    val encoderPadding: Int,
    private val seekResults: Map<Long, List<OracleSeekPoint>>,
    private val snapshotFile: File,
) {
    /** 查询时刻前后基准给出的合法定位点；单点时合并为列表方便逐点对照 */
    fun seekPoints(timeUs: Long): List<OracleSeekPoint> =
        seekResults[timeUs] ?: error("快照缺少 t=$timeUs 的定位记录：${snapshotFile.path}")
}

internal fun oracleExtract(label: String, bytes: ByteArray): OracleStream =
    readSnapshot(snapshotFile(label, bytes))

private fun snapshotFile(label: String, bytes: ByteArray): File {
    val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
    val hash = digest.take(8).joinToString("") { "%02x".format(it) }
    return File("src/test/resources/oracle", "$label-$hash.oracle")
}

private fun readSnapshot(file: File): OracleStream {
    require(file.exists()) { "缺少对照快照：${file.path}" }
    DataInputStream(file.inputStream().buffered()).use { data ->
        require(data.readUTF() == MAGIC) { "快照格式不匹配：${file.path}" }
        val pcmEncoding = data.readInt().takeIf { it >= 0 }
        val sampleRate = data.readInt()
        val channelCount = data.readInt()
        val durationUs = data.readLong()
        val samples = ByteArray(data.readInt()).also { data.readFully(it) }
        val sampleTimes = List(data.readInt()) { data.readLong() }
        val encoderDelay = data.readInt()
        val encoderPadding = data.readInt()
        val seeks = buildMap {
            repeat(data.readInt()) {
                val query = data.readLong()
                val points = List(data.readInt()) {
                    OracleSeekPoint(data.readLong(), data.readLong())
                }
                put(query, points)
            }
        }
        return OracleStream(
            pcmEncoding = pcmEncoding,
            sampleRate = sampleRate,
            channelCount = channelCount,
            durationUs = durationUs,
            samples = samples,
            sampleTimes = sampleTimes,
            encoderDelay = encoderDelay,
            encoderPadding = encoderPadding,
            seekResults = seeks,
            snapshotFile = file,
        )
    }
}

private const val MAGIC = "ETORACLE1"