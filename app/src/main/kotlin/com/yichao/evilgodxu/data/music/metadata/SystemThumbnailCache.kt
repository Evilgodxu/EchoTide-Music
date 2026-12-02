package com.yichao.evilgodxu.data.music.metadata

import android.graphics.Bitmap
import android.util.LruCache

// 略缩图内存缓存，不落盘；键含尺寸，封面重写后需清空
internal object SystemThumbnailCache {

    private data class Key(val audioUri: String, val sizePx: Int)

    /** 驻留字节上限，由堆预算算出 */
    val capacityBytes: Int = coverThumbnailCacheBytes(Runtime.getRuntime().maxMemory())

    private val cache = object : LruCache<Key, Bitmap>(capacityBytes) {
        override fun sizeOf(key: Key, value: Bitmap): Int = value.allocationByteCount
    }

    /** 取已解码略缩图，未命中返回 null */
    fun get(audioUri: String, sizePx: Int): Bitmap? = cache.get(Key(audioUri, sizePx))

    /** 回填解码结果；512 档每首一张 1MB 且没有读方，驻留它只会把字节预算吃满 */
    fun put(audioUri: String, sizePx: Int, bitmap: Bitmap) {
        if (sizePx >= MusicCoverLoader.SYSTEM_THUMBNAIL_MAX_SIZE_PX) return
        cache.put(Key(audioUri, sizePx), bitmap)
    }

    /** 换 URI 时把略缩图改指新 URI，避免闪占位符 */
    fun remap(fromUri: String, toUri: String) {
        for ((key, bitmap) in cache.snapshot().filterKeys { it.audioUri == fromUri }) {
            cache.remove(key)
            cache.put(Key(toUri, key.sizePx), bitmap)
        }
    }

    /** 清空全部驻留结果 */
    fun clear() {
        cache.evictAll()
    }

    /** 驻留封面张数与占用字节，供监控面板显示 */
    fun stats(): CoverCacheStats {
        val snapshot = cache.snapshot()
        // 同一首按多档尺寸各存一份，张数按曲目去重
        return CoverCacheStats(count = snapshot.keys.map { it.audioUri }.toSet().size, bytes = cache.size())
    }
}

// 堆预算先扣 300MB 瞬时峰值，余量才归封面缓存
private const val COVER_CACHE_HEAP_RESERVE_BYTES = 300 * 1024 * 1024

// 驻留下限 32MB，低内存机型用
private const val COVER_CACHE_MIN_BYTES = 32 * 1024 * 1024

// 驻留上限 128MB，图片类常驻不能随堆无限放大
private const val COVER_CACHE_MAX_BYTES = 128 * 1024 * 1024

/** 缓存容量：堆扣 300MB 后夹在 32–128MB */
internal fun coverThumbnailCacheBytes(maxHeapBytes: Long): Int =
    (maxHeapBytes - COVER_CACHE_HEAP_RESERVE_BYTES)
        .coerceIn(COVER_CACHE_MIN_BYTES.toLong(), COVER_CACHE_MAX_BYTES.toLong())
        .toInt()
