package com.yichao.evilgodxu.core.permission

import android.content.Context
import android.content.Intent
import com.yichao.evilgodxu.core.common.ignoreFailure

/** 拉起全部文件授权页并登记授权返回监控；启动器回调由调用方持有 */
fun requestAllFilesAccess(context: Context, launch: (Intent) -> Unit) {
    PermissionReturnMonitor.watch(context, PermissionType.MANAGE_EXTERNAL_STORAGE)
    ignoreFailure { launch(allFilesAccessIntent(context)) }
}
