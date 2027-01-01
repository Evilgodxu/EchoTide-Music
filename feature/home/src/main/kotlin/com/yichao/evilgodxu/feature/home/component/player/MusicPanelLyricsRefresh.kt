package com.yichao.evilgodxu.feature.home.component.player

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yichao.evilgodxu.core.data.panel.LyricsCandidateFeatures
import com.yichao.evilgodxu.core.data.panel.candidateLyricsKey
import com.yichao.evilgodxu.core.data.proxy.OnlinePlatformRegistry
import com.yichao.evilgodxu.core.data.proxy.ProxySourceSpec
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore
import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.core.ui.RefreshCandidateDialog
import com.yichao.evilgodxu.core.ui.RemoteCover
import com.yichao.evilgodxu.core.ui.theme.AppAlpha
import com.yichao.evilgodxu.core.ui.theme.AppShape
import com.yichao.evilgodxu.core.ui.theme.AppSpacing
import com.yichao.evilgodxu.feature.home.R

// 歌词刷新候选对话框：状态由调用方（ViewModel）提供，本组件只负责渲染
@Composable
internal fun LyricsRefreshDialog(
    visible: Boolean,
    searching: Boolean,
    candidates: List<NeteaseSongSearchResult>,
    features: Map<String, LyricsCandidateFeatures>,
    source: MusicSearchSource,
    selectedId: Long?,
    error: String?,
    proxySourceStore: ProxySourceStore,
    onCandidateSelected: (NeteaseSongSearchResult) -> Unit,
    onSourceSelected: (MusicSearchSource) -> Unit,
    onRefresh: () -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val context = LocalContext.current
    val proxySources by proxySourceStore.sources.collectAsStateWithLifecycle()
    RefreshCandidateDialog(
        visible = visible,
        searching = searching,
        saving = false,
        candidates = candidates,
        selectedId = selectedId,
        source = source,
        platformOptions = remember(context, proxySources) { OnlinePlatformRegistry.options(context, proxySources) },
        titleText = OnlinePlatformRegistry.displayName(context, proxySources, source),
        refreshLabel = stringResource(R.string.music_panel_refresh_lyrics),
        noCandidatesText = stringResource(R.string.music_panel_lyrics_no_candidates),
        onSourceSelected = onSourceSelected,
        onRefresh = onRefresh,
        onCandidateSelected = onCandidateSelected,
        onConfirm = onConfirm,
        onCancel = onCancel,
        candidateItem = { candidate, selected ->
            LyricsCandidateItem(
                candidate = candidate,
                selected = selected,
                context = context,
                proxySources = proxySources,
                features = features[candidateLyricsKey(candidate)],
                onSelected = onCandidateSelected,
            )
        },
        footer = {
            error?.let { message ->
                Text(
                    text = message,
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
        },
    )
}

// 歌词候选：封面或来源名占位 + 标题 + 歌手，封面右上角标出歌词能力
@Composable
private fun LyricsCandidateItem(
    candidate: NeteaseSongSearchResult,
    selected: Boolean,
    context: Context,
    proxySources: List<ProxySourceSpec>,
    features: LyricsCandidateFeatures?,
    onSelected: (NeteaseSongSearchResult) -> Unit,
) {
    Column(
        Modifier
            .width(112.dp)
            .clickable { onSelected(candidate) },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = RoundedCornerShape(8.dp),
            border = if (selected) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        ) {
            val coverUrl = candidate.coverUrl?.takeIf { it.isNotBlank() }
            Box(Modifier.size(96.dp).clip(RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) {
                if (coverUrl != null) {
                    RemoteCover(
                        url = coverUrl,
                        contentDescription = candidate.title,
                        targetSize = 96.dp,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Text(
                        OnlinePlatformRegistry.displayName(context, proxySources, candidate.source),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                    )
                }
                if (features != null) {
                    CandidateLyricsBadges(
                        features = features,
                        modifier = Modifier.align(Alignment.TopEnd).padding(3.dp),
                    )
                }
            }
        }
        Spacer(modifier = Modifier.height(1.dp))
        Text(
            text = candidate.title,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 11.sp,
            lineHeight = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = candidate.artist,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 10.sp,
            lineHeight = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

// 封面右上角标识：逐字/行级二选一，译文与注音按有无追加
@Composable
private fun CandidateLyricsBadges(
    features: LyricsCandidateFeatures,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        CandidateLyricsBadge(
            text = stringResource(
                if (features.hasWordTiming) R.string.music_panel_lyrics_badge_word
                else R.string.music_panel_lyrics_badge_line,
            ),
            color = if (features.hasWordTiming) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (features.hasTranslation) {
            CandidateLyricsBadge(
                text = stringResource(R.string.music_panel_lyrics_badge_translation),
                color = MaterialTheme.colorScheme.secondary,
            )
        }
        if (features.hasReading) {
            CandidateLyricsBadge(
                text = stringResource(R.string.music_panel_lyrics_badge_reading),
                color = MaterialTheme.colorScheme.tertiary,
            )
        }
    }
}

@Composable
private fun CandidateLyricsBadge(text: String, color: Color) {
    Surface(
        shape = AppShape.Micro,
        color = MaterialTheme.colorScheme.surface.copy(alpha = AppAlpha.FloatingSurface),
    ) {
        Text(
            text = text,
            color = color,
            fontSize = 8.sp,
            lineHeight = 10.sp,
            modifier = Modifier.padding(horizontal = AppSpacing.Gap / 2, vertical = 1.dp),
        )
    }
}
