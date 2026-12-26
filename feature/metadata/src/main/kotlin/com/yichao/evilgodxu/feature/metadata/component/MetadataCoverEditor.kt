package com.yichao.evilgodxu.feature.metadata.component

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.core.ui.AppDialog
import com.yichao.evilgodxu.core.ui.AppIcons
import com.yichao.evilgodxu.core.ui.DialogOption
import com.yichao.evilgodxu.core.ui.R as UiR
import com.yichao.evilgodxu.core.ui.theme.AppShape
import com.yichao.evilgodxu.feature.metadata.R

// 封面卡片高度 208dp
private val COVER_CARD_HEIGHT = 208.dp
// 缩略图边长 148dp
private val COVER_THUMB_SIZE = 148.dp

// 角标深底，任意封面可见
private val BADGE_BACKGROUND = Color.Black.copy(alpha = 0.6f)
// 角标白字
private val BADGE_TEXT = Color.White

/** 内嵌封面编辑区：卡片点击后弹出操作对话框 */
@Composable
internal fun MetadataCoverEditor(
    title: String,
    artist: String,
    coverBytes: ByteArray?,
    enabled: Boolean,
    exporting: Boolean,
    onPickCover: () -> Unit,
    onSaveCover: () -> Unit,
    onPickSameAlbum: () -> Unit,
    onOnlineRefresh: () -> Unit,
    onRemoveCover: () -> Unit,
) {
    var showActions by remember { mutableStateOf(false) }
    // 字节引用变化时重算解码结果
    val bitmap = remember(coverBytes) {
        coverBytes?.let { bytes ->
            runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
        }
    }
    val sizeText = remember(coverBytes) { coverPixelSize(coverBytes) }
    val titleText = title.ifBlank { stringResource(UiR.string.metadata_field_empty) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 16.dp)
            .height(COVER_CARD_HEIGHT)
            .clip(AppShape.Container)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
    ) {
        if (bitmap != null) {
            // 压暗大图 + 渐深蒙层，保证文字可读
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = 0.22f,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Transparent,
                                MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.7f),
                                MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.96f),
                            ),
                        ),
                    ),
            )
        }
        Row(
            modifier = Modifier.fillMaxSize().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CoverThumbnail(
                bitmap = bitmap,
                sizeText = sizeText,
                enabled = enabled,
                onClick = { showActions = true },
            )
            Column(
                modifier = Modifier.weight(1f).padding(start = 16.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = titleText,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (artist.isNotBlank()) {
                    Text(
                        text = artist,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 2.dp),
                    )
                }
            }
        }
        CoverActionDialog(
            visible = showActions,
            hasCover = coverBytes != null,
            exporting = exporting,
            onPick = { showActions = false; onPickCover() },
            onSave = { showActions = false; onSaveCover() },
            onSameAlbum = { showActions = false; onPickSameAlbum() },
            onOnlineRefresh = { showActions = false; onOnlineRefresh() },
            onRemove = { showActions = false; onRemoveCover() },
            onDismiss = { showActions = false },
        )
    }
}

/** 封面操作对话框：五项操作按使用频度排序 */
@Composable
private fun CoverActionDialog(
    visible: Boolean,
    hasCover: Boolean,
    exporting: Boolean,
    onPick: () -> Unit,
    onSave: () -> Unit,
    onSameAlbum: () -> Unit,
    onOnlineRefresh: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
) {
    if (!visible) return
    var confirmRemove by remember { mutableStateOf(false) }
    if (confirmRemove) {
        MetadataConfirmDialog(
            title = stringResource(R.string.metadata_cover_remove),
            message = stringResource(R.string.metadata_cover_remove_confirm_message),
            confirmLabel = stringResource(R.string.metadata_confirm_delete),
            onConfirm = {
                confirmRemove = false
                onRemove()
            },
            onDismiss = { confirmRemove = false },
        )
        return
    }
    AppDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.metadata_cover_actions),
    ) {
        DialogOption(
            icon = AppIcons.Refresh,
            label = stringResource(R.string.metadata_cover_online),
            enabled = !exporting,
            onClick = onOnlineRefresh,
        )
        DialogOption(
            icon = AppIcons.Image,
            label = stringResource(R.string.metadata_cover_pick),
            enabled = !exporting,
            onClick = onPick,
        )
        DialogOption(
            icon = AppIcons.Album,
            label = stringResource(R.string.metadata_cover_same_album),
            enabled = !exporting,
            onClick = onSameAlbum,
        )
        DialogOption(
            icon = AppIcons.Save,
            label = stringResource(R.string.metadata_cover_save),
            enabled = hasCover && !exporting,
            loading = exporting,
            onClick = onSave,
        )
        DialogOption(
            icon = AppIcons.Delete,
            label = stringResource(R.string.metadata_cover_remove),
            enabled = hasCover && !exporting,
            onClick = { confirmRemove = true },
        )
    }
}

// 缩略图 + 三处角标
@Composable
private fun CoverThumbnail(
    bitmap: ImageBitmap?,
    sizeText: String?,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(COVER_THUMB_SIZE)
            .clip(AppShape.Container)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = stringResource(R.string.metadata_cover_title),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = stringResource(R.string.metadata_cover_empty),
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        CoverBadge(
            text = stringResource(R.string.metadata_cover_label),
            modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
        )
        sizeText?.let {
            CoverBadge(
                text = it,
                modifier = Modifier.align(Alignment.BottomStart).padding(6.dp),
            )
        }
        CoverBadge(
            text = stringResource(R.string.metadata_cover_edit_hint),
            modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp),
        )
    }
}

// 角标：深底白字小字号
@Composable
private fun CoverBadge(text: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .background(BADGE_BACKGROUND, AppShape.Thumb)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        Text(text = text, color = BADGE_TEXT, fontSize = 10.sp, fontWeight = FontWeight.Bold)
    }
}

// 只读图片头取尺寸，不解码整图
private fun coverPixelSize(bytes: ByteArray?): String? {
    if (bytes == null || bytes.isEmpty()) return null
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    if (options.outWidth <= 0 || options.outHeight <= 0) return null
    return "${options.outWidth}×${options.outHeight}"
}

// 同专辑项：方形缩略图，点击选中
@Composable
internal fun SameAlbumCoverItem(
    bytes: ByteArray,
    onClick: () -> Unit,
) {
    val bitmap = remember(bytes) {
        runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()
    }
    Box(
        modifier = Modifier
            .width(84.dp)
            .aspectRatio(1f)
            .clip(AppShape.Option)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
