package com.yichao.evilgodxu.core.data

import com.yichao.evilgodxu.core.data.cache.collectUnclaimedFiles
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 存储页残留扫描：整份主张剪枝，部分主张下钻 */
class StorageResidueTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun `已主张条目剪掉 部分主张目录只收集未主张的文件`() {
        val root = temporaryFolder.newFolder("root")
        val claimedDir = File(root, "claimed").apply { mkdirs() }
        File(claimedDir, "cover.png").writeText("img")
        val nested = File(root, "nested").apply { mkdirs() }
        val claimedFile = File(nested, "keep.txt").apply { writeText("keep") }
        val leftover = File(nested, "leftover.txt").apply { writeText("left") }
        val loose = File(root, "loose.bin").apply { writeText("loose") }
        val plainDir = File(root, "junk").apply { mkdirs() }
        File(plainDir, "inside.txt").writeText("junk")

        val found = collectUnclaimedFiles(
            root,
            setOf(claimedDir.absolutePath, claimedFile.absolutePath),
        ).map { it.absolutePath }.toSet()

        assertEquals(
            setOf(leftover.absolutePath, loose.absolutePath, plainDir.absolutePath),
            found,
        )
    }

    @Test
    fun `全部子项都被主张时没有残留`() {
        val root = temporaryFolder.newFolder("root")
        val claimed = File(root, "claimed.txt").apply { writeText("x") }

        assertTrue(collectUnclaimedFiles(root, setOf(claimed.absolutePath)).isEmpty())
    }

    @Test
    fun `根目录不存在时返回空列表`() {
        val missing = File(temporaryFolder.root, "missing")

        assertTrue(collectUnclaimedFiles(missing, emptySet()).isEmpty())
    }
}