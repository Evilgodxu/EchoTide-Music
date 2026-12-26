package com.yichao.evilgodxu.feature.metadata

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yichao.evilgodxu.core.data.proxy.OnlinePlatformRegistry
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore
import com.yichao.evilgodxu.core.model.OnlinePlatformOption

// 元数据页内部的音源存储出口，仅由 MetadataScreen 显式入参提供，供页内共享对话框读取平台候选
internal val LocalMetadataProxySourceStore = staticCompositionLocalOf<ProxySourceStore> {
    error("Metadata ProxySourceStore is not provided")
}

@Composable
internal fun rememberOnlinePlatformOptions(): List<OnlinePlatformOption> {
    val context = LocalContext.current
    val sources by LocalMetadataProxySourceStore.current.sources.collectAsStateWithLifecycle()
    return remember(context, sources) { OnlinePlatformRegistry.options(context, sources) }
}
