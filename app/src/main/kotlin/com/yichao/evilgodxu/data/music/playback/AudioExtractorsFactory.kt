package com.yichao.evilgodxu.data.music.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.wav.WavExtractor as Media3WavExtractor
import com.yichao.evilgodxu.data.music.playback.extractor.ContainerExtractors

/**
 * 曲库白名单提取器，顺序即嗅探优先级。
 *
 * ADTS / AMR / FLAC / MKV / MP3 / MP4 / OGG / WAV(PCM) 均由容器层实现（ContainerExtractors），
 * 仅 WAV 的压缩变体保留 Media3 WavExtractor 兜底，待最终验收确认是否保留。
 */
@OptIn(UnstableApi::class)
internal class AudioExtractorsFactory : ExtractorsFactory {

    override fun createExtractors(): Array<Extractor> = arrayOf(
        // 裸 AAC 流（.aac）：ADTS 自身不带时长，不按码率估算就只能报不可定位，
        // 播放器随之给不出时长、seek 落回起点，进度条与歌词拖拽定位一并失效
        ContainerExtractors.adts(),
        // .amr
        ContainerExtractors.amr(),
        // .flac：带 SEEKTABLE 与无表二分定位均由容器层接管
        ContainerExtractors.flac(),
        // .mka / .webm
        ContainerExtractors.mkv(),
        // .mp3 / .mpeg
        ContainerExtractors.mp3(),
        // 分片 MP4（fMP4）与 m4a/m4b/mp4/3gp/alac：同一容器入口按 moov/mvex/moof 判定
        ContainerExtractors.mp4(),
        // .ogg / .oga / .opus：容器层接管 Opus/Vorbis/FLAC-in-Ogg
        ContainerExtractors.ogg(),
        // .wav / .wave：容器层只接 PCM 与 IEEE 浮点，其余变体（G.711 等）交给下面 Media3 保底
        ContainerExtractors.wav(),
        Media3WavExtractor(),
    )
}