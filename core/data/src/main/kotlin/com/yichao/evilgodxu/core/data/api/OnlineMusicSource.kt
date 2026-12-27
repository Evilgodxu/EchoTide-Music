package com.yichao.evilgodxu.core.data.api

import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult

// 单页搜索结果；hasMore 按平台原始返回判断，避免相关性过滤后条数变少导致分页提前终止
data class OnlineSearchPage(
    val items: List<NeteaseSongSearchResult>,
    val hasMore: Boolean,
)

// 在线音乐源搜索接口，新增内置平台需实现并注册
interface OnlineMusicSource {
    suspend fun search(keyword: String, page: Int, pageSize: Int): List<NeteaseSongSearchResult>

    // 默认不做本地过滤，原始条数即可代表是否还有下一页
    suspend fun searchPage(keyword: String, page: Int, pageSize: Int): OnlineSearchPage {
        val items = search(keyword, page, pageSize)
        return OnlineSearchPage(items, items.size >= pageSize)
    }
}

// 平台键映射内置实现，null 表示由代理音源承担
fun builtInSourceOf(source: MusicSearchSource): OnlineMusicSource? = when (source) {
    MusicSearchSource.NETEASE -> NeteaseMusicApi
    MusicSearchSource.QQ -> QQMusicApi
    MusicSearchSource.KUGOU -> KugouMusicApi
    MusicSearchSource.KUWO -> KuwoMusicApi
    else -> null
}