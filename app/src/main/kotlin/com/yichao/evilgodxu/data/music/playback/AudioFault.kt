package com.yichao.evilgodxu.data.music.playback

import androidx.media3.common.PlaybackException
import com.yichao.evilgodxu.data.music.playback.container.DemuxException
import com.yichao.evilgodxu.data.music.playback.pipeline.PcmTrackWriteException
import java.io.IOException

/** 链路异常归属：面板只报断在哪一环，具体原因由错误横幅给出 */
enum class AudioFault {
    NONE,
    FILE,
    DECODE,
    OUTPUT,
    DEVICE,
}

/**
 * 播放器错误码归到链路环节。
 * 读写源、解析容器归文件；解码器与解码过程归解码；音频轨归输出。
 */
internal fun audioFaultOf(errorCode: Int): AudioFault = when (errorCode) {
    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
    PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
    PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
    PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED,
    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
    PlaybackException.ERROR_CODE_TIMEOUT -> AudioFault.FILE

    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
    PlaybackException.ERROR_CODE_DRM_UNSPECIFIED,
    PlaybackException.ERROR_CODE_DRM_SCHEME_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED,
    PlaybackException.ERROR_CODE_DRM_CONTENT_ERROR,
    PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED,
    PlaybackException.ERROR_CODE_DRM_DISALLOWED_OPERATION,
    PlaybackException.ERROR_CODE_DRM_SYSTEM_ERROR,
    PlaybackException.ERROR_CODE_DRM_DEVICE_REVOKED,
    PlaybackException.ERROR_CODE_DRM_LICENSE_EXPIRED -> AudioFault.DECODE

    PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
    PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED,
    PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_WRITE_FAILED,
    PlaybackException.ERROR_CODE_AUDIO_TRACK_OFFLOAD_INIT_FAILED -> AudioFault.OUTPUT

    // 会话侧与未分类错误本应用少见，按输出侧收口，不误报为源文件问题
    else -> AudioFault.OUTPUT
}

/**
 * 自研引擎的异常归属：读写源、解析容器归文件；解码器异常归解码；
 * 音频轨写入、独占链路与其余输出类异常归输出。独占链路故障由服务另行记为 DEVICE。
 */
internal fun audioFaultOf(error: Throwable): AudioFault = when (error) {
    is DemuxException, is IOException -> AudioFault.FILE
    is PcmTrackWriteException, is AudioTrackOutput.WriteException -> AudioFault.OUTPUT
    is IllegalArgumentException -> AudioFault.DECODE
    else -> {
        val name = error::class.java.simpleName
        when {
            name.contains("Decoder", ignoreCase = true) -> AudioFault.DECODE
            name.contains("Usb", ignoreCase = true) -> AudioFault.DEVICE
            else -> AudioFault.OUTPUT
        }
    }
}
