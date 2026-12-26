package com.yichao.evilgodxu.update

import android.content.Context
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.yichao.evilgodxu.core.audio.codec.NativeCodec
import com.yichao.evilgodxu.core.common.CrashLogManager
import kotlinx.coroutines.CancellationException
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

    suspend fun downloadAndInstall(info: UpdateInfo, variant: UpdateVariant, onProgress: (Float) -> Unit): Boolean

    suspend fun clearPending()
}

private class AndroidUpdateGateway(
    private val context: Context,
    private val store: UpdateStore,
) : UpdateGateway {
    override suspend fun readPending(): UpdateInfo? = UpdateManager.readPendingUpdate(store)

    override suspend fun checkForUpdate(force: Boolean, onError: (Exception) -> Unit): UpdateInfo? =
        UpdateManager.checkForUpdate(store, context, force, onError)

    override suspend fun downloadAndInstall(
        info: UpdateInfo,
        variant: UpdateVariant,
        onProgress: (Float) -> Unit,
    ): Boolean = UpdateManager.downloadAndInstall(store, context, info, variant, onProgress)

    override suspend fun clearPending() = UpdateManager.clearPendingUpdate(store)
}

// 更新状态单例：主页与设置页共用，对话框全局弹出
class UpdateViewModel internal constructor(
    private val gateway: UpdateGateway,
    private val defaultVariant: UpdateVariant,
) : ViewModel() {

    constructor(context: Context, updateStore: UpdateStore) : this(
        gateway = AndroidUpdateGateway(context.applicationContext, updateStore),
        defaultVariant = if (NativeCodec.lossyCodecsBuilt) UpdateVariant.Full else UpdateVariant.Standard,
    )

    private val _updateInfo = MutableStateFlow<UpdateInfo?>(null)
    val updateInfo: StateFlow<UpdateInfo?> = _updateInfo.asStateFlow()

    private val _selectedVariant = MutableStateFlow(defaultVariant)
    val selectedVariant: StateFlow<UpdateVariant> = _selectedVariant.asStateFlow()

    private val _showUpdateDialog = MutableStateFlow(false)
    val showUpdateDialog: StateFlow<Boolean> = _showUpdateDialog.asStateFlow()

    private val _downloadState = MutableStateFlow<DownloadState>(DownloadState.Idle)
    val downloadState: StateFlow<DownloadState> = _downloadState.asStateFlow()

    init {
        // 冷启动恢复未处理的待更新信息
        viewModelScope.launch {
            val pending = gateway.readPending()
            if (pending != null && _updateInfo.value == null) {
                _selectedVariant.value = pending.resolvedVariant(defaultVariant)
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
                _selectedVariant.value = result.resolvedVariant(_selectedVariant.value)
                _updateInfo.value = result
                _showUpdateDialog.value = true
                return@launch
            }
            // 仅手动检查提示
            if (!force) return@launch
            _messages.emit(if (checkFailed) CheckFeedback.ERROR else CheckFeedback.UP_TO_DATE)
        }
    }

    fun selectVariant(variant: UpdateVariant) {
        if (_downloadState.value is DownloadState.Downloading) return
        val info = _updateInfo.value ?: return
        if (info.packageFor(variant) != null) {
            _selectedVariant.value = variant
        }
    }

    fun downloadAndInstall() {
        val info = _updateInfo.value ?: return
        if (_downloadState.value is DownloadState.Downloading) return
        val variant = info.resolvedVariant(_selectedVariant.value)
        _downloadState.value = DownloadState.Downloading(0f)
        viewModelScope.launch {
            val success = try {
                gateway.downloadAndInstall(info, variant) { progress ->
                    _downloadState.value = if (progress < 0f) {
                        DownloadState.Failed
                    } else {
                        DownloadState.Downloading(progress)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // 异常转失败态，避免界面停在下载中
                CrashLogManager.logException(
                    "UpdateViewModel",
                    "更新包下载或安装启动失败: 版本=${info.latestVersion} 变体=$variant",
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
        _selectedVariant.value = defaultVariant
        viewModelScope.launch { gateway.clearPending() }
    }
}

// 由宿主 Activity 提供的组合局部
val LocalUpdateViewModel = staticCompositionLocalOf<UpdateViewModel> {
    error("UpdateViewModel is not provided")
}
