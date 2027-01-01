package com.yichao.evilgodxu.core.data

import com.yichao.evilgodxu.core.data.download.copyWithProgress
import com.yichao.evilgodxu.core.data.download.percentProgressReporter
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 复制流按累计字节上报整体进度，总量未知时只回调 null */
class CopyWithProgressTest {

    @Test
    fun `分段复制按整体工作量换算进度`() {
        val source = ByteArray(200) { it.toByte() }
        val temp = ByteArrayOutputStream()
        val output = ByteArrayOutputStream()
        val reported = mutableListOf<Float?>()
        // 源与落盘各 200 字节，整体 400 字节
        copyWithProgress(
            ByteArrayInputStream(source),
            temp,
            offsetBytes = 0L,
            totalBytes = 400L,
        ) { reported.add(it) }
        copyWithProgress(
            ByteArrayInputStream(temp.toByteArray()),
            output,
            offsetBytes = 200L,
            totalBytes = 400L,
        ) { reported.add(it) }
        assertEquals(listOf(0.5f, 1f), reported)
        assertArrayEquals(source, output.toByteArray())
    }

    @Test
    fun `总量未知时进度恒为 null`() {
        val output = ByteArrayOutputStream()
        val reported = mutableListOf<Float?>()
        val copied = copyWithProgress(
            ByteArrayInputStream(ByteArray(150_000)),
            output,
            offsetBytes = 0L,
            totalBytes = -1L,
        ) { reported.add(it) }
        assertEquals(150_000L, copied)
        assertTrue(reported.isNotEmpty())
        assertTrue(reported.all { it == null })
    }

    @Test
    fun `多块复制进度单调递增且以满进度收尾`() {
        val source = ByteArray(200_000) { it.toByte() }
        val output = ByteArrayOutputStream()
        val reported = mutableListOf<Float>()
        copyWithProgress(
            ByteArrayInputStream(source),
            output,
            offsetBytes = 0L,
            totalBytes = source.size.toLong(),
        ) { progress -> progress?.let(reported::add) }
        assertTrue(reported.size > 1)
        assertEquals(reported.sorted(), reported)
        assertEquals(1f, reported.last())
        assertArrayEquals(source, output.toByteArray())
    }

    @Test
    fun `实际字节超过声明总量时进度封顶为满`() {
        val reported = mutableListOf<Float?>()
        copyWithProgress(
            ByteArrayInputStream(ByteArray(10)),
            ByteArrayOutputStream(),
            offsetBytes = 0L,
            totalBytes = 4L,
        ) { reported.add(it) }
        assertTrue(reported.all { it == 1f })
    }

    @Test
    fun `空流不回调进度且复制字节为零`() {
        val reported = mutableListOf<Float?>()
        val copied = copyWithProgress(
            ByteArrayInputStream(ByteArray(0)),
            ByteArrayOutputStream(),
            offsetBytes = 0L,
            totalBytes = 100L,
        ) { reported.add(it) }
        assertEquals(0L, copied)
        assertTrue(reported.isEmpty())
    }

    @Test
    fun `总字节不是正数时视为总量未知`() {
        val reported = mutableListOf<Float?>()
        copyWithProgress(
            ByteArrayInputStream(ByteArray(8)),
            ByteArrayOutputStream(),
            offsetBytes = 0L,
            totalBytes = 0L,
        ) { reported.add(it) }
        assertEquals(1, reported.size)
        assertNull(reported.single())
    }

    @Test
    fun `百分比去重只在整数百分比变化时回调`() {
        val reported = mutableListOf<Float?>()
        val reporter = percentProgressReporter { reported.add(it) }

        reporter(0.001f)
        reporter(0.009f)
        reporter(0.01f)
        reporter(0.019f)
        reporter(0.5f)
        reporter(1f)
        reporter(1f)

        assertEquals(listOf(0.001f, 0.01f, 0.5f, 1f), reported)
    }

    @Test
    fun `null 进度连续只报一次且与数值切换互不去重`() {
        val reported = mutableListOf<Float?>()
        val reporter = percentProgressReporter { reported.add(it) }

        reporter(null)
        reporter(null)
        reporter(0f)
        reporter(null)
        reporter(null)
        reporter(0f)

        assertEquals(listOf(null, 0f, null, 0f), reported)
    }
}