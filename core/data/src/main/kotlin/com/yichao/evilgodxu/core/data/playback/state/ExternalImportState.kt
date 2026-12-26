package com.yichao.evilgodxu.core.data.playback.state


/** 外部打开/分享音频的导入状态，界面据此展示进度对话框 */
sealed interface ExternalImportState {
    data object Idle : ExternalImportState

    /** 复制前的准备与起播阶段；title 尚未解析时为空串 */
    data class Preparing(val title: String) : ExternalImportState

    /** 文件复制中；progress 为 null 表示总量未知，界面显示不确定进度 */
    data class Copying(val title: String, val progress: Float?) : ExternalImportState
}
