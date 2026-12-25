package com.yichao.evilgodxu.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import com.yichao.evilgodxu.data.music.proxy.OnlinePlatformOption
import com.yichao.evilgodxu.data.music.proxy.OnlinePlatformRegistry
import com.yichao.evilgodxu.data.music.proxy.ProxySourceSpec

// 界面层代理源列表出口：共享对话框只认这份列表，不直接持数据层存储；由应用根部收集后提供
val LocalProxySources = staticCompositionLocalOf<List<ProxySourceSpec>> { emptyList() }

// 平台候选项随音源增删即时变化
@Composable
public fun rememberOnlinePlatformOptions(): List<OnlinePlatformOption> {
    val context = LocalContext.current
    val sources = LocalProxySources.current
    return remember(context, sources) { OnlinePlatformRegistry.options(context, sources) }
}
