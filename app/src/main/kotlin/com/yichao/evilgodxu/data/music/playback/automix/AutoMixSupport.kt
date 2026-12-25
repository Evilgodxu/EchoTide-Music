package com.yichao.evilgodxu.data.music.playback.automix

import com.yichao.evilgodxu.data.music.playback.core.TimelineEntry

/** 一对相邻曲目预分析完成的尾/头画像与 B 增益，供引擎线程即时读取，不在播放线程做重分析 */
internal class AutoMixPairAnalysis(
    val outgoingTail: AutoMixSegmentFeatures,
    val incomingHead: AutoMixSegmentFeatures,
    val incomingDurationUs: Long,
    val incomingGain: Float,
    /** 两曲解码输出规格一致、可做双路重叠；为 false 时泵侧直接跳过且不点亮混音提示 */
    val overlapSupported: Boolean = true,
    val overlapUnsupportedReason: String = "",
)

/** 自动过渡预分析源：request/peek 都必须在引擎线程非阻塞返回 */
internal interface AutoMixAnalyzer {
    fun request(a: TimelineEntry, b: TimelineEntry, durationAUs: Long, enabled: Boolean)

    fun peek(a: TimelineEntry, b: TimelineEntry): AutoMixPairAnalysis?

    fun close()
}

/** 泵侧自动过渡依赖：开关、上下文准入、路由准入与后台预分析器全部注入，便于假源单测 */
internal class AutoMixSupport(
    val analyzer: AutoMixAnalyzer,
    val enabled: () -> Boolean,
    val pairAllowed: (TimelineEntry, TimelineEntry) -> Boolean,
    val routeAllowed: () -> Boolean,
    val contextAllowed: () -> Boolean = { true },
)
