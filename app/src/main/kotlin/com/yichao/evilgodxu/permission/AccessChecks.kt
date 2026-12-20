package com.yichao.evilgodxu.permission

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Environment
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.net.toUri

/** 通知使用权：同步播放读取并控制其他应用的媒体会话 */
fun hasNotificationListenerAccess(context: Context): Boolean =
    NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

/** 通知使用权系统授权页 */
fun notificationListenerSettingsIntent(): Intent =
    Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)

/** 图片访问（含 Android 14 仅选中照片），选封面时申请 */
fun hasImageAccess(context: Context): Boolean =
    context.checkSelfPermission(mediaImagePermission()) == PackageManager.PERMISSION_GRANTED ||
        context.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) ==
        PackageManager.PERMISSION_GRANTED

/** 是否已获全部文件访问；申请走 rememberAllFilesAccessRequest */
fun hasAllFilesAccess(): Boolean = Environment.isExternalStorageManager()

/** 文件写操作前置：缺权限就地申请并返回 false */
fun ensureTrackFileWritable(onRequestAccess: () -> Unit): Boolean {
    if (hasAllFilesAccess()) return true
    onRequestAccess()
    return false
}

/** 全部文件访问的系统授权页 */
fun allFilesAccessIntent(context: Context): Intent = Intent(
    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
    "package:${context.packageName}".toUri(),
)
