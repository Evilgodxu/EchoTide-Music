package com.yichao.evilgodxu.feature.home.component.player.portrait

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yichao.evilgodxu.core.common.copyToClipboard
import com.yichao.evilgodxu.core.data.metadata.parseTrackArtists
import com.yichao.evilgodxu.core.data.settings.LyricLayoutDefaults
import com.yichao.evilgodxu.core.data.settings.homePortraitLyricLayoutFlow
import com.yichao.evilgodxu.core.permission.ensureTrackFileWritable
import com.yichao.evilgodxu.core.ui.MiniContextMenu
import com.yichao.evilgodxu.feature.home.component.dialog.ArtistPickerDialog
import com.yichao.evilgodxu.feature.home.component.dialog.RenameDialog
import com.yichao.evilgodxu.feature.home.component.permission.rememberAllFilesAccessRequest
import com.yichao.evilgodxu.feature.home.component.player.PortraitTrackInfoUiState
import com.yichao.evilgodxu.feature.home.component.player.SweepInfoLine
import com.yichao.evilgodxu.feature.home.component.player.columnAlignment
import com.yichao.evilgodxu.feature.home.component.player.lineTextAlign

// 竖屏歌曲信息：切歌扫光过渡，长按出菜单；状态来自 ViewModel，本组件只负责渲染
@Composable
internal fun PortraitTrackInfoSection(
    uiState: PortraitTrackInfoUiState,
    onTitleLongPress: () -> Unit,
    onArtistLongPress: () -> Unit,
    onDismissMenu: () -> Unit,
    onRenameRequest: () -> Unit,
    onRenameConfirm: (String) -> Unit,
    onRenameCancel: () -> Unit,
    onOpenOnlineSearch: (String) -> Unit,
    onOpenArtistPlaylist: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val requestAllFilesAccess = rememberAllFilesAccessRequest()
    // 对齐与歌词共用排版设置，版面保持一致
    val homePortraitLayout by context.homePortraitLyricLayoutFlow()
        .collectAsStateWithLifecycle(initialValue = LyricLayoutDefaults.HOME_PORTRAIT_LAYOUT)
    val infoAlignment = homePortraitLayout.alignment
    val infoTextAlign = infoAlignment.lineTextAlign
    // 切歌时文本原地扫掠过渡
    val displayTrack = uiState.displayTrack
    // 多位歌手的候选选择是即时的界面态，不涉及数据层
    var artistPicker by remember { mutableStateOf<List<String>>(emptyList()) }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // 标题与艺术家位置不动，沿柔和扫掠带从左向右过渡成新文字
        Column(horizontalAlignment = infoAlignment.columnAlignment, modifier = Modifier.fillMaxWidth()) {
            SweepInfoLine(
                text = displayTrack?.title.orEmpty(),
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color.White,
                textAlign = infoTextAlign,
                modifier = Modifier
                    .padding(horizontal = 32.dp)
                    .fillMaxWidth()
                    .combinedClickable(
                        onClick = {},
                        onLongClick = {
                            if (uiState.currentTrack != null && ensureTrackFileWritable(requestAllFilesAccess)) {
                                onTitleLongPress()
                            }
                        },
                    ),
            )
            if (displayTrack != null) {
                Spacer(Modifier.height(4.dp))
                SweepInfoLine(
                    text = displayTrack.artist,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Normal,
                    color = Color.White,
                    textAlign = infoTextAlign,
                    modifier = Modifier
                        .padding(horizontal = 32.dp)
                        .fillMaxWidth()
                        .combinedClickable(
                            onClick = {
                                val artists = parseTrackArtists(displayTrack.artist).filter { it.isNotBlank() }
                                if (artists.size > 1) {
                                    artistPicker = artists
                                } else {
                                    artists.firstOrNull()?.let(onOpenArtistPlaylist)
                                }
                            },
                            onLongClick = {
                                val track = uiState.currentTrack
                                if (track != null && !track.artist.isNullOrBlank() &&
                                    ensureTrackFileWritable(requestAllFilesAccess)
                                ) {
                                    onArtistLongPress()
                                }
                            },
                        ),
                )
            }
            MiniContextMenu(
                visible = uiState.menuVisible,
                onCopy = {
                    onDismissMenu()
                    copyToClipboard(context, uiState.menuText)
                },
                onRename = onRenameRequest,
                // 标题作唯一关键词；艺术家按分隔符拆
                searchTargets = if (uiState.menuIsTitle) listOf(uiState.menuText) else parseTrackArtists(uiState.menuText),
                onSearchTarget = { target ->
                    onDismissMenu()
                    onOpenOnlineSearch(target)
                },
                onDismiss = onDismissMenu,
            )
        }
    }

    RenameDialog(
        visible = uiState.renameVisible,
        isTitle = uiState.renameIsTitle,
        initialValue = uiState.renameInitialValue,
        onConfirm = onRenameConfirm,
        onCancel = onRenameCancel,
    )

    // 点击多位歌手后弹出的选择框
    ArtistPickerDialog(
        artists = artistPicker,
        onSelect = { artist ->
            artistPicker = emptyList()
            onOpenArtistPlaylist(artist)
        },
        onDismiss = { artistPicker = emptyList() },
    )
}
