package com.yichao.evilgodxu.data.music.metadata

import android.content.Context

/**
 * 曲目换音频地址（在线直链转缓存文件、缓存文件入库、换源升级）时一次性迁移封面缓存：
 * 内存缩略图、取色、当前曲封面、大封面全部改指新地址。
 * 显示端各入口都以 audioUri 作键并同步读缓存，先迁再换 currentTrack 才不会掉图掉色。
 */
internal suspend fun remapCoverCaches(context: Context, fromUri: String, toUri: String) {
    if (fromUri == toUri) return
    SystemThumbnailCache.remap(fromUri, toUri)
    CoverColorCache.remap(fromUri, toUri)
    CurrentCoverCache.remap(context, fromUri, toUri)
    LargeCoverStore.remap(context, fromUri, toUri)
}