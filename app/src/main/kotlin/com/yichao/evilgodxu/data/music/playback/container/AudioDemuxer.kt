package com.yichao.evilgodxu.data.music.playback.container

import java.nio.ByteBuffer

/** 容器结构错误；数据源 IO 异常沿原调用栈抛出，不在此吞掉 */
internal sealed class DemuxException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause) {
    class MalformedContainer(
        message: String,
        cause: Throwable? = null,
    ) : DemuxException(message, cause)

    class UnsupportedContainer(message: String) : DemuxException(message)
}

/** 读出一包所需的结果，单例避免热路径分配 */
internal sealed interface DemuxRead {
    data object Packet : DemuxRead
    data object EndOfStream : DemuxRead
}

/**
 * 可复用的包承载：调用方持有一份缓冲与一个实例循环读取，
 * 解复用器在每次 [AudioDemuxer.read] 时改写元数据并调整 [payload] 读写窗口。
 * 读出成功时 [payload] 处于可读状态（position=0, limit=包长），末尾时窗口为空。
 */
internal class PacketBuffer(
    val payload: ByteBuffer,
) {
    var timeUs: Long = 0L
        internal set

    var durationUs: Long = 0L
        internal set

    var isKeyframe: Boolean = true
        internal set
}

/**
 * 单轨音频解复用器。
 *
 * [open] 成功的实现接管数据源生命周期；读、定位均为阻塞 IO，调用方负责放在 IO 线程。
 */
internal interface AudioDemuxer : AutoCloseable {
    val info: AudioStreamInfo

    val seekIndex: SeekIndex

    /** 定位到索引解析出的合法字节偏移，返回实际落点 */
    fun seek(timeUs: Long): SeekTarget

    /** 读下一包到 [packet]；容量不足以容纳一帧时抛 [IllegalArgumentException] */
    fun read(packet: PacketBuffer): DemuxRead

    override fun close() = Unit
}

/**
 * 容器探测入口：依次尝试各容器，首个识别并成功打开的接管数据源。
 *
 * 返回 null 表示不是本容器或本实现不接管该变体，调用方可继续尝试后续格式；
 * 已确认容器身份但结构损坏时抛出异常，让错误落到具体容器上而不是泛化为不支持。
 */
internal fun interface ContainerOpener {
    fun open(source: RandomAccessSource): AudioDemuxer?
}
