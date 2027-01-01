package com.yichao.evilgodxu.core.data.playback.search

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.sync.Mutex
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchHistoryPersistenceTest {

    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `空历史写入后删除落盘文件不残留14字节空容器`() = runTest(dispatcher) {
        val emptyArchiveBytes = "{\"entries\":[]}".toByteArray(Charsets.UTF_8)
        assertEquals(14, emptyArchiveBytes.size)
        var persisted: ByteArray? = "旧历史".toByteArray(Charsets.UTF_8)
        var deleteCount = 0

        writeSearchHistoryEntries(
            entries = emptyList(),
            lock = Mutex(),
            writeArchive = { persisted = "{\"entries\":[]}".toByteArray(Charsets.UTF_8) },
            deleteArchiveFile = {
                deleteCount++
                persisted = null
            },
        )

        assertEquals(1, deleteCount)
        assertNull(persisted)
    }

    @Test
    fun `非空历史写入后保留落盘文件且不触发删除`() = runTest(dispatcher) {
        var persisted: ByteArray? = null
        var deleteCount = 0

        writeSearchHistoryEntries(
            entries = listOf("周杰伦"),
            lock = Mutex(),
            writeArchive = { persisted = it.joinToString().toByteArray(Charsets.UTF_8) },
            deleteArchiveFile = { deleteCount++ },
        )

        assertEquals(0, deleteCount)
        assertNotNull(persisted)
        assertEquals("周杰伦", persisted!!.decodeToString())
    }

    @Test
    fun `并发清空与新增共用锁串行执行后新增内容不被误删`() = runTest(dispatcher) {
        val lock = Mutex()
        val clearWritten = CompletableDeferred<Unit>()
        val releaseClear = CompletableDeferred<Unit>()
        var persisted: ByteArray? = "旧词".toByteArray(Charsets.UTF_8)
        var deletedAfterNewWrite = false

        val clearJob = async {
            writeSearchHistoryEntries(
                entries = emptyList(),
                lock = lock,
                writeArchive = {
                    clearWritten.complete(Unit)
                    releaseClear.await()
                },
                deleteArchiveFile = { persisted = null },
            )
        }
        clearWritten.await()

        val addJob = async {
            writeSearchHistoryEntries(
                entries = listOf("新词"),
                lock = lock,
                writeArchive = {
                    persisted = it.joinToString().toByteArray(Charsets.UTF_8)
                    if (!clearJob.isCompleted) deletedAfterNewWrite = true
                },
                deleteArchiveFile = {},
            )
        }
        runCurrent()
        // 清空仍持锁阻塞时，新增不得进入写盘
        assertFalse(addJob.isCompleted)
        assertEquals("旧词", persisted!!.decodeToString())

        releaseClear.complete(Unit)
        advanceUntilIdle()

        assertFalse(deletedAfterNewWrite)
        assertEquals("新词", persisted!!.decodeToString())
    }
}
