package com.yichao.evilgodxu.feature.settings.component.dialog

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.yichao.evilgodxu.core.data.settings.ThemeMode
import com.yichao.evilgodxu.core.ui.AppDialog
import com.yichao.evilgodxu.core.ui.DialogOption
import com.yichao.evilgodxu.feature.settings.R

@Composable
internal fun ThemeSelectionDialog(
    currentTheme: ThemeMode,
    onDismiss: () -> Unit,
    onThemeSelected: (ThemeMode) -> Unit,
) {
    AppDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.settings_theme_dialog_title),
    ) {
        ThemeMode.entries.forEach { themeMode ->
            DialogOption(
                label = stringResource(themeLabelRes(themeMode)),
                selected = currentTheme == themeMode,
                onClick = { onThemeSelected(themeMode) },
            )
        }
    }
}

private fun themeLabelRes(themeMode: ThemeMode): Int = when (themeMode) {
    ThemeMode.SYSTEM -> R.string.theme_system
    ThemeMode.DARK -> R.string.theme_dark
    ThemeMode.LIGHT -> R.string.theme_light
}
