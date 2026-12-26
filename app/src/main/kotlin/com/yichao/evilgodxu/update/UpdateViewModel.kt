package com.yichao.evilgodxu.update

import android.app.Application
import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** 更新网关：检查、下载与待更新持久化，ViewModel 不直接触碰网络与安装器 */
internal interface UpdateGateway {
    suspend fun readPending(): UpdateInfo?

    suspend fun checkForUpdate(force: Boolean, onError: (Exception) -> Unit): UpdateInfo?

    suspend fun downloadAndInstall(info: UpdateInfo, onProgress: (Float) -> Unit): Boolean

    suspend fun clearPending()
}

private class AndroidUpdateGateway(
    private val context: Context,
    private val store: UpdateStore,
) : UpdateGateway {
    override suspend fun readPending(): UpdateInfo? = UpdateManager.readPendingUpdate(store)

    override suspend fun checkForUpdate(force: Boolean, onError: (Exception) -> Unit): UpdateInfo? =
        UpdateManager.checkForUpdate(store, context, force, onError)

    override suspend fun downloadAndInstall(info: UpdateInfo, onProgress: (Float) -> Unit): Boolean =
        UpdateManager.downloadAndInstall(store, context, info, onProgress)

    override suspend fun clearPending() = UpdateManager.clearPendingUpdate(store)
}

// 更新状态单例：主页与设置页共用，对话框全局弹出
class UpdateViewModel internal constructor(
    application: Application,
    private val gateway: UpdateGateway,
) : AndroidViewModel(application) {

    constructor(application: Application, updateStore: UpdateStore) : this(
        application = application,
        gateway = AndroidUpdateGateway(application.applicationContext, updateStore),
    )

    private val _updateInfo = MutableStateFlow<UpdateInfo?>(null)
    val updateInfo: StateFlow<UpdateInfo?> = _updateInfo.asStateFlow()

    private val _showUpdateDialog = MutableStateFlow(false)
    val showUpdateDialog: StateFlow<Boolean> = _showUpdateDialog.asStateFlow()

    private val _downloadState = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val downloadState: StateFlow<DownloadState> = _downloadState.asStateFlow()

    init {
        // 冷启动恢复未处理的待更新信息
        viewModelScope.launch {
            val pending = gateway.readPending()
            if (pending != null && _updateInfo.value == null) {
                _updateInfo.value = pending
                _showUpdateDialog.value = true
            }
        }
    }

    // 一次性提示；自动检查静默
    private val _messages = MutableSharedFlow<CheckFeedback>(extraBufferCapacity = 1)
    val messages: Flow<CheckFeedback> = _messages.asSharedFlow()

    enum class CheckFeedback { UP_TO_DATE, ERROR }

    fun checkForUpdate(force: Boolean = false) {
        viewModelScope.launch {
            var checkFailed = false
            val result = gateway.checkForUpdate(force) { checkFailed = true }
            if (result != null) {
                _updateInfo.value = result
                _showUpdateDialog.value = true
                return@launch
            }
            // 仅手动检查提示
            if (!force) return@launch
            _messages.emit(if (checkFailed) CheckFeedback.ERROR else CheckFeedback.UP_TO_DATE)
        }
    }

    fun downloadAndInstall() {
        val info = _updateInfo.value ?: return
        _downloadState.value = DownloadState.Downloading(0f)
        viewModelScope.launch {
            val success = try {
                gateway.downloadAndInstall(info) { progress ->
                    _downloadState.value = if (progress < 0f) {
                        DownloadState.Failed
                    } else {
                        DownloadState.Downloading(progress)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // 异常转失败态，避免界面停在下载中
                com.yichao.evilgodxu.core.common.CrashLogManager.logException(
                    "UpdateViewModel",
                    "更新包下载或安装启动失败: 版本=${info.latestVersion}",
                    e,
                )
                false
            }
            if (success) {
                _downloadState.value = DownloadState.Success
                _showUpdateDialog.value = false
            } else if (_downloadState.value !is DownloadState.Failed) {
                _downloadState.value = DownloadState.Failed
            }
        }
    }

    fun dismissUpdateDialog() {
        _showUpdateDialog.value = false
        _downloadState.value = DownloadState.Idle
        viewModelScope.launch { gateway.clearPending() }
    }
}

// 由宿主 Activity 提供的组合局部
val LocalUpdateViewModel = staticCompositionLocalOf<UpdateViewModel> {
    error("UpdateViewModel is not provided")
}
