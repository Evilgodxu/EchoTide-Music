package com.yichao.evilgodxu.data.music.playback.container.ogg

import com.yichao.evilgodxu.data.music.playback.container.RandomAccessSource

/**
 * 单条逻辑流的 Ogg 包重组。
 *
 * 按所选 serial 过滤页，跨页续接的包保留在 [bytes] 内，页首遗留的续包残段直接丢弃；
 * 稳态复用页缓冲与包缓冲，不按包分配。空包与不完整尾包不返回。
 */
internal class OggPacketReader(
    source: RandomAccessSource,
    private val serialNumber: Long,
) {

    private val pages = OggPageReader(source)

    var bytes: ByteArray = ByteArray(INITIAL_PACKET_BYTES)
        private set

    /** 当前包长度，仅在一次成功的 [next] 后有效 */
    var length: Int = 0
        private set

    /** 当前包首个载荷字节在源内的绝对偏移 */
    var packetStartOffset: Long = 0L
        private set

    /** 当前包起始页在源内的绝对偏移 */
    var packetStartPageOffset: Long = 0L
        private set

    private var nextPageOffset: Long = 0L
    private var pageLoaded: Boolean = false
    private var segmentIndex: Int = 0
    private var bodyOffset: Int = 0
    private var packetActive: Boolean = false
    private var continuing: Boolean = false
    private var discardingContinuation: Boolean = false
    private var streamFinished: Boolean = false
    private var buildingStartOffset: Long = 0L
    private var buildingStartPageOffset: Long = 0L

    /** 从指定页开始读取；续到页间的包残段会在遇到续页标记时丢弃 */
    fun startAt(offset: Long) {
        nextPageOffset = offset
        pageLoaded = false
        segmentIndex = 0
        bodyOffset = 0
        length = 0
        packetActive = false
        continuing = false
        discardingContinuation = false
        streamFinished = false
    }

    /** 读出下一个完整且非空的包；流结束或仅剩截断包时返回 false */
    fun next(): Boolean {
        if (streamFinished) return false
        length = 0
        while (!streamFinished) {
            if (!pageLoaded && !loadNextPage()) {
                streamFinished = true
                length = 0
                return false
            }
            val header = pages.header
            if (segmentIndex >= header.segmentCount) {
                val wasEos = header.isEos
                val pageEnd = header.pageEnd
                pageLoaded = false
                nextPageOffset = pageEnd
                if (wasEos) {
                    streamFinished = true
                    return false
                }
                continue
            }
            val lace = header.laces[segmentIndex]
            if (discardingContinuation) {
                bodyOffset += lace
                segmentIndex++
                if (lace < 255) discardingContinuation = false
                continue
            }
            if (!packetActive) {
                packetActive = true
                buildingStartOffset = header.offset + header.headerSize + bodyOffset
                buildingStartPageOffset = header.offset
                length = 0
            }
            if (lace > 0) {
                ensureCapacity(length + lace)
                System.arraycopy(pages.body, bodyOffset, bytes, length, lace)
                length += lace
            }
            bodyOffset += lace
            segmentIndex++
            if (lace < 255) {
                packetActive = false
                continuing = false
                if (length == 0) continue
                packetStartOffset = buildingStartOffset
                packetStartPageOffset = buildingStartPageOffset
                return true
            }
            if (segmentIndex >= header.segmentCount) {
                continuing = true
                pageLoaded = false
                nextPageOffset = header.pageEnd
            }
        }
        length = 0
        return false
    }

    private fun loadNextPage(): Boolean {
        if (!pages.findNextPage(nextPageOffset, Long.MAX_VALUE, serialNumber)) return false
        val header = pages.header
        nextPageOffset = header.pageEnd
        if (continuing) {
            if (!header.isContinued) {
                packetActive = false
                continuing = false
                length = 0
            }
        } else {
            packetActive = false
            discardingContinuation = header.isContinued
        }
        pageLoaded = true
        segmentIndex = 0
        bodyOffset = 0
        return true
    }

    private fun ensureCapacity(required: Int) {
        if (required <= bytes.size) return
        var capacity = bytes.size
        while (capacity < required) {
            capacity = maxOf(capacity * 2, required)
        }
        bytes = bytes.copyOf(capacity)
    }

    private companion object {
        const val INITIAL_PACKET_BYTES = 4 * 1024
    }
}
