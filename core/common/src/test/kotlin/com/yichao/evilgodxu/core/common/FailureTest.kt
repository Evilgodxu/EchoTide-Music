package com.yichao.evilgodxu.core.common

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FailureTest {

    @Test
    fun `普通异常被忽略`() {
        var continued = false

        ignoreFailure { throw IOException("disk full") }
        continued = true

        assertTrue(continued)
    }

    @Test
    fun `协程取消异常不被吞掉`() = runTest {
        var caught: CancellationException? = null
        try {
            ignoreFailure { throw CancellationException("cancelled") }
        } catch (e: CancellationException) {
            caught = e
        }

        assertEquals("cancelled", caught?.message)
    }

    @Test
    fun `严重错误不被当作普通失败吞掉`() {
        var caught = false
        try {
            ignoreFailure { throw OutOfMemoryError("oom") }
        } catch (_: OutOfMemoryError) {
            caught = true
        }

        assertTrue(caught)
    }
}
