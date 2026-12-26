package com.yichao.evilgodxu.update

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.R
import com.yichao.evilgodxu.core.ui.AppDialog
import com.yichao.evilgodxu.core.ui.DialogOption
import com.yichao.evilgodxu.core.ui.theme.AppAlpha
import com.yichao.evilgodxu.core.ui.theme.AppShape
import com.yichao.evilgodxu.core.ui.theme.AppSpacing

// 更新提示：版本号单独成标签，弹窗内可选标准版或完整版
@Composable
fun UpdateDialog(
    updateInfo: UpdateInfo,
    selectedVariant: UpdateVariant,
    downloadState: DownloadState,
    onSelectVariant: (UpdateVariant) -> Unit,
    onDownload: () -> Unit,
    onOpenBrowser: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isDownloading = downloadState is DownloadState.Downloading
    val isFailed = downloadState is DownloadState.Failed
    val progress = ((downloadState as? DownloadState.Downloading)?.progress ?: 0f).coerceIn(0f, 1f)

    AppDialog(
        // 下载中不可关闭，避免进度丢失
        onDismiss = { if (!isDownloading) onDismiss() },
        title = stringResource(R.string.update_dialog_title),
        buttons = if (isDownloading) null else {
            {
                DialogButton(
                    label = stringResource(R.string.update_dialog_later),
                    onClick = onDismiss,
                )
                DialogButton(
                    label = stringResource(
                        if (isFailed) R.string.update_dialog_open_browser else R.string.update_dialog_download
                    ),
                    onClick = if (isFailed) onOpenBrowser else onDownload,
                    primary = true,
                )
            }
        },
    ) {
        VersionTag(updateInfo.latestVersion)
        Spacer(Modifier.height(AppSpacing.Gap))
        when {
            isDownloading -> DownloadProgress(progress)
            isFailed -> Text(
                text = stringResource(R.string.update_dialog_download_failed),
                color = MaterialTheme.colorScheme.error,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
            else -> {
                Text(
                    text = stringResource(R.string.update_dialog_description_alt),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(AppSpacing.Gap))
                VariantSelector(
                    updateInfo = updateInfo,
                    selectedVariant = selectedVariant,
                    onSelectVariant = onSelectVariant,
                )
            }
        }
        if (!isDownloading && !isFailed && updateInfo.changelog.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            ChangelogBlock(updateInfo.changelog)
        }
    }
}

@Composable
private fun VariantSelector(
    updateInfo: UpdateInfo,
    selectedVariant: UpdateVariant,
    onSelectVariant: (UpdateVariant) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(AppSpacing.Gap)) {
        DialogOption(
            label = stringResource(R.string.update_variant_standard),
            selected = selectedVariant == UpdateVariant.Standard,
            enabled = updateInfo.packageFor(UpdateVariant.Standard) != null,
            compact = true,
            onClick = { onSelectVariant(UpdateVariant.Standard) },
        )
        DialogOption(
            label = stringResource(R.string.update_variant_full),
            selected = selectedVariant == UpdateVariant.Full,
            enabled = updateInfo.packageFor(UpdateVariant.Full) != null,
            compact = true,
            onClick = { onSelectVariant(UpdateVariant.Full) },
        )
        val activeVariant = updateInfo.resolvedVariant(selectedVariant)
        Text(
            text = stringResource(
                if (activeVariant == UpdateVariant.Full) {
                    R.string.update_variant_full_desc
                } else {
                    R.string.update_variant_standard_desc
                },
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            lineHeight = 18.sp,
            modifier = Modifier.fillMaxWidth(),
        )
        if (updateInfo.packageFor(UpdateVariant.Full) == null) {
            Text(
                text = stringResource(R.string.update_variant_full_unavailable),
                color = MaterialTheme.colorScheme.secondary,
                fontSize = 12.sp,
                lineHeight = 18.sp,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun VersionTag(version: String) {
    Surface(
        shape = AppShape.Control,
        color = MaterialTheme.colorScheme.primary.copy(alpha = AppAlpha.Selected),
    ) {
        Text(
            text = stringResource(R.string.update_dialog_version, version),
            color = MaterialTheme.colorScheme.primary,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
        )
    }
}

// 下载中：文案与百分比分列两端，进度条占满整行
@Composable
private fun DownloadProgress(progress: Float) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(AppSpacing.Gap),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = stringResource(R.string.update_dialog_downloading),
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 13.sp,
            )
            Text(
                text = "${(progress * 100).toInt()}%",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
            )
        }
        LinearProgressIndicator(
            progress = { progress },
            modifier = Modifier.fillMaxWidth(),
            trackColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        )
    }
}

// 日志为 Release 正文，去掉标题井号与列表符号，纯文本下保持可读
@Composable
private fun ChangelogBlock(changelog: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(AppShape.Option)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(12.dp),
    ) {
        Text(
            text = stringResource(R.string.update_dialog_changelog_title),
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = formatChangelog(changelog),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            lineHeight = 18.sp,
        )
    }
}

private fun formatChangelog(raw: String): String =
    raw.lineSequence()
        .map { line ->
            val trimmed = line.trim()
            when {
                trimmed.startsWith("#") -> trimmed.trimStart('#').trim()
                trimmed.startsWith("- ") -> "· " + trimmed.drop(2).trim()
                trimmed.startsWith("* ") -> "· " + trimmed.drop(2).trim()
                else -> trimmed
            }
        }
        .joinToString("\n")
        .trim()

@Composable
private fun RowScope.DialogButton(
    label: String,
    onClick: () -> Unit,
    primary: Boolean = false,
) {
    Surface(
        modifier = Modifier.weight(1f),
        shape = AppShape.Control,
        color = if (primary) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
        },
        onClick = onClick,
    ) {
        Text(
            text = label,
            color = if (primary) {
                MaterialTheme.colorScheme.onPrimary
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(vertical = 10.dp),
        )
    }
}
