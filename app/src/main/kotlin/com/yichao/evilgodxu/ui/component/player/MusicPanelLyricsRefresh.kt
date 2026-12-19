package com.yichao.evilgodxu.ui.component.player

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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yichao.evilgodxu.LocalProxySourceStore
import com.yichao.evilgodxu.data.music.model.MusicSearchSource
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.data.music.panel.LyricsCandidateFeatures
import com.yichao.evilgodxu.data.music.panel.candidateLyricsKey
import com.yichao.evilgodxu.data.music.panel.supplementSourceOrder
import com.yichao.evilgodxu.data.music.playback.MusicPlaybackState
import com.yichao.evilgodxu.data.music.proxy.OnlinePlatformRegistry
import com.yichao.evilgodxu.data.music.proxy.ProxySourceSpec
import com.yichao.evilgodxu.R
import com.yichao.evilgodxu.theme.AppAlpha
import com.yichao.evilgodxu.theme.AppShape
import com.yichao.evilgodxu.theme.AppSpacing
import com.yichao.evilgodxu.ui.component.RemoteCover

@Composable
internal fun LyricsRefreshDialog(
    visible: Boolean,
    track: MusicTrack?,
    playbackState: MusicPlaybackState,
    context: Context,
    selectedId: Long?,
    onCandidateSelected: (NeteaseSongSearchResult) -> Unit,
    onSourceSelected: (MusicSearchSource) -> Unit,
    onRefresh: () -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val proxySources by LocalProxySourceStore.current.sources.collectAsStateWithLifecycle()
    val featuresByKey = playbackState.lyricsCandidateFeatures
    val candidates = playbackState.lyricsCandidates
    RefreshCandidateDialog(
        visible = visible && track != null,
        searching = playbackState.isLyricsSearching || playbackState.isLyricsRefreshing,
        saving = false,
        candidates = candidates,
        selectedId = selectedId,
        source = playbackState.lyricsRefreshSource,
        titleText = OnlinePlatformRegistry.displayName(context, proxySources, playbackState.lyricsRefreshSource),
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
                features = featuresByKey[candidateLyricsKey(candidate)],
                onSelected = onCandidateSelected,
            )
        },
        footer = {
            val autofillHint = lyricsAutofillHint(
                selectedId = selectedId,
                candidates = candidates,
                featuresByKey = featuresByKey,
            )
            if (autofillHint != null) {
                Text(
                    text = stringResource(autofillHint),
                    color = MaterialTheme.colorScheme.primary,
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
            playbackState.lyricsRefreshError?.let { error ->
                Text(
                    text = error,
                    color = MaterialTheme.colorScheme.error,
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
            }
        },
    )
}

// 所选候选缺译文/注音且同曲候选能补时，提示确认后将自动补全
private fun lyricsAutofillHint(
    selectedId: Long?,
    candidates: List<NeteaseSongSearchResult>,
    featuresByKey: Map<String, LyricsCandidateFeatures>,
): Int? {
    val selected = candidates.firstOrNull { it.id == selectedId } ?: return null
    val selectedFeatures = featuresByKey[candidateLyricsKey(selected)] ?: return null
    val sourceFeatures = supplementSourceOrder(selected, candidates)
        .mapNotNull { featuresByKey[candidateLyricsKey(it)] }
    val canFillTranslation = !selectedFeatures.hasTranslation && sourceFeatures.any { it.hasTranslation }
    val canFillReading = !selectedFeatures.hasReading && sourceFeatures.any { it.hasReading }
    return when {
        canFillTranslation && canFillReading -> R.string.music_panel_lyrics_autofill_both
        canFillTranslation -> R.string.music_panel_lyrics_autofill_translation
        canFillReading -> R.string.music_panel_lyrics_autofill_reading
        else -> null
    }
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
