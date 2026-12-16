package com.yichao.evilgodxu.data.music.playback.extractor

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ParserException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.ContainerOpener
import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.container.DemuxRead
import com.yichao.evilgodxu.data.music.playback.container.PacketBuffer
import com.yichao.evilgodxu.data.music.playback.container.SeekIndex
import com.yichao.evilgodxu.data.music.playback.container.packetCapacityOf
import java.nio.ByteBuffer

/**
 * 容器层到 Media3 [Extractor] 接口的桥。
 *
 * 嗅探只做各格式的头部签名判断；正式读取时由 [ContainerOpener] 打开解复用器，
 * 把格式、定位索引与逐包样本交给 Media3 的解码与输出链路，从而实现逐格式替换 Media3 提取器。
 * 容器层需要回退读取时，通过 [RewindRequested] 转成 RESULT_SEEK 让加载器重新打开数据源，
 * 打开与定位操作均按「失败后从头重试」处理，保证可重入。
 */
@OptIn(UnstableApi::class)
internal class ContainerExtractor(
    private val opener: ContainerOpener,
    private val sniffer: (ExtractorInput) -> Boolean,
    /** 估算索引是否按不可定位处理；AMR 默认沿用关闭估算的现状，待最终验收定夺 */
    private val suppressEstimatedSeeking: Boolean = false,
) : Extractor {

    private var output: ExtractorOutput? = null
    private var trackOutput: TrackOutput? = null
    private var source: ExtractorInputSource? = null
    private var demuxer: AudioDemuxer? = null
    private var packetBuffer: PacketBuffer? = null
    private var pendingSeekTimeUs: Long = C.TIME_UNSET
    private var sampleBytes: ByteArray = ByteArray(0)
    private val sampleArray: ParsableByteArray = ParsableByteArray()

    override fun sniff(input: ExtractorInput): Boolean {
        val length = input.length
        // 容器层按固定总长随机读取，长度未知的流交回后续提取器处理
        if (length == C.LENGTH_UNSET.toLong() || length <= 0L) return false
        return sniffer(input)
    }

    override fun init(output: ExtractorOutput) {
        this.output = output
    }

    override fun seek(position: Long, timeUs: Long) {
        pendingSeekTimeUs = timeUs
    }

    override fun read(input: ExtractorInput, positionHolder: PositionHolder): Int {
        val currentSource = source?.also { it.bind(input) }
            ?: ExtractorInputSource(input, input.length).also { source = it }
        return try {
            readFrom(currentSource)
        } catch (redirect: RedirectRequested) {
            positionHolder.position = redirect.offset
            Extractor.RESULT_SEEK
        }
    }

    override fun release() {
        demuxer?.close()
        demuxer = null
        source = null
        packetBuffer = null
        trackOutput = null
        output = null
        pendingSeekTimeUs = C.TIME_UNSET
    }

    private fun readFrom(source: ExtractorInputSource): Int {
        var currentDemuxer = demuxer
        if (currentDemuxer == null) {
            // 打开阶段允许重定位；跨 RESULT_SEEK 后从头重试，块缓存保证重试向前推进
            source.allowRelocate = true
            val opened = translate { opener.open(source) }
                ?: throw ParserException.createForMalformedContainer("嗅探已通过的容器未能打开", null)
            currentDemuxer = opened
            demuxer = opened
            beginOutput(opened)
        }
        if (pendingSeekTimeUs != C.TIME_UNSET) {
            val timeUs = pendingSeekTimeUs
            // 定位可能随机跳读；中途重定向时保留 pendingSeekTimeUs，重试同一次定位
            source.allowRelocate = true
            translate { currentDemuxer.seek(timeUs) }
            pendingSeekTimeUs = C.TIME_UNSET
        }
        source.allowRelocate = false
        val packet = checkNotNull(packetBuffer)
        return when (translate { currentDemuxer.read(packet) }) {
            DemuxRead.EndOfStream -> Extractor.RESULT_END_OF_INPUT
            DemuxRead.Packet -> {
                emitSample(packet)
                Extractor.RESULT_CONTINUE
            }
        }
    }

    private fun beginOutput(currentDemuxer: AudioDemuxer) {
        val output = checkNotNull(output) { "ContainerExtractor 需要先 init" }
        val info = currentDemuxer.info
        val track = output.track(0, C.TRACK_TYPE_AUDIO)
        trackOutput = track
        track.format(media3FormatOf(info))
        val hideSeeking = suppressEstimatedSeeking && currentDemuxer.seekIndex.isEstimated
        val durationUs = if (hideSeeking) null else info.durationUs
        if (durationUs != null) track.durationUs(durationUs)
        output.seekMap(
            if (hideSeeking) {
                SeekMap.Unseekable(C.TIME_UNSET)
            } else {
                ContainerSeekMap(durationUs, currentDemuxer.seekIndex)
            }
        )
        output.endTracks()
        packetBuffer = PacketBuffer(ByteBuffer.allocate(packetCapacityOf(info.format)))
    }

    private fun emitSample(packet: PacketBuffer) {
        val track = checkNotNull(trackOutput)
        val size = packet.payload.remaining()
        if (size > 0) {
            if (sampleBytes.size < size) sampleBytes = ByteArray(size)
            packet.payload.get(sampleBytes, 0, size)
            sampleArray.reset(sampleBytes, size)
            track.sampleData(sampleArray, size, TrackOutput.SAMPLE_DATA_PART_MAIN)
        }
        val flags = if (packet.isKeyframe) C.BUFFER_FLAG_KEY_FRAME else 0
        track.sampleMetadata(packet.timeUs, flags, size, /* offset= */ 0, /* cryptoData= */ null)
    }

    private inline fun <T> translate(block: () -> T): T =
        try {
            block()
        } catch (e: DemuxException.MalformedContainer) {
            throw ParserException.createForMalformedContainer(e.message, e)
        } catch (e: DemuxException.UnsupportedContainer) {
            throw ParserException.createForUnsupportedContainerFeature(e.message ?: "不支持的容器变体")
        }
}

/** 容器定位索引到 Media3 [SeekMap] 的适配；不可定位流按 Media3 约定给出唯一起点 (0, 0) */
@OptIn(UnstableApi::class)
internal class ContainerSeekMap(
    private val durationUs: Long?,
    private val seekIndex: SeekIndex,
) : SeekMap {

    override fun isSeekable(): Boolean = seekIndex.isSeekable

    override fun isEstimated(): Boolean = seekIndex.isEstimated

    override fun getDurationUs(): Long = durationUs ?: C.TIME_UNSET

    override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
        if (!seekIndex.isSeekable) return SeekMap.SeekPoints(SeekPoint(0L, 0L))
        val target = seekIndex.resolve(timeUs)
        return SeekMap.SeekPoints(SeekPoint(target.timeUs, target.byteOffset))
    }
}