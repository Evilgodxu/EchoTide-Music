package com.yichao.evilgodxu.data.music.playback.pipeline

import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.core.net.toUri
import com.yichao.evilgodxu.data.music.playback.container.AudioDemuxer
import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import com.yichao.evilgodxu.data.music.playback.core.TimelineEntry
import com.yichao.evilgodxu.utils.ignoreFailure
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * 生产环境的条目数据源入口：在线地址走 HTTP Range 随机读，内容 URI 经 ContentResolver 打开，
 * 其余按本地文件路径打开。交给 [ContainerTrackOpener] 作为 `openSource`。
 */
internal fun androidTrackSourceOpener(context: Context): (TimelineEntry) -> RandomAccessSource {
    val appContext = context.applicationContext
    return { entry ->
        when {
            LocalTrackSources.isOnline(entry.sourceKey) -> HttpRandomAccessSource.open(entry.sourceKey)
            else -> LocalTrackSources.open(entry.sourceKey) { uri -> openContentSource(appContext, uri) }
        }
    }
}

/**
 * 探测来源是否存在容器层可解出的音轨：只打开并立即关闭容器，不装配解码器。
 * 无音轨或无法识别的视频返回 false，供扫描期剔除只能入列却无法播放的条目。
 */
internal fun hasPlayableAudioTrack(context: Context, sourceKey: String): Boolean {
    val appContext = context.applicationContext
    val source = try {
        if (LocalTrackSources.isOnline(sourceKey)) return false
        LocalTrackSources.open(sourceKey) { uri -> openContentSource(appContext, uri) }
    } catch (_: Exception) {
        return false
    }
    return probeAudioTrack(source)
}

/** 容器层探测：打开即关闭，判定来源是否存在可解音轨 */
internal fun probeAudioTrack(source: RandomAccessSource): Boolean {
    var demuxer: AudioDemuxer? = null
    return try {
        for (container in ContainerTrackOpener.DEFAULT_CONTAINERS) {
            val opened = container.open(source) ?: continue
            demuxer = opened
            break
        }
        demuxer != null
    } catch (_: Exception) {
        false
    } finally {
        val opened = demuxer
        if (opened != null) ignoreFailure { opened.close() } else ignoreFailure { source.close() }
    }
}

/** 经 ContentResolver 打开内容 URI 的随机读源；长度未知或不可寻址时返回 null */
private fun openContentSource(context: Context, uriString: String): RandomAccessSource? {
    val uri = uriString.toUri()
    val descriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
    val stream = ParcelFileDescriptor.AutoCloseInputStream(descriptor)
    val size = descriptor.statSize
    if (size <= 0L) {
        ignoreFailure { stream.close() }
        throw IOException("内容 URI 没有可用长度：$uriString")
    }
    return ContentUriRandomAccessSource(stream.channel, size) { stream.close() }
}

/**
 * 内容 URI 的随机读源：文件描述符经 AutoCloseInputStream 持有，关闭流即释放描述符。
 * 与 [FileRandomAccessSource] 同样以绝对偏移直读通道，单线程访问。
 */
private class ContentUriRandomAccessSource(
    private val channel: FileChannel,
    override val size: Long,
    private val closer: () -> Unit,
) : RandomAccessSource {

    override fun read(offset: Long, target: ByteBuffer, length: Int): Int {
        require(offset >= 0) { "读取偏移不能为负：$offset" }
        require(length >= 0) { "读取长度不能为负：$length" }
        if (length == 0 || target.remaining() <= 0) return 0
        if (offset >= size) return 0
        val limit = minOf(length.toLong(), size - offset, target.remaining().toLong()).toInt()
        val slice = target.duplicate()
        slice.limit(slice.position() + limit)
        val read = channel.read(slice, offset)
        if (read > 0) target.position(target.position() + read)
        return read.coerceAtLeast(0)
    }

    override fun close() {
        ignoreFailure { closer() }
    }
}