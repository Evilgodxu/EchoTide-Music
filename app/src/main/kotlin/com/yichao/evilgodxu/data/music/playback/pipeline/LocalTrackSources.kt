package com.yichao.evilgodxu.data.music.playback.pipeline

import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource
import java.io.File
import java.io.IOException
import java.net.URI

/**
 * 本地条目键到随机读源的解析：支持普通路径、`file://` URI 与交给调用方处理的 `content://` URI。
 * 在线地址不在这里处理，由调用方走 HTTP 读源；其余按本地文件系统路径打开。
 */
internal object LocalTrackSources {

    fun isOnline(sourceKey: String): Boolean =
        sourceKey.startsWith("http://", ignoreCase = true) ||
            sourceKey.startsWith("https://", ignoreCase = true)

    fun isLocal(sourceKey: String): Boolean = !isOnline(sourceKey)

    /**
     * @param openContent 打开 `content://` URI 的实现；返回 null 表示没有接管
     */
    fun open(sourceKey: String, openContent: (String) -> RandomAccessSource?): RandomAccessSource {
        if (isOnline(sourceKey)) throw IOException("在线地址需走 HTTP 读源：$sourceKey")
        if (sourceKey.startsWith(CONTENT_SCHEME)) {
            return openContent(sourceKey) ?: throw IOException("无法打开内容 URI：$sourceKey")
        }
        val path = if (sourceKey.startsWith(FILE_SCHEME)) filePathOf(sourceKey) else sourceKey
        val file = File(path)
        if (!file.isFile) throw IOException("本地音频文件不存在：$path")
        return FileRandomAccessSource(file)
    }

    /** `file://` URI 转文件路径，兼容带转义字符与中文路径 */
    internal fun filePathOf(sourceKey: String): String {
        return try {
            val uri = URI(sourceKey)
            uri.path ?: sourceKey.removePrefix(FILE_SCHEME_PREFIX)
        } catch (_: Exception) {
            sourceKey.removePrefix(FILE_SCHEME_PREFIX)
        }
    }

    private const val CONTENT_SCHEME = "content:"
    private const val FILE_SCHEME = "file:"
    private const val FILE_SCHEME_PREFIX = "file://"
}