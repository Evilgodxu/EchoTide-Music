package com.yichao.evilgodxu.ui.component.player

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yichao.evilgodxu.data.music.model.RecentCover
import com.yichao.evilgodxu.core.components.R
import com.yichao.evilgodxu.ui.common.DialogCard
import com.yichao.evilgodxu.ui.component.RemoteCover
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

public suspend fun loadRecentCovers(context: Context): List<RecentCover> = withContext(Dispatchers.IO) {
    val result = mutableListOf<RecentCover>()
    context.contentResolver.query(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        arrayOf(MediaStore.Images.Media._ID),
        null,
        null,
        "${MediaStore.Images.Media.DATE_MODIFIED} DESC"
    )?.use { cursor ->
        val idIndex = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
        while (cursor.moveToNext() && result.size < 10) {
            val id = cursor.getLong(idIndex)
            val uri = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id.toString())
            if (context.contentResolver.openFileDescriptor(uri, "r")?.use { fd ->
                    BitmapFactory.decodeFileDescriptor(fd.fileDescriptor)?.apply { recycle() } != null
                } == true) {
                result += RecentCover(uri, id)
            }
        }
    }
    result
}

@Composable
public fun LocalCoverDialog(
    visible: Boolean,
    candidates: List<RecentCover>,
    selected: RecentCover?,
    saving: Boolean,
    onSelected: (RecentCover) -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    if (!visible) return
    DialogCard(onDismiss = onCancel) {
        LocalCoverContent(
            candidates = candidates,
            selected = selected,
            saving = saving,
            onSelected = onSelected,
            onConfirm = onConfirm,
            onCancel = onCancel,
            modifier = Modifier.padding(16.dp),
        )
    }
}

@Composable
private fun LocalCoverContent(
    candidates: List<RecentCover>,
    selected: RecentCover?,
    saving: Boolean,
    onSelected: (RecentCover) -> Unit,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(stringResource(R.string.music_panel_local_cover), color = MaterialTheme.colorScheme.onSurface)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
            items(candidates, key = { it.id }) { cover ->
                Box(
                    modifier = Modifier.size(84.dp).clip(RoundedCornerShape(8.dp)).clickable { onSelected(cover) },
                    contentAlignment = Alignment.Center
                ) {
                    RemoteCover(
                        url = cover.uri.toString(),
                        contentDescription = stringResource(R.string.music_panel_local_cover),
                        targetSize = 84.dp,
                        modifier = Modifier.fillMaxSize()
                    )
                    if (cover == selected) {
                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = .35f)))
                    }
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .08f),
                onClick = onCancel
            ) {
                Text(
                    stringResource(R.string.music_panel_rename_cancel),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp)
                )
            }
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (selected != null && !saving) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                onClick = { if (selected != null && !saving) onConfirm() }
            ) {
                Box(modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(R.string.music_panel_rename_confirm),
                        color = if (saving) Color.Transparent else if (selected != null) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (saving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    }
                }
            }
        }
    }
}
