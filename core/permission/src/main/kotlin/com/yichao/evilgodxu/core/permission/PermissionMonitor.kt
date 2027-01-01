package com.yichao.evilgodxu.core.permission

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

// 权限类型：特殊权限走设置页，运行时走弹窗
enum class PermissionType {
    OVERLAY,                 // 悬浮窗（系统特殊权限）
    MANAGE_EXTERNAL_STORAGE, // 全部文件（系统特殊权限）
    WRITE_SETTINGS,          // 修改系统设置（系统特殊权限）
    MEDIA_AUDIO,             // 音乐访问（运行时权限）
    MEDIA_IMAGES,            // 图片访问（运行时权限）
    NOTIFICATIONS,           // 通知（运行时权限，系统页改写授权态）
}

// 媒体权限 Android 13 起按类型拆分，Android 12/12L 统一申请外部存储读取
fun mediaAudioPermission(): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_AUDIO
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

fun mediaImagePermission(): String =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.READ_MEDIA_IMAGES
    } else {
        Manifest.permission.READ_EXTERNAL_STORAGE
    }

// 前台播放通知与锁屏控制依赖它
// 权限值在编译期已内联；直接写字面量避免 minSdk 31 下引用 API 33 常量触发 InlinedApi
private const val POST_NOTIFICATIONS_PERMISSION = "android.permission.POST_NOTIFICATIONS"

// 前台播放通知与锁屏控制依赖它
fun notificationPermission(): String = POST_NOTIFICATIONS_PERMISSION

class PermissionMonitor(private val context: Context) {

    fun isOverlayGranted(): Boolean = Settings.canDrawOverlays(context)

    fun isAllFilesGranted(): Boolean = Environment.isExternalStorageManager()

    fun isWriteSettingsGranted(): Boolean = Settings.System.canWrite(context)

    fun isMediaAudioGranted(): Boolean =
        context.checkSelfPermission(mediaAudioPermission()) == PackageManager.PERMISSION_GRANTED

    fun isMediaImageGranted(): Boolean = hasImageAccess(context)

    // Android 13 以下没有通知运行时权限，默认视为已授权
    fun isNotificationGranted(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            context.checkSelfPermission(notificationPermission()) == PackageManager.PERMISSION_GRANTED

    fun isGranted(permissionType: PermissionType): Boolean = when (permissionType) {
        PermissionType.OVERLAY -> isOverlayGranted()
        PermissionType.MANAGE_EXTERNAL_STORAGE -> isAllFilesGranted()
        PermissionType.WRITE_SETTINGS -> isWriteSettingsGranted()
        PermissionType.MEDIA_AUDIO -> isMediaAudioGranted()
        PermissionType.MEDIA_IMAGES -> isMediaImageGranted()
        PermissionType.NOTIFICATIONS -> isNotificationGranted()
    }

    // 持续监控指定权限，直到授权后返回 true
    fun monitorPermission(permissionType: PermissionType, intervalMs: Long = 500): Flow<Boolean> = flow {
        while (true) {
            val granted = isGranted(permissionType)
            emit(granted)
            if (granted) break
            delay(intervalMs)
        }
    }.flowOn(Dispatchers.IO)
}
