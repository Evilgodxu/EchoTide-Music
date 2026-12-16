package com.yichao.evilgodxu.data.music.playback.extractor

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.yichao.evilgodxu.data.music.playback.container.aac.AdtsContainer
import com.yichao.evilgodxu.data.music.playback.container.amr.AmrContainer
import com.yichao.evilgodxu.data.music.playback.container.flac.FlacContainer
import com.yichao.evilgodxu.data.music.playback.container.mkv.MkvContainer
import com.yichao.evilgodxu.data.music.playback.container.mp3.Mp3Container
import com.yichao.evilgodxu.data.music.playback.container.mp4.Mp4Container
import com.yichao.evilgodxu.data.music.playback.container.ogg.OggContainer
import com.yichao.evilgodxu.data.music.playback.container.wav.WavContainer

/**
 * 容器层提取器工厂：用来替换 AudioExtractorsFactory 中对应的 Media3 提取器。
 * 提取器有状态，每次创建新实例。
 */
@OptIn(UnstableApi::class)
internal object ContainerExtractors {

    fun adts(): ContainerExtractor = ContainerExtractor(AdtsContainer, ContainerSniffers::adts)

    fun flac(): ContainerExtractor = ContainerExtractor(FlacContainer, ContainerSniffers::flac)

    fun mp3(): ContainerExtractor = ContainerExtractor(Mp3Container, ContainerSniffers::mp3)

    fun ogg(): ContainerExtractor = ContainerExtractor(OggContainer, ContainerSniffers::ogg)

    /** MP4/M4A 与分片 fMP4 由同一容器入口按 moov/mvex/moof 是否分片分派 */
    fun mp4(): ContainerExtractor = ContainerExtractor(Mp4Container, ContainerSniffers::mp4)

    fun mkv(): ContainerExtractor = ContainerExtractor(MkvContainer, ContainerSniffers::mkv)

    fun wav(): ContainerExtractor = ContainerExtractor(WavContainer, ContainerSniffers::wav)

    /**
     * AMR：容器层按恒定码率估算时长与定位，而现状 Media3 `AmrExtractor()` 未开估算 flag（不可定位、时长未知）。
     * 估算是否启用在最终验收确认前先压制估算索引，保持现状行为；确认后去掉 suppressEstimatedSeeking 即可。
     */
    fun amr(): ContainerExtractor =
        ContainerExtractor(AmrContainer, ContainerSniffers::amr, suppressEstimatedSeeking = true)
}