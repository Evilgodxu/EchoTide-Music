package com.yichao.evilgodxu.ui.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.feature.player.R
import com.yichao.evilgodxu.data.music.playback.state.ExternalImportState
import com.yichao.evilgodxu.theme.AppSpacing
import com.yichao.evilgodxu.ui.common.AppDialog

// 外部音频导入进度：导入中不可关闭，避免用户以为无响应
@Composable
fun ExternalImportDialog(state: ExternalImportState) {
    val title: String
    val label: String
    val progress: Float?
    when (state) {
        ExternalImportState.Idle -> return
        is ExternalImportState.Preparing -> {
            title = state.title
            label = stringResource(R.string.external_import_preparing)
            progress = null
        }
        is ExternalImportState.Copying -> {
            title = state.title
            label = stringResource(R.string.external_import_copying)
            progress = state.progress
        }
    }
    AppDialog(
        onDismiss = {},
        title = stringResource(R.string.external_import_dialog_title),
        scrollable = false,
    ) {
        if (title.isNotBlank()) {
            Text(
                text = title,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(AppSpacing.Gap))
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 13.sp,
            )
            if (progress != null) {
                Text(
                    text = "${(progress * 100).toInt()}%",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                )
            }
        }
        Spacer(Modifier.height(AppSpacing.Gap))
        if (progress != null) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth(),
                trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            )
        } else {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            )
        }
    }
}
