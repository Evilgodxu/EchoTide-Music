package com.yichao.evilgodxu.core.permission

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.net.toUri

/** 图片访问（含 Android 14 仅选中照片），选封面时申请 */
fun hasImageAccess(context: Context): Boolean =
    context.checkSelfPermission(mediaImagePermission()) == PackageManager.PERMISSION_GRANTED ||
        // 「仅选中照片」是 Android 14 才有的局部授权态，低版本没有该权限
        (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            context.checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) ==
            PackageManager.PERMISSION_GRANTED)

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
