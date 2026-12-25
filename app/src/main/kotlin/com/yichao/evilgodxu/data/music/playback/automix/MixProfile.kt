package com.yichao.evilgodxu.data.music.playback.automix

import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.utils.ignoreFailure
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.security.MessageDigest
import kotlin.math.roundToInt

/** 混音画像格式或分析算法变更时递增，旧缓存据此自动失效 */
internal const val MIX_PROFILE_VERSION = 2

private const val MIX_PROFILE_MAGIC = 0x4D495850 // "MIXP"

/**
 * 曲目来源指纹：同一来源的音轨被替换（修改时间或体积变化）或路径变化后，缓存的特征不再可信。
 * [sourceKey] 为播放来源（audioUri 优先），在线曲目也按它索引。
 */
internal data class MixProfileFingerprint(
    val sourceKey: String,
    val modifiedMs: Long,
    val sizeBytes: Long,
)

/** 一首曲目可复用的混音画像：头段（分析前 48s）与尾段（分析后 45s）各自可独立命中 */
internal class TrackMixProfile(
    val fingerprint: MixProfileFingerprint,
    val durationUs: Long,
    val head: AutoMixSegmentFeatures?,
    val tail: AutoMixSegmentFeatures?,
    /** 解码输出采样率；双路混音要求相邻两曲输出规格一致，0 表示未知 */
    val sampleRate: Int = 0,
    /** 解码输出声道数；0 表示未知 */
    val channelCount: Int = 0,
) {
    fun matches(other: MixProfileFingerprint): Boolean = fingerprint == other
}

/**
 * 双路混音要求两曲解码输出规格一致（共用同一条输出流，交接后不重配写出端）。
 * 任一侧规格未知按相容处理，交给实际开轨时再校验；不相容返回可读原因。
 */
internal fun mixOutputMismatch(aRate: Int, aChannels: Int, bRate: Int, bChannels: Int): String? {
    if (aRate <= 0 || bRate <= 0 || aChannels <= 0 || bChannels <= 0) return null
    if (aRate == bRate && aChannels == bChannels && aChannels in 1..2) return null
    return "输出规格不一致（A ${aRate}Hz/${aChannels}ch，B ${bRate}Hz/${bChannels}ch）"
}

internal fun MusicTrack.mixProfileFingerprint(): MixProfileFingerprint {
    val sourceKey = audioUri.ifBlank { path }
    val file = path.takeIf { it.isNotBlank() }?.let(::File)
    return MixProfileFingerprint(
        sourceKey = sourceKey,
        modifiedMs = fileModifiedMs,
        sizeBytes = file?.takeIf { it.isFile }?.length() ?: 0L,
    )
}

/**
 * 画像二进制编解码：逐帧 dB 按 0.5 dB 量化成单字节、频带比例按 1/255 量化成单字节，
 * 每首头尾两段合计约 6KB，足够紧凑到全库落盘。解码对任何畸形输入返回 null。
 */
internal object MixProfileCodec {

    fun encode(profile: TrackMixProfile): ByteArray {
        val bytes = ByteArrayOutputStream(8 * 1024)
        DataOutputStream(bytes).use { out ->
            out.writeInt(MIX_PROFILE_MAGIC)
            out.writeInt(MIX_PROFILE_VERSION)
            val fp = profile.fingerprint
            out.writeUTF(fp.sourceKey)
            out.writeLong(fp.modifiedMs)
            out.writeLong(fp.sizeBytes)
            out.writeLong(profile.durationUs)
            out.writeInt(profile.sampleRate)
            out.writeInt(profile.channelCount)
            writeSegment(out, profile.head)
            writeSegment(out, profile.tail)
        }
        return bytes.toByteArray()
    }

    fun decode(bytes: ByteArray): TrackMixProfile? = try {
        DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            if (input.readInt() != MIX_PROFILE_MAGIC) return null
            if (input.readInt() != MIX_PROFILE_VERSION) return null
            val fingerprint = MixProfileFingerprint(
                sourceKey = input.readUTF(),
                modifiedMs = input.readLong(),
                sizeBytes = input.readLong(),
            )
            val durationUs = input.readLong()
            val sampleRate = input.readInt()
            val channelCount = input.readInt()
            val head = readSegment(input)
            val tail = readSegment(input)
            TrackMixProfile(fingerprint, durationUs, head, tail, sampleRate, channelCount)
        }
    } catch (_: Exception) {
        null
    }

    private fun writeSegment(out: DataOutputStream, segment: AutoMixSegmentFeatures?) {
        out.writeBoolean(segment != null)
        if (segment == null) return
        out.writeLong(segment.startUs)
        out.writeLong(segment.segmentDurationUs)
        out.writeLong(segment.leadingSilenceUs)
        out.writeLong(segment.trailingSilenceUs)
        out.writeFloat(segment.tempoBpm)
        out.writeFloat(segment.tempoConfidence)
        out.writeLong(segment.beatPeriodUs)
        out.writeLong(segment.beatOffsetUs)
        out.writeLong(segment.barOffsetUs)
        val key = segment.key
        out.writeBoolean(key != null)
        if (key != null) {
            out.writeInt(key.pitchClass)
            out.writeBoolean(key.minor)
            out.writeFloat(key.confidence)
        }
        for (i in 0 until 12) {
            out.writeFloat(segment.chroma.getOrElse(i) { 0f })
        }
        val frameCount = segment.frameCount()
        out.writeInt(frameCount)
        for (i in 0 until frameCount) out.writeByte(quantizeDb(segment.rmsDb[i]))
        for (i in 0 until frameCount) out.writeByte(quantizeRatio(segment.bassRatio[i]))
        for (i in 0 until frameCount) out.writeByte(quantizeRatio(segment.midRatio[i]))
        out.writeLong(segment.firstVocalOnsetUs)
        out.writeLong(segment.lastPhraseEndUs)
        out.writeFloat(segment.firstVocalCueConfidence)
    }

    private fun readSegment(input: DataInputStream): AutoMixSegmentFeatures? {
        if (!input.readBoolean()) return null
        val startUs = input.readLong()
        val segmentDurationUs = input.readLong()
        val leadingSilenceUs = input.readLong()
        val trailingSilenceUs = input.readLong()
        val tempoBpm = input.readFloat()
        val tempoConfidence = input.readFloat()
        val beatPeriodUs = input.readLong()
        val beatOffsetUs = input.readLong()
        val barOffsetUs = input.readLong()
        val key = if (input.readBoolean()) {
            MusicalKey(
                pitchClass = input.readInt(),
                minor = input.readBoolean(),
                confidence = input.readFloat(),
            )
        } else {
            null
        }
        val chroma = FloatArray(12) { input.readFloat() }
        val frameCount = input.readInt()
        require(frameCount in 1..MAX_PERSISTED_FRAMES)
        val rmsDb = FloatArray(frameCount) { dequantizeDb(input.readUnsignedByte()) }
        val bassRatio = FloatArray(frameCount) { dequantizeRatio(input.readUnsignedByte()) }
        val midRatio = FloatArray(frameCount) { dequantizeRatio(input.readUnsignedByte()) }
        return AutoMixSegmentFeatures(
            startUs = startUs,
            segmentDurationUs = segmentDurationUs,
            leadingSilenceUs = leadingSilenceUs,
            trailingSilenceUs = trailingSilenceUs,
            tempoBpm = tempoBpm,
            tempoConfidence = tempoConfidence,
            beatPeriodUs = beatPeriodUs,
            beatOffsetUs = beatOffsetUs,
            barOffsetUs = barOffsetUs,
            key = key,
            chroma = chroma,
            featureStepUs = AutoMixSegmentAnalyzer.FEATURE_STEP_US,
            rmsDb = rmsDb,
            bassRatio = bassRatio,
            midRatio = midRatio,
            firstVocalOnsetUs = input.readLong(),
            lastPhraseEndUs = input.readLong(),
            firstVocalCueConfidence = input.readFloat(),
        )
    }

    private const val MAX_PERSISTED_FRAMES = 2000

    private fun AutoMixSegmentFeatures.frameCount(): Int =
        minOf(rmsDb.size, bassRatio.size, midRatio.size, MAX_PERSISTED_FRAMES)

    // dB 以 0.5 dB 步进压在 [-128, -0.5]；分析结果不会超过 0 dB
    private fun quantizeDb(db: Float): Int = ((db.coerceIn(-128f, 0f) + 128f) * 2f).roundToInt().coerceIn(0, 255)

    private fun dequantizeDb(value: Int): Float = value * 0.5f - 128f

    private fun quantizeRatio(ratio: Float): Int = (ratio.coerceIn(0f, 1f) * 255f).roundToInt()

    private fun dequantizeRatio(value: Int): Float = value / 255f
}

/**
 * 混音画像磁盘存储：每首一个紧凑二进制文件，文件名取来源键的摘要，与曲目 id 无关，
 * 在线曲目换 id 后仍能按同一来源复用。读写全同步加锁，调用方在 IO 线程执行。
 */
internal class MixProfileStore(private val directory: File) {

    constructor(context: android.content.Context) : this(location(context))

    private val lock = Any()

    /** 读取与 [track] 当前指纹匹配的画像；过期或损坏的文件就地删除并返回 null */
    fun read(track: MusicTrack): TrackMixProfile? = synchronized(lock) {
        val fingerprint = track.mixProfileFingerprint()
        val file = fileFor(fingerprint)
        if (!file.isFile) return null
        val profile = runCatching { MixProfileCodec.decode(file.readBytes()) }.getOrNull()
        if (profile == null || !profile.matches(fingerprint)) {
            ignoreFailure { file.delete() }
            return null
        }
        profile
    }

    /** 画像已存在且头尾两段都齐全，批量任务据此跳过 */
    fun isComplete(track: MusicTrack): Boolean {
        val profile = read(track) ?: return false
        return profile.head != null && profile.tail != null
    }

    /** 写入本次算出的头部或尾部段，保留同指纹下已有的另一段与输出规格 */
    fun saveFragment(
        track: MusicTrack,
        durationUs: Long,
        sampleRate: Int = 0,
        channelCount: Int = 0,
        head: AutoMixSegmentFeatures? = null,
        tail: AutoMixSegmentFeatures? = null,
    ) {
        if (head == null && tail == null) return
        synchronized(lock) {
            val fingerprint = track.mixProfileFingerprint()
            val file = fileFor(fingerprint)
            val existing = runCatching {
                if (file.isFile) MixProfileCodec.decode(file.readBytes()) else null
            }.getOrNull()?.takeIf { it.matches(fingerprint) }
            val merged = TrackMixProfile(
                fingerprint = fingerprint,
                durationUs = if (durationUs > 0L) durationUs else existing?.durationUs ?: 0L,
                head = head ?: existing?.head,
                tail = tail ?: existing?.tail,
                sampleRate = if (sampleRate > 0) sampleRate else existing?.sampleRate ?: 0,
                channelCount = if (channelCount > 0) channelCount else existing?.channelCount ?: 0,
            )
            writeAtomic(file, MixProfileCodec.encode(merged))
        }
    }

    private fun writeAtomic(file: File, bytes: ByteArray) {
        ignoreFailure {
            directory.mkdirs()
            val temp = File(directory, file.name + ".tmp")
            temp.writeBytes(bytes)
            if (!temp.renameTo(file)) {
                file.writeBytes(bytes)
                temp.delete()
            }
        }
    }

    private fun fileFor(fingerprint: MixProfileFingerprint): File = File(directory, "${digestOf(fingerprint.sourceKey)}.bin")

    private fun digestOf(sourceKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(sourceKey.toByteArray(Charsets.UTF_8))
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    companion object {
        const val DIR_NAME = "mix_profiles"

        fun location(context: android.content.Context): File =
            File(context.applicationContext.filesDir, DIR_NAME)
    }
}