package com.yichao.evilgodxu.core.model


/** 批量任务（增益重算、混音画像预分析等）的三个阶段：确认、处理中、已结束 */
enum class BatchTaskStage { CONFIRM, RUNNING, FINISHED }

/** 批量任务的界面状态：进度、跳过已算项开关与当前曲名 */
data class BatchTaskState(
    // 对话框是否在屏幕上；处理中可以收起，任务继续
    val visible: Boolean = false,
    val stage: BatchTaskStage = BatchTaskStage.CONFIRM,
    val total: Int = 0,
    val done: Int = 0,
    // 正在处理的曲名，卡住时用户能看出停在哪首
    val currentTitle: String = "",
    val failed: Int = 0,
    // 默认跳过已有结果（增益标签或混音画像）的曲目，关闭后全部重算
    val skipComputed: Boolean = true,
    // 开跑前筛掉已完成曲目，避免进度把跳过的也算进去
    val filtering: Boolean = false,
) {
    val running: Boolean get() = stage == BatchTaskStage.RUNNING

    /** 完成比例；还没开跑、筛选或总数未知时按不确定态 */
    val fraction: Float?
        get() = if (stage == BatchTaskStage.RUNNING && !filtering && total > 0) {
            done.toFloat() / total
        } else {
            null
        }
}

// 增益重算沿用的旧名，含义与通用批量状态相同
typealias GainBatchStage = BatchTaskStage
typealias GainBatchState = BatchTaskState
