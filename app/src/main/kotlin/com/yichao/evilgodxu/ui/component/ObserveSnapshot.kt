package com.yichao.evilgodxu.ui.component

import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.merge

/**
 * 观察源状态：Compose 快照读数由 snapshotFlow 跟踪，数据层 StateFlow 更新时立即重算一次。
 * 数据层逐步去 Compose 依赖期间，同时存在两种可观察来源，适配器用这一个入口合成数据流。
 */
internal fun <T> observeSnapshot(vararg triggers: Flow<*>, snapshot: () -> T): Flow<T> =
    merge(
        snapshotFlow(snapshot),
        combine(triggers.asList()) { snapshot() },
    ).distinctUntilChanged()