package com.yichao.evilgodxu.data.music.playback.audio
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
