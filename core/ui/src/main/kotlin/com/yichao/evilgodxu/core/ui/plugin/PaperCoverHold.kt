package com.yichao.evilgodxu.core.ui.plugin

import androidx.compose.ui.graphics.ImageBitmap

/** 按字节预算淘汰的内存 LRU：用于跨页面暂存最近显示的封面位图，切页时无需重新取图闪占位。 */
internal class ByteBudgetLruCache<V>(
    private val maxBytes: Long,
    private val bytesOf: (V) -> Long,
) {
    private val map = LinkedHashMap<String, V>(16, 0.75f, true)
    private var totalBytes: Long = 0L

    @Synchronized
    fun get(key: String): V? = map[key]

    @Synchronized
    fun put(key: String, value: V) {
        val bytes = bytesOf(value).coerceAtLeast(1L)
        if (bytes > maxBytes) {
            removeInternal(key)
            return
        }
        val old = map.put(key, value)
        if (old != null) totalBytes -= bytesOf(old)
        totalBytes += bytes
        val iterator = map.entries.iterator()
        while (totalBytes > maxBytes && iterator.hasNext()) {
            val eldest = iterator.next()
            totalBytes -= bytesOf(eldest.value)
            iterator.remove()
        }
    }

    @Synchronized
    fun remove(key: String) {
        removeInternal(key)
    }

    private fun removeInternal(key: String) {
        val removed = map.remove(key) ?: return
        totalBytes -= bytesOf(removed)
    }
}

internal val PaperCoverHold: ByteBudgetLruCache<ImageBitmap> =
    ByteBudgetLruCache(maxBytes = 24L * 1024L * 1024L) { bitmap ->
        bitmap.width.toLong() * bitmap.height.toLong() * 4L
    }
