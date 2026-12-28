package com.yichao.evilgodxu.feature.settings.component.uip

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.core.common.formatBytes
import com.yichao.evilgodxu.core.model.uiplugin.UiInstalledPlugin
import com.yichao.evilgodxu.core.ui.AppDialog
import com.yichao.evilgodxu.core.ui.AppIcons
import com.yichao.evilgodxu.core.ui.GroupCard
import com.yichao.evilgodxu.core.ui.theme.AppAlpha
import com.yichao.evilgodxu.core.ui.theme.AppShape
import com.yichao.evilgodxu.core.ui.theme.AppSpacing
import com.yichao.evilgodxu.feature.settings.R
import com.yichao.evilgodxu.feature.settings.component.SettingsScrollColumn
import com.yichao.evilgodxu.feature.settings.component.dialog.ProxySourceInputDialog
import com.yichao.evilgodxu.feature.settings.component.entry.SettingsEntry

@Composable
internal fun UiPluginEntry(
    installedCount: Int,
    activeName: String?,
    onClick: () -> Unit,
) {
    GroupCard(title = stringResource(R.string.settings_uip_title)) {
        SettingsEntry(
            icon = AppIcons.Apparel,
            title = stringResource(R.string.settings_uip_title),
            subtitle = when {
                activeName != null -> activeName
                installedCount > 0 -> stringResource(R.string.settings_uip_installed_count, installedCount)
                else -> stringResource(R.string.settings_uip_official_subtitle)
            },
            onClick = onClick,
        )
    }
}

@Composable
internal fun UiPluginPane(
    plugins: List<UiInstalledPlugin>,
    activePluginId: String,
    activeError: String?,
    busy: Boolean,
    message: String?,
    messageFailed: Boolean,
    messageSuccess: Boolean,
    licenseTitle: String?,
    licenseTexts: Map<String, String>,
    innerPadding: PaddingValues,
    onImportUri: (String) -> Unit,
    onImportUrl: (String) -> Unit,
    onSelect: (String) -> Unit,
    onRemove: (String) -> Unit,
    onOpenLicense: (String) -> Unit,
    onCloseLicense: () -> Unit,
    onMessageDismiss: () -> Unit,
) {
    var showUrlDialog by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<UiInstalledPlugin?>(null) }
    var detailPluginId by remember { mutableStateOf<String?>(null) }
    val detailPlugin = detailPluginId?.let { id -> plugins.firstOrNull { it.id == id } }
    val closeDetails: () -> Unit = {
        detailPluginId = null
        onCloseLicense()
    }

    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportUri(uri.toString())
    }

    SettingsScrollColumn(innerPadding = innerPadding) {
        GroupCard(title = stringResource(R.string.settings_uip_section_mode)) {
            ModeRow(
                title = stringResource(R.string.settings_uip_official_title),
                selected = activePluginId.isBlank() || activeError != null,
                onClick = { onSelect("") },
            ) {
                Text(
                    text = stringResource(R.string.settings_uip_official_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
            }
            plugins.forEach { plugin ->
                val selected = plugin.id == activePluginId && activeError == null && !plugin.disabledForSafety
                ModeRow(
                    title = plugin.name,
                    selected = selected,
                    clickEnabled = !plugin.disabledForSafety,
                    onClick = { onSelect(plugin.id) },
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = stringResource(R.string.settings_uip_author, plugin.author),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Spacer(Modifier.width(AppSpacing.Gap))
                        Text(
                            text = stringResource(R.string.settings_uip_details),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.clickable {
                                detailPluginId = plugin.id
                                onOpenLicense(plugin.id)
                            },
                        )
                    }
                }
            }
            if (!activeError.isNullOrBlank()) {
                Text(
                    text = stringResource(R.string.settings_uip_fallback_prefix) + activeError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = AppSpacing.RowHorizontal, vertical = AppSpacing.Gap),
                )
            }
        }

        GroupCard(title = stringResource(R.string.settings_uip_section_import)) {
            SettingsEntry(
                icon = AppIcons.Folder,
                title = stringResource(R.string.settings_uip_import_file),
                subtitle = stringResource(R.string.settings_uip_import_file_subtitle),
                onClick = { fileLauncher.launch(arrayOf("*/*")) },
            )
            SettingsEntry(
                icon = AppIcons.Apparel,
                title = stringResource(R.string.settings_uip_import_url),
                subtitle = stringResource(R.string.settings_uip_import_url_subtitle),
                onClick = { showUrlDialog = true },
            )
            if (busy) {
                Column(Modifier.fillMaxWidth().padding(horizontal = AppSpacing.RowHorizontal, vertical = AppSpacing.Gap)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(
                        stringResource(R.string.settings_uip_importing),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = AppSpacing.Gap),
                    )
                }
            }
            if (message != null || messageSuccess) {
                Text(
                    text = message ?: stringResource(R.string.settings_uip_import_success),
                    style = MaterialTheme.typography.bodySmall,
                    color = when {
                        messageFailed -> MaterialTheme.colorScheme.error
                        else -> MaterialTheme.colorScheme.primary
                    },
                    modifier = Modifier.fillMaxWidth()
                        .clickable(onClick = onMessageDismiss)
                        .padding(horizontal = AppSpacing.RowHorizontal, vertical = AppSpacing.Gap),
                )
            }
        }
    }

    if (showUrlDialog) {
        ProxySourceInputDialog(
            title = stringResource(R.string.settings_uip_url_dialog_title),
            placeholder = stringResource(R.string.settings_uip_url_placeholder),
            singleLine = true,
            onDismiss = { showUrlDialog = false },
            onConfirm = { url ->
                showUrlDialog = false
                onImportUrl(url)
            },
        )
    }

    detailPlugin?.let { plugin ->
        AppDialog(
            onDismiss = closeDetails,
            title = plugin.name,
            contentHeightFraction = 0.62f,
            buttons = {
                DialogButton(
                    label = stringResource(R.string.settings_uip_confirm_delete),
                    primary = false,
                    danger = true,
                ) { pendingDelete = plugin }
                DialogButton(stringResource(R.string.settings_uip_close), primary = true, onClick = closeDetails)
            },
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(AppSpacing.Gap / 2),
            ) {
                Text(stringResource(R.string.settings_uip_author, plugin.author), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.settings_uip_detail_version, plugin.version), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.settings_uip_detail_license, plugin.license), style = MaterialTheme.typography.bodyMedium)
                Text(stringResource(R.string.settings_uip_detail_size, formatBytes(plugin.sizeBytes)), style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(Modifier.height(AppSpacing.Gap))
            Text(
                text = stringResource(R.string.settings_uip_license_agreement),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(AppSpacing.Gap / 2))
            when {
                licenseTitle != plugin.name -> LinearProgressIndicator(Modifier.fillMaxWidth())
                licenseTexts.isEmpty() -> Text(
                    text = stringResource(R.string.settings_uip_license_missing),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                )
                else -> licenseTexts.entries.forEach { (path, content) ->
                    if (licenseTexts.size > 1) {
                        Text(
                            text = path,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth().padding(vertical = AppSpacing.Gap / 2),
                        )
                    }
                    SelectionContainer {
                        Text(
                            text = content,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.height(AppSpacing.Gap))
                }
            }
        }
    }

    pendingDelete?.let { plugin ->
        AppDialog(
            onDismiss = { pendingDelete = null },
            title = stringResource(R.string.settings_uip_delete_title),
            scrollable = false,
            buttons = {
                DialogButton(stringResource(R.string.settings_uip_cancel), primary = false) { pendingDelete = null }
                DialogButton(stringResource(R.string.settings_uip_confirm_delete), primary = true) {
                    pendingDelete = null
                    if (detailPluginId == plugin.id) closeDetails()
                    onRemove(plugin.id)
                }
            },
        ) {
            Text(
                stringResource(R.string.settings_uip_delete_message, plugin.name),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun ModeRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    clickEnabled: Boolean = true,
    subtitle: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = clickEnabled, onClick = onClick)
            .padding(horizontal = AppSpacing.RowHorizontal, vertical = AppSpacing.RowVertical),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            subtitle()
        }
        Text(
            text = stringResource(if (selected) R.string.settings_uip_enabled else R.string.settings_uip_not_enabled),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = AppSpacing.Gap),
        )
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.DialogButton(
    label: String,
    primary: Boolean,
    danger: Boolean = false,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier.weight(1f),
        shape = AppShape.Control,
        color = if (primary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = AppAlpha.DialogButtonSurface),
        onClick = onClick,
    ) {
        Text(
            text = label,
            color = when {
                primary -> MaterialTheme.colorScheme.onPrimary
                danger -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(vertical = 10.dp),
        )
    }
}
