package com.yichao.evilgodxu.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.data.cache.CacheInventory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

// manifest 广播默认约 10s 超时，预留余量让 pendingResult 收尾
private const val CLEAN_TIMEOUT_MS = 8_000L

internal fun shouldRunPostUpdateCleanup(action: String?): Boolean =
    action == Intent.ACTION_MY_PACKAGE_REPLACED

/** 应用包被系统替换完成后执行一次与存储页相同的一键清理 */
class UpdateCleanupReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!shouldRunPostUpdateCleanup(intent.action)) return
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        val job = SupervisorJob()
        CoroutineScope(job + Dispatchers.IO).launch {
            try {
                // 清理范围含 UPDATE_PACKAGE，只能在系统读完安装包并完成替换后执行
                withTimeoutOrNull(CLEAN_TIMEOUT_MS) {
                    CacheInventory.clearQuick(appContext)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                CrashLogManager.logException("UpdateCleanupReceiver", "更新后自动清理失败", e)
            } finally {
                pendingResult.finish()
                job.cancel()
            }
        }
    }
}
