package com.yichao.evilgodxu.core.data.playback.store

import java.io.IOException
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackStateStoreTest {

    @Test
    fun `写入进行中连续快照合并为最新且不并发写`() = runTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val gate = CompletableDeferred<Unit>()
            val firstStarted = CompletableDeferred<Unit>()
            val active = AtomicInteger(0)
            val maxActive = AtomicInteger(0)
            val written = Collections.synchronizedList(mutableListOf<Long>())
            val store = PlaybackStateStore(
                scope = { scope },
                context = { null },
                writeSnapshot = { snapshot ->
                    val now = active.incrementAndGet()
                    maxActive.updateAndGet { prev -> maxOf(prev, now) }
                    try {
                        if (snapshot.position == 1L) {
                            firstStarted.complete(Unit)
                            gate.await()
                        }
                        written += snapshot.position
                    } finally {
                        active.decrementAndGet()
                    }
                },
            )

            store.persist("uri", 1L, 0)
            firstStarted.await()
            store.persist("uri", 2L, 0)
            store.persist("uri", 3L, 0)
            gate.complete(Unit)
            val job = store.inFlightWrite!!
            job.join()

            assertTrue(job.isCompleted)
            assertEquals(1, maxActive.get())
            assertEquals(listOf(1L, 3L), written.toList())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `写入 IO 失败后下次 persist 能重新落盘`() = runTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val calls = AtomicInteger(0)
            val written = Collections.synchronizedList(mutableListOf<Long>())
            val store = PlaybackStateStore(
                scope = { scope },
                context = { null },
                writeSnapshot = { snapshot ->
                    if (calls.incrementAndGet() == 1) throw IOException("disk full")
                    written += snapshot.position
                },
            )

            store.persist("uri", 10L, 1)
            store.inFlightWrite!!.join()
            store.persist("uri", 20L, 1)
            val secondJob = store.inFlightWrite!!
            secondJob.join()

            assertTrue(secondJob.isCompleted)
            assertEquals(2, calls.get())
            assertEquals(listOf(20L), written.toList())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `写入抛取消异常时不吞取消也不空转`() = runTest {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val calls = AtomicInteger(0)
            val store = PlaybackStateStore(
                scope = { scope },
                context = { null },
                writeSnapshot = {
                    calls.incrementAndGet()
                    throw CancellationException("cancel")
                },
            )

            store.persist("uri", 1L, 0)
            val job = store.inFlightWrite!!
            job.join()

            assertTrue(job.isCancelled)
            assertEquals(1, calls.get())
        } finally {
            scope.cancel()
        }
    }
}
