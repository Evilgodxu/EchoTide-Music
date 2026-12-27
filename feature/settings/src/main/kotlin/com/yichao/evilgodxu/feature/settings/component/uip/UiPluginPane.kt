package com.yichao.evilgodxu.feature.settings.component.uip

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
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
import com.yichao.evilgodxu.core.model.uiplugin.UiInstalledPlugin
import com.yichao.evilgodxu.core.ui.AppDialog
import com.yichao.evilgodxu.core.ui.AppIcons
import com.yichao.evilgodxu.core.ui.GroupCard
import com.yichao.evilgodxu.core.ui.theme.AppShape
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
            icon = AppIcons.Palette,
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
    val activeName = plugins.firstOrNull { it.id == activePluginId }?.name

    val fileLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) onImportUri(uri.toString())
    }

    SettingsScrollColumn(innerPadding = innerPadding) {
        GroupCard(title = stringResource(R.string.settings_uip_section_mode)) {
            ModeRow(
                title = stringResource(R.string.settings_uip_official_title),
                subtitle = stringResource(R.string.settings_uip_official_subtitle),
                selected = activePluginId.isBlank() || activeError != null,
                onClick = { onSelect("") },
            )
            if (activeName != null && activeError == null) {
                ModeRow(
                    title = activeName,
                    subtitle = stringResource(R.string.settings_uip_active_tag),
                    selected = true,
                    onClick = { onSelect("") },
                )
            }
            if (!activeError.isNullOrBlank()) {
                Text(
                    text = stringResource(R.string.settings_uip_fallback_prefix) + activeError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
        }

        GroupCard(title = stringResource(R.string.settings_uip_section_installed)) {
            SettingsEntry(
                icon = AppIcons.Folder,
                title = stringResource(R.string.settings_uip_import_file),
                subtitle = stringResource(R.string.settings_uip_import_file_subtitle),
                onClick = { fileLauncher.launch(arrayOf("*/*")) },
            )
            SettingsEntry(
                icon = AppIcons.Palette,
                title = stringResource(R.string.settings_uip_import_url),
                subtitle = stringResource(R.string.settings_uip_import_url_subtitle),
                onClick = { showUrlDialog = true },
            )
            if (busy) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(
                        stringResource(R.string.settings_uip_importing),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 8.dp),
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
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                )
            }
            if (plugins.isEmpty()) {
                Text(
                    stringResource(R.string.settings_uip_empty_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                )
            } else {
                plugins.forEach { plugin ->
                    PluginRow(
                        plugin = plugin,
                        active = plugin.id == activePluginId && activeError == null,
                        onSelect = { onSelect(plugin.id) },
                        onLicense = { onOpenLicense(plugin.id) },
                        onDelete = { pendingDelete = plugin },
                    )
                }
            }
        }

        GroupCard(title = stringResource(R.string.settings_uip_section_safety)) {
            Text(
                stringResource(R.string.settings_uip_safety_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            )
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

    pendingDelete?.let { plugin ->
        AppDialog(
            onDismiss = { pendingDelete = null },
            title = stringResource(R.string.settings_uip_delete_title),
            scrollable = false,
            buttons = {
                DialogButton(stringResource(R.string.settings_uip_cancel), primary = false) { pendingDelete = null }
                DialogButton(stringResource(R.string.settings_uip_confirm_delete), primary = true) {
                    pendingDelete = null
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

    licenseTitle?.let { title ->
        AppDialog(
            onDismiss = onCloseLicense,
            title = stringResource(R.string.settings_uip_license) + " · " + title,
            scrollable = false,
            buttons = {
                DialogButton(stringResource(R.string.settings_uip_close), primary = true, onClick = onCloseLicense)
            },
        ) {
            if (licenseTexts.isEmpty()) {
                Text(stringResource(R.string.settings_uip_license_missing), fontSize = 13.sp)
            } else {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    licenseTexts.entries.forEach { (path, content) ->
                        item(key = path) {
                            Text(
                                path,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 6.dp, bottom = 4.dp),
                            )
                            SelectionContainer {
                                Text(content, fontSize = 11.sp, lineHeight = 17.sp)
                            }
                            Spacer(Modifier.height(12.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeRow(title: String, subtitle: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        }
        if (selected) {
            Icon(AppIcons.Check, contentDescription = stringResource(R.string.settings_uip_active_tag), tint = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
private fun PluginRow(plugin: UiInstalledPlugin, active: Boolean, onSelect: () -> Unit, onLicense: () -> Unit, onDelete: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .background(if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.07f) else MaterialTheme.colorScheme.surface)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable(onClick = onSelect)) {
                Text(
                    "${plugin.name}  v${plugin.version}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    stringResource(R.string.settings_uip_meta_license, plugin.author, plugin.license, "%.1f".format(plugin.sizeBytes / 1024.0 / 1024.0)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                )
            }
            Text(
                text = stringResource(if (active) R.string.settings_uip_active_tag else R.string.settings_uip_use),
                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.clickable(onClick = onSelect).padding(horizontal = 10.dp, vertical = 8.dp),
            )
        }
        Row {
            Text(
                stringResource(R.string.settings_uip_license),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable(onClick = onLicense).padding(end = 16.dp, top = 4.dp),
            )
            Text(
                stringResource(R.string.settings_uip_confirm_delete),
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.clickable(onClick = onDelete).padding(end = 16.dp, top = 4.dp),
            )
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.DialogButton(label: String, primary: Boolean, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.weight(1f),
        shape = AppShape.Control,
        color = if (primary) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
        onClick = onClick,
    ) {
        Text(
            text = label,
            color = if (primary) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(vertical = 10.dp),
        )
    }
}
