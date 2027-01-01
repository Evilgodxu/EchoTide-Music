package com.yichao.evilgodxu.core.common

import kotlinx.coroutines.CancellationException

// 尽力而为的收尾动作：普通失败不影响主流程，协程取消与严重错误照常抛出
inline fun ignoreFailure(block: () -> Unit) {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
    }
}
