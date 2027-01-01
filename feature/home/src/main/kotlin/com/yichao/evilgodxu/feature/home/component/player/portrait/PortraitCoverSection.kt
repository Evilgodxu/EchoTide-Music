package com.yichao.evilgodxu.feature.home.component.player.portrait

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore
import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.core.model.RecentCover
import com.yichao.evilgodxu.core.permission.ensureTrackFileWritable
import com.yichao.evilgodxu.core.permission.hasImageAccess
import com.yichao.evilgodxu.core.permission.mediaImagePermission
import com.yichao.evilgodxu.core.ui.CoverContextMenu
import com.yichao.evilgodxu.core.ui.CoverRefreshDialog
import com.yichao.evilgodxu.core.ui.CoverReplaceDialog
import com.yichao.evilgodxu.core.ui.LocalCoverDialog
import com.yichao.evilgodxu.feature.home.R
import com.yichao.evilgodxu.feature.home.component.cover.CoverSaveToast
import com.yichao.evilgodxu.feature.home.component.cover.PortraitCoverUiState
import com.yichao.evilgodxu.feature.home.component.permission.rememberAllFilesAccessRequest
import com.yichao.evilgodxu.feature.home.component.player.HomeImmersiveCover
import com.yichao.evilgodxu.feature.home.component.player.MusicErrorBanner
import com.yichao.evilgodxu.feature.home.component.rememberOnlinePlatformOptions

// 竖屏封面：长按开菜单，刷新/本地/保存/替换在此闭环；状态来自 ViewModel，本组件只负责渲染
@Composable
internal fun PortraitCoverSection(
    uiState: PortraitCoverUiState,
    onOpenMenu: () -> Unit,
    onDismissMenu: () -> Unit,
    onOnlineCover: () -> Unit,
    onLocalCover: () -> Unit,
    onLoadLocalCovers: () -> Unit,
    onSaveCover: () -> Unit,
    onLocalCoverSelected: (RecentCover) -> Unit,
    onLocalCoverConfirm: () -> Unit,
    onLocalCoverCancel: () -> Unit,
    onCandidateSelected: (NeteaseSongSearchResult) -> Unit,
    onSourceSelected: (MusicSearchSource) -> Unit,
    onRefresh: () -> Unit,
    onCandidateConfirm: () -> Unit,
    onCandidateCancel: () -> Unit,
    onReplaceConfirm: () -> Unit,
    onReplaceCancel: () -> Unit,
    onDismissSaveFailed: () -> Unit,
    onToastConsumed: () -> Unit,
    topBarInset: Dp,
    swipePreviewText: String?,
    modifier: Modifier = Modifier,
    proxySourceStore: ProxySourceStore,
) {
    val context = LocalContext.current
    val requestAllFilesAccess = rememberAllFilesAccessRequest()
    val coverSavedMessage = stringResource(R.string.music_panel_save_cover_success)
    val coverNoEmbeddedMessage = stringResource(R.string.music_panel_save_cover_no_embedded)
    // 缺图片权限先申请，授权后重载候选
    val localCoverPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) onLoadLocalCovers()
    }
    // 保存封面成功只在 Toast 提示一次
    val toastMessage = when (uiState.toast) {
        CoverSaveToast.Saved -> coverSavedMessage
        CoverSaveToast.NoEmbeddedCover -> coverNoEmbeddedMessage
        null -> null
    }
    LaunchedEffect(uiState.toast) {
        if (toastMessage != null) {
            Toast.makeText(context, toastMessage, Toast.LENGTH_SHORT).show()
            onToastConsumed()
        }
    }

    Box(
        modifier = modifier.combinedClickable(
            onClick = {},
            onLongClick = {
                // 写文件需权限，无权限先申请再展开
                if (uiState.currentTrack != null && ensureTrackFileWritable(requestAllFilesAccess)) onOpenMenu()
            },
        ),
    ) {
        HomeImmersiveCover(
            track = uiState.displayTrack,
            kind = uiState.displayTrackSwitchKind,
            modifier = Modifier.fillMaxSize(),
        )
        // 长按菜单锚定封面，显示在封面底部
        CoverContextMenu(
            visible = uiState.menuVisible,
            onOnlineCover = onOnlineCover,
            onLocalCover = {
                onLocalCover()
                if (hasImageAccess(context)) {
                    onLoadLocalCovers()
                } else {
                    localCoverPermissionLauncher.launch(mediaImagePermission())
                }
            },
            onSaveCover = onSaveCover,
            onDismiss = onDismissMenu,
        )
        // 切歌预览显示在封面底部
        AnimatedVisibility(
            visible = swipePreviewText != null,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(animationSpec = tween(150)) +
                slideInVertically(animationSpec = tween(150)) { it / 2 },
            exit = fadeOut(animationSpec = tween(150)) +
                slideOutVertically(animationSpec = tween(150)) { it / 2 },
        ) {
            Box(
                modifier = Modifier
                    .padding(bottom = 24.dp)
                    .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(18.dp))
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text(
                    text = swipePreviewText.orEmpty(),
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }

        LocalCoverDialog(
            visible = uiState.localVisible,
            candidates = uiState.localCandidates,
            selected = uiState.selectedLocalCover,
            saving = uiState.saving,
            onSelected = onLocalCoverSelected,
            onConfirm = onLocalCoverConfirm,
            onCancel = onLocalCoverCancel,
        )

        CoverRefreshDialog(
            platformOptions = rememberOnlinePlatformOptions(proxySourceStore = proxySourceStore),
            visible = uiState.refreshVisible && !uiState.replaceVisible && !uiState.localVisible,
            track = uiState.currentTrack,
            searching = uiState.searching || uiState.saving,
            candidates = uiState.candidates,
            source = uiState.source,
            selectedId = uiState.selectedCandidate?.id,
            saving = uiState.saving,
            onCandidateSelected = onCandidateSelected,
            onSourceSelected = onSourceSelected,
            onRefresh = onRefresh,
            onConfirm = onCandidateConfirm,
            onCancel = onCandidateCancel,
        )

        CoverReplaceDialog(
            visible = uiState.replaceVisible,
            track = uiState.currentTrack,
            candidate = uiState.selectedCandidate,
            saving = uiState.saving,
            onConfirm = onReplaceConfirm,
            onCancel = onReplaceCancel,
        )

        if (uiState.saveFailed) {
            MusicErrorBanner(
                message = stringResource(R.string.music_panel_cover_save_failed),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(start = 16.dp, top = topBarInset + 10.dp, end = 16.dp),
                onDismiss = onDismissSaveFailed,
            )
        }
    }
}
