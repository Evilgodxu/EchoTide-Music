package com.yichao.evilgodxu.data.music.playback

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.flac.FlacExtractor
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.extractor.mp4.FragmentedMp4Extractor
import androidx.media3.extractor.mp4.Mp4Extractor
import androidx.media3.extractor.ogg.OggExtractor
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.wav.WavExtractor as Media3WavExtractor
import com.yichao.evilgodxu.data.music.playback.extractor.ContainerExtractors
import com.yichao.evilgodxu.data.music.playback.wav.WavExtractor

/**
 * 曲库白名单提取器，顺序即嗅探优先级
 * 三个容器显式关闭字幕解析，相关实现可被裁掉。
 *
 * ADTS / AMR / MP3 已改由容器层实现（ContainerExtractors）；
 * FLAC 仅接管带 SEEKTABLE 的流，无索引流依赖帧索引的二分跳读，仍保留 Media3 提取器兜底。
 */
@OptIn(UnstableApi::class)
internal class AudioExtractorsFactory : ExtractorsFactory {

    override fun createExtractors(): Array<Extractor> = arrayOf(
        // 裸 AAC 流（.aac）：ADTS 自身不带时长，不按码率估算就只能报不可定位，
        // 播放器随之给不出时长、seek 落回起点，进度条与歌词拖拽定位一并失效
        ContainerExtractors.adts(),
        // .amr
        ContainerExtractors.amr(),
        // .flac：带 SEEKTABLE 的走容器层，其余交给下面 Media3 兜底
        ContainerExtractors.flac(),
        FlacExtractor(),
        // .mka / .webm
        MatroskaExtractor(
            SubtitleParser.Factory.UNSUPPORTED,
            MatroskaExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA,
        ),
        // .mp3 / .mpeg
        ContainerExtractors.mp3(),
        // 分片 MP4：在线音源偶有给 fMP4 的
        FragmentedMp4Extractor(
            SubtitleParser.Factory.UNSUPPORTED,
            FragmentedMp4Extractor.FLAG_EMIT_RAW_SUBTITLE_DATA,
        ),
        // m4a/m4b/mp4/3gp/alac
        Mp4Extractor(
            SubtitleParser.Factory.UNSUPPORTED,
            Mp4Extractor.FLAG_EMIT_RAW_SUBTITLE_DATA,
        ),
        // .ogg / .oga / .opus
        OggExtractor(),
        // .wav / .wave：自建实现只接 PCM 与 IEEE 浮点，其余变体（G.711 等）交给下面保底
        WavExtractor(),
        Media3WavExtractor(),
    )
}