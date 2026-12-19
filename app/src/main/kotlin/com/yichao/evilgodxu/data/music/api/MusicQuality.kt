package com.yichao.evilgodxu.data.music.api

// 在线播放音质档位，解析直链时按档位请求
// HI_RES 仅参与匹配不可选；母带等升频不设档位
enum class MusicQuality(val userSelectable: Boolean) {
    HI_RES(false),
    LOSSLESS(true),
    HIGH(true),
    STANDARD(true),
}

// 无损档解析层级，由高到低
internal val LOSSLESS_TIERS: List<MusicQuality> = listOf(MusicQuality.HI_RES, MusicQuality.LOSSLESS)

// 自适应候选：无损档 Hi-Res 优先，其余先自身再降级
// 候选链顶端恒为 Hi-Res，升频音质不参与
fun MusicQuality.adaptiveCandidates(): List<MusicQuality> = when (this) {
    MusicQuality.HI_RES,
    MusicQuality.LOSSLESS -> LOSSLESS_TIERS + listOf(MusicQuality.HIGH, MusicQuality.STANDARD)
    MusicQuality.HIGH -> listOf(
        MusicQuality.HIGH, MusicQuality.LOSSLESS, MusicQuality.HI_RES, MusicQuality.STANDARD,
    )
    MusicQuality.STANDARD -> listOf(
        MusicQuality.STANDARD, MusicQuality.HIGH, MusicQuality.LOSSLESS, MusicQuality.HI_RES,
    )
}

// 命中的直链与该档之后尚未尝试的档位，供播放失败后继续换档
internal class ResolvedQualityPlayUrl(val url: String, val remaining: List<MusicQuality>)

// 按候选顺序逐档解析，取首个合法直链；无直链或非 http 地址都算该档不可用
internal suspend fun List<MusicQuality>.firstPlayableUrl(
    resolve: suspend (MusicQuality) -> String?,
): ResolvedQualityPlayUrl? {
    for (index in indices) {
        val url = resolve(this[index])?.takeIf { it.isHttpUrl() } ?: continue
        return ResolvedQualityPlayUrl(url, drop(index + 1))
    }
    return null
}

// 合法播放直链只接受 http/https，平台缺口字段或被序列化成字符串的 null 都按不可用处理
internal fun String.isHttpUrl(): Boolean =
    startsWith("http://", ignoreCase = true) || startsWith("https://", ignoreCase = true)
