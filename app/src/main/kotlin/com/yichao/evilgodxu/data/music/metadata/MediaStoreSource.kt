package com.yichao.evilgodxu.data.music.metadata

import com.yichao.evilgodxu.data.music.model.MusicTrack

private const val MEDIA_STORE_URI_PREFIX = "content://media/"

// 是否为 MediaStore 索引曲目
internal val MusicTrack.isMediaStoreIndexed: Boolean
    get() = audioUri.startsWith(MEDIA_STORE_URI_PREFIX)
