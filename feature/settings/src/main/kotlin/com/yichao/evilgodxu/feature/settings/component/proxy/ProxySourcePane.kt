package com.yichao.evilgodxu.feature.settings.component.proxy

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.core.data.proxy.ProxySourceSpec
import com.yichao.evilgodxu.core.ui.AppIcons
import com.yichao.evilgodxu.core.ui.AppSwitch
import com.yichao.evilgodxu.core.ui.GroupCard
import com.yichao.evilgodxu.core.ui.R as UiR
import com.yichao.evilgodxu.feature.settings.ProxyImportMessage
import com.yichao.evilgodxu.feature.settings.R
import com.yichao.evilgodxu.feature.settings.component.dialog.ProxySourceImportDialog
import com.yichao.evilgodxu.feature.settings.component.dialog.ProxySourceInputDialog
import com.yichao.evilgodxu.feature.settings.component.entry.SettingsEntry
import kotlinx.coroutines.delay

/** 代理音源层级：导入、管理与结果提示 */
@Composable
internal fun ProxySourcePane(
    sources: List<ProxySourceSpec>,
    importMessage: ProxyImportMessage?,
    innerPadding: PaddingValues,
    onImport: (String) -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onRemove: (String) -> Unit,
    onMessageDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var showImportDialog by remember { mutableStateOf(false) }
    var inputMode by remember { mutableStateOf<ImportMode?>(null) }

    // 读取所选文件内容交给导入流程
    val filePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching {
            context.contentResolver.openInputStream(uri)
                ?.use { it.readBytes().toString(Charsets.UTF_8) }
        }.getOrNull()
        if (!text.isNullOrBlank()) onImport(text)
    }

    // 页面不滚动，音源列表撑到屏幕底部为止，超出后才在列表内滚动
    Column(
        modifier = Modifier
            .fillMaxSize()
            .consumeWindowInsets(innerPadding)
            .padding(innerPadding)
            .padding(horizontal = 16.dp)
            .navigationBarsPadding()
            // 底部留白，避免列表贴到导航栏或屏幕底缘
            .padding(bottom = 16.dp)
    ) {
        GroupCard(title = stringResource(R.string.settings_section_sources)) {
            SettingsEntry(
                icon = AppIcons.Folder,
                title = stringResource(R.string.settings_proxy_source_import_title),
                subtitle = stringResource(R.string.settings_proxy_source_import_desc),
                onClick = { showImportDialog = true },
            )
            ImportedSourceList(
                modifier = Modifier.weight(1f, fill = false),
                sources = sources,
                onToggle = onToggle,
                onRemove = onRemove,
            )
            ImportMessage(
                message = importMessage,
                onClick = onMessageDismiss,
            )
        }
    }

    if (showImportDialog) {
        ProxySourceImportDialog(
            onDismiss = { showImportDialog = false },
            onLocalImport = {
                showImportDialog = false
                filePickerLauncher.launch(arrayOf("*/*"))
            },
            onLinkImport = {
                showImportDialog = false
                inputMode = ImportMode.LINK
            },
            onTextImport = {
                showImportDialog = false
                inputMode = ImportMode.TEXT
            },
        )
    }

    inputMode?.let { mode ->
        ProxySourceInputDialog(
            title = stringResource(
                if (mode == ImportMode.LINK) R.string.settings_proxy_source_link_title
                else R.string.settings_proxy_source_text_title
            ),
            placeholder = stringResource(
                if (mode == ImportMode.LINK) R.string.settings_proxy_source_link_hint
                else R.string.settings_proxy_source_text_hint
            ),
            singleLine = mode == ImportMode.LINK,
            onDismiss = { inputMode = null },
            onConfirm = { content ->
                inputMode = null
                onImport(content)
            },
        )
    }
}

// 音源列表：可用高度由父布局剩余空间约束，超出后列表内滚动
@Composable
private fun ImportedSourceList(
    modifier: Modifier,
    sources: List<ProxySourceSpec>,
    onToggle: (String, Boolean) -> Unit,
    onRemove: (String) -> Unit,
) {
    if (sources.isEmpty()) {
        Text(
            text = stringResource(R.string.settings_proxy_source_empty),
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
            modifier = modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        )
        return
    }
    LazyColumn(modifier = modifier.fillMaxWidth()) {
        items(sources.size, key = { index -> sources[index].name }) { index ->
            ProxySourceRow(
                source = sources[index],
                onToggle = onToggle,
                onRemove = onRemove,
            )
        }
    }
}

// 音源行：信息 + 开关 + 删除
@Composable
private fun ProxySourceRow(
    source: ProxySourceSpec,
    onToggle: (String, Boolean) -> Unit,
    onRemove: (String) -> Unit,
) {
    val textAlpha = if (source.enabled) 1f else 0.4f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(PROXY_SOURCE_ROW_HEIGHT)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = listOf(source.name, source.version.takeIf { it.isNotBlank() }?.let { "v$it" })
                    .filterNotNull()
                    .joinToString(" · "),
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = textAlpha),
            )
            Text(
                text = stringResource(
                    R.string.settings_proxy_source_platforms,
                    // 有名称用名称，否则用平台键
                    source.platforms.entries.joinToString(" / ") { (key, platform) -> platform.name ?: key }
                ),
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = textAlpha * 0.6f),
            )
        }
        AppSwitch(
            checked = source.enabled,
            onCheckedChange = { checked -> onToggle(source.name, checked) },
        )
        IconButton(onClick = { onRemove(source.name) }) {
            Icon(
                imageVector = AppIcons.Delete,
                contentDescription = stringResource(R.string.settings_proxy_source_remove_desc),
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
            )
        }
    }
}

private val PROXY_SOURCE_ROW_HEIGHT = 56.dp

// 导入失败提示：红字展示 3 秒后自动消失
@Composable
private fun ImportMessage(
    message: ProxyImportMessage?,
    onClick: () -> Unit,
) {
    if (message == null) return
    val text = when (message) {
        ProxyImportMessage.LinkFetchFailed -> stringResource(
            UiR.string.settings_proxy_source_import_failed,
            stringResource(R.string.settings_proxy_source_link_error),
        )
        is ProxyImportMessage.ParseFailed -> stringResource(
            UiR.string.settings_proxy_source_import_failed,
            message.reason,
        )
    }
    // 计时按消息模型而非文案，切换语言只刷新文案不重置倒计时
    LaunchedEffect(message) {
        delay(PROXY_IMPORT_MESSAGE_DISMISS_MS)
        onClick()
    }
    Text(
        text = text,
        fontSize = 13.sp,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    )
}

private const val PROXY_IMPORT_MESSAGE_DISMISS_MS = 3_000L

private enum class ImportMode { LINK, TEXT }
