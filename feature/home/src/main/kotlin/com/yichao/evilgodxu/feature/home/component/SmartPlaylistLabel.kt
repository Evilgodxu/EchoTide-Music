package com.yichao.evilgodxu.feature.home.component

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.yichao.evilgodxu.core.model.SmartPlaylistType
import com.yichao.evilgodxu.feature.home.R

@Composable
internal fun smartTypeLabel(type: SmartPlaylistType): String = when (type) {
    SmartPlaylistType.RECENT -> stringResource(R.string.playlist_smart_recent)
    SmartPlaylistType.FAVORITE -> stringResource(R.string.playlist_smart_favorite)
    SmartPlaylistType.ALBUM -> stringResource(R.string.playlist_smart_album)
    SmartPlaylistType.ARTIST -> stringResource(R.string.playlist_smart_artist)
}
