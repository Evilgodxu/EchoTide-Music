package com.yichao.evilgodxu.data.cache

import com.yichao.evilgodxu.data.persistence.PersistedData
import com.yichao.evilgodxu.data.persistence.PersistedFileKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 登记表一致性：写错只会静默出错 */
class StorageRegistryTest {

    // 名称即文件名，重名会读写同一文件
    @Test
    fun `具名持久化数据不重名`() {
        val declared = declaredData()
        assertEquals(declared.size, declared.map { it.name }.toSet().size)
        assertEquals(declared.size, declared.map { it.fileName }.toSet().size)
    }

    // 分类重复会让同一产出拆成两行
    @Test
    fun `具名条目分类不重复`() {
        val categories = StorageRegistry.entries.map { it.category }
        assertEquals(categories.size, categories.toSet().size)
    }

    // 每个分类都必须有落点：具名条目或落点根，二者只能取其一
    @Test
    fun `每个分类都有唯一来源`() {
        val fromEntries = StorageRegistry.entries.map { it.category }
        val fromRoots = StorageRegistry.roots.map { it.category }
        assertEquals(StorageCategory.entries.toSet(), (fromEntries + fromRoots).toSet())
        assertEquals("分类被登记了两次", fromEntries.size, fromEntries.toSet().size)
        assertEquals("落点根重复", fromRoots.size, fromRoots.toSet().size)
        assertTrue("同一分类既是条目又是落点根", fromEntries.none { it in fromRoots })
    }

    // 未登记文件组只放落点根，其余组不得出现落点根
    @Test
    fun `残留分类与落点根一一对应`() {
        val residueRoots = StorageRegistry.roots.map { it.category }
        val unclaimed = StorageCategory.entries.filter { it.group == StorageGroup.UNCLAIMED }.toSet()
        assertEquals(unclaimed, residueRoots.toSet())
    }

    // 只有可清理分类会出现在清理范围，未登记组里只开放缓存目录
    @Test
    fun `可清理分类限于可重建产出`() {
        val expected = StorageCategory.entries.filter { it.clearable }.toSet()
        assertTrue(
            "未登记组只允许缓存目录参与清理",
            expected.filter { it.group == StorageGroup.UNCLAIMED }.toSet() == setOf(StorageCategory.RESIDUE_CACHE),
        )
        assertTrue(
            "音乐库与设置不得可清理",
            expected.none { it.group == StorageGroup.LIBRARY || it.group == StorageGroup.SETTINGS },
        )
    }

    // 文件名由形态推导，错则统计为空
    @Test
    fun `落盘文件名按形态推导`() {
        assertEquals(
            "playlists.json",
            PersistedData("playlists", PersistedFileKind.DATA_STORE_JSON).fileName,
        )
        assertEquals(
            "settings.preferences_pb",
            PersistedData("settings", PersistedFileKind.DATA_STORE).fileName,
        )
        assertEquals(
            "boot_mirror.json",
            PersistedData("boot_mirror.json", PersistedFileKind.APP_FILE).fileName,
        )
    }

    private fun declaredData(): List<PersistedData> = StorageRegistry.entries.mapNotNull { it.persisted }
}
