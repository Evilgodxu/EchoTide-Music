package com.yichao.evilgodxu.update

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStore
import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.data.persistence.JsonSerializer
import com.yichao.evilgodxu.core.data.persistence.UPDATE_STORE
import com.yichao.evilgodxu.core.data.persistence.catchPersistenceIo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable
internal data class PendingPackageEntry(
    val variant: String,
    val url: String,
    val sha256: String = "",
)

@Serializable
internal data class UpdateArchive(
    val lastCheckDay: String? = null,
    val pendingVersion: String? = null,
    val pendingChangelog: String = "",
    val pendingPackages: List<PendingPackageEntry> = emptyList(),
    val ignoredVersion: String? = null,
)

private val Context.updateDataStore: DataStore<UpdateArchive> by dataStore(
    fileName = "${UPDATE_STORE.name}.json",
    serializer = JsonSerializer(UpdateArchive.serializer(), UpdateArchive()),
    corruptionHandler = ReplaceFileCorruptionHandler { throwable ->
        CrashLogManager.logException("UpdateStore", "更新信息数据损坏，已重置", throwable)
        UpdateArchive()
    },
)

/** 尚未处理的待更新信息，含本次 Release 实际提供的全部变体包 */
data class PendingUpdate(
    val version: String,
    val packages: List<UpdatePackage>,
    val changelog: String,
)

internal fun pendingPackagesOf(entries: List<PendingPackageEntry>): List<UpdatePackage> =
    entries.mapNotNull { entry ->
        val variant = UpdateVariant.entries.firstOrNull { it.name == entry.variant } ?: return@mapNotNull null
        val url = entry.url.trim()
        if (url.isBlank()) return@mapNotNull null
        UpdatePackage(variant = variant, downloadUrl = url, sha256 = entry.sha256.trim().lowercase())
    }.distinctBy { it.variant }

// 待更新必须具备版本号与至少一个有效安装包，缺一项按无待更新处理
internal fun pendingUpdateOf(
    version: String?,
    entries: List<PendingPackageEntry>,
    changelog: String,
): PendingUpdate? {
    val trimmedVersion = version?.trim().orEmpty()
    val packages = pendingPackagesOf(entries)
    if (trimmedVersion.isBlank() || packages.isEmpty()) return null
    return PendingUpdate(version = trimmedVersion, packages = packages, changelog = changelog)
}

/** 更新检查持久化：检查日、待更新（双变体）与忽略版本原子写入 */
class UpdateStore(context: Context, scope: CoroutineScope) {

    private val appContext = context.applicationContext

    private val archive = appContext.updateDataStore.data
        .catchPersistenceIo("UpdateStore") { UpdateArchive() }

    // 预热读盘，首屏即可用
    init {
        scope.launch { archive.first() }
    }

    suspend fun shouldCheckUpdate(today: String): Boolean =
        archive.first().lastCheckDay != today

    suspend fun ignoredVersion(): String? =
        archive.first().ignoredVersion

    suspend fun readPending(): PendingUpdate? {
        val value = archive.first()
        return pendingUpdateOf(
            version = value.pendingVersion,
            entries = value.pendingPackages,
            changelog = value.pendingChangelog,
        )
    }

    /** 记录检查日；pending 为空表示无更新 */
    suspend fun recordCheck(today: String, pending: PendingUpdate?) {
        appContext.updateDataStore.updateData { archive ->
            archive.copy(
                lastCheckDay = today,
                pendingVersion = pending?.version,
                pendingChangelog = pending?.changelog.orEmpty(),
                pendingPackages = pending?.packages.orEmpty().map {
                    PendingPackageEntry(it.variant.name, it.downloadUrl, it.sha256)
                },
            )
        }
    }

    suspend fun clearPending() {
        appContext.updateDataStore.updateData { archive ->
            archive.copy(
                pendingVersion = null,
                pendingChangelog = "",
                pendingPackages = emptyList(),
            )
        }
    }
}
