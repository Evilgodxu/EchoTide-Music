package com.yichao.evilgodxu.utils

// 尽力而为的收尾动作：失败不影响主流程，也不必留下无人观察的 Result
internal inline fun ignoreFailure(block: () -> Unit) {
    try {
        block()
    } catch (_: Throwable) {
    }
}
