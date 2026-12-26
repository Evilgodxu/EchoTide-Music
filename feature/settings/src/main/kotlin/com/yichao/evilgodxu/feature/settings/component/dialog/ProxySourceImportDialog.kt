package com.yichao.evilgodxu.feature.settings.component.dialog

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.yichao.evilgodxu.core.ui.AppDialog
import com.yichao.evilgodxu.core.ui.DialogOption
import com.yichao.evilgodxu.feature.settings.R

// 导入方式：本地/链接/文本
@Composable
internal fun ProxySourceImportDialog(
    onDismiss: () -> Unit,
    onLocalImport: () -> Unit,
    onLinkImport: () -> Unit,
    onTextImport: () -> Unit,
) {
    AppDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.settings_proxy_source_dialog_title),
    ) {
        DialogOption(
            label = stringResource(R.string.settings_proxy_source_import_local),
            onClick = onLocalImport,
        )
        DialogOption(
            label = stringResource(R.string.settings_proxy_source_import_link),
            onClick = onLinkImport,
        )
        DialogOption(
            label = stringResource(R.string.settings_proxy_source_import_text),
            onClick = onTextImport,
        )
    }
}
