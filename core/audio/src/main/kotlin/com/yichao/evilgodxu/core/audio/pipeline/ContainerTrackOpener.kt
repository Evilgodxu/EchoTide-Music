package com.yichao.evilgodxu.core.audio.pipeline

import com.yichao.evilgodxu.core.audio.aac.AdtsContainer
import com.yichao.evilgodxu.core.audio.aiff.AiffContainer
import com.yichao.evilgodxu.core.audio.amr.AmrContainer
import com.yichao.evilgodxu.core.audio.ape.ApeContainer
import com.yichao.evilgodxu.core.audio.container.AudioDemuxer
import com.yichao.evilgodxu.core.audio.container.ContainerOpener
import com.yichao.evilgodxu.core.audio.container.DemuxException
import com.yichao.evilgodxu.core.audio.container.RandomAccessSource
import com.yichao.evilgodxu.core.audio.container.packetCapacityOf
import com.yichao.evilgodxu.core.audio.engine.OpenedTrack
import com.yichao.evilgodxu.core.audio.engine.TimelineEntry
import com.yichao.evilgodxu.core.audio.engine.TrackOpener
import com.yichao.evilgodxu.core.audio.flac.FlacContainer
import com.yichao.evilgodxu.core.audio.mkv.MkvContainer
import com.yichao.evilgodxu.core.audio.mp3.Mp3Container
import com.yichao.evilgodxu.core.audio.mp4.Mp4Container
import com.yichao.evilgodxu.core.audio.ogg.OggContainer
import com.yichao.evilgodxu.core.audio.wav.WavContainer
import com.yichao.evilgodxu.core.common.ignoreFailure

/**
 * 播放核心适配层：把时间线条目打开成「容器解复用器 + 解码器」的 [OpenedTrack]。
 *
 * 数据源由 [openSource] 按条目建出（本地文件、内容 URI 或在线随机读源），
 * 容器按 [containers] 顺序逐个尝试，首个返回解复用器的接管数据源；
 * 解复用器规格交 [decoderFactory] 配解码器。任一步失败都会关闭已打开的资源再把异常抛给引擎。
 */
class ContainerTrackOpener(
    private val openSource: (TimelineEntry) -> RandomAccessSource,
    private val decoderFactory: ContainerDecoderFactory = InProcessDecoderFactory,
    private val containers: List<ContainerOpener> = DEFAULT_CONTAINERS,
) : TrackOpener {

    override suspend fun open(entry: TimelineEntry): OpenedTrack {
        val source = openSource(entry)
        var demuxer: AudioDemuxer? = null
        try {
            val opened = openDemuxer(source)
            demuxer = opened
            val info = opened.info
            val assembly = decoderFactory.create(info.format)
                ?: throw DemuxException.UnsupportedContainer("没有可用解码器：${info.format::class.simpleName}")
            return OpenedTrack(
                demuxer = opened,
                decoder = assembly.decoder,
                outputEncoding = assembly.outputEncoding,
                packetCapacity = packetCapacityOf(info.format),
                decoderFactory = { decoderFactory.create(info.format) },
            )
        } catch (failure: Throwable) {
            if (demuxer != null) {
                ignoreFailure { demuxer.close() }
            } else {
                ignoreFailure { source.close() }
            }
            throw failure
        }
    }

    private fun openDemuxer(source: RandomAccessSource): AudioDemuxer {
        for (container in containers) {
            val demuxer = container.open(source) ?: continue
            return demuxer
        }
        throw DemuxException.UnsupportedContainer("没有容器接管该来源")
    }

    companion object {
        /** 与 Media3 提取器工厂的嗅探优先级保持一致 */
        val DEFAULT_CONTAINERS: List<ContainerOpener> = listOf(
            AdtsContainer,
            AmrContainer,
            ApeContainer,
            FlacContainer,
            MkvContainer,
            Mp3Container,
            Mp4Container,
            OggContainer,
            WavContainer,
            AiffContainer,
        )
    }
}