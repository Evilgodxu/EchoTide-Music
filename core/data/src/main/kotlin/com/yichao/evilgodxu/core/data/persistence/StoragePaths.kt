package com.yichao.evilgodxu.core.data.persistence


/** 共享目录名与前缀，只在此处定义 */
object StoragePaths {

    /** 歌曲缓存目录名 */
    const val AUDIO_DIR_NAME = "Audio"

    /** 更新包目录：避开系统 Download，仅下载时落盘 */
    const val UPDATE_DIR_NAME = "update"

    /** 第三方 UI 插件包与解压资源目录 */
    const val UI_PLUGIN_DIR_NAME = "ui_plugins"

    /** 系统基线配置文件前缀，由 profileinstaller 写入 filesDir */
    val PROFILE_FILE_PREFIXES = listOf("profile")

    /** 频谱图分享中转文件前缀，须与产出方一致 */
    const val SPECTRUM_SHARE_FILE_PREFIX = "spectrum"

    /** 中转文件前缀，须与各产出方一致 */
    val TEMP_FILE_PREFIXES = listOf(
        "download",
        "upgrade",
        "metadata",
        SPECTRUM_SHARE_FILE_PREFIX,
    )
}
