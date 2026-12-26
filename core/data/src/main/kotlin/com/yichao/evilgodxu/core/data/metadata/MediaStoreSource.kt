package com.yichao.evilgodxu.core.data.metadata

import com.yichao.evilgodxu.core.model.MusicTrack

private const val MEDIA_STORE_URI_PREFIX = "content://media/"

// 是否为 MediaStore 索引曲目
val MusicTrack.isMediaStoreIndexed: Boolean
    get() = audioUri.startsWith(MEDIA_STORE_URI_PREFIX)
