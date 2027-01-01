package com.yichao.evilgodxu.feature.metadata.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yichao.evilgodxu.core.data.proxy.OnlinePlatformRegistry
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore
import com.yichao.evilgodxu.core.model.OnlinePlatformOption

// 平台候选项随音源增删即时变化
@Composable
internal fun rememberOnlinePlatformOptions(proxySourceStore: ProxySourceStore): List<OnlinePlatformOption> {
    val context = LocalContext.current
    val sources by proxySourceStore.sources.collectAsStateWithLifecycle()
    return remember(context, sources) { OnlinePlatformRegistry.options(context, sources) }
}
