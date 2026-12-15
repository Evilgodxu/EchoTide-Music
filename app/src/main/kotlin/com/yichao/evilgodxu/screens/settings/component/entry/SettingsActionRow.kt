package com.yichao.evilgodxu.screens.settings.component.entry

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.theme.AppAlpha
import com.yichao.evilgodxu.theme.AppSpacing
import com.yichao.evilgodxu.ui.icons.AppIcons

/** 动作行：与开关行同排版，右侧改为进入箭头 */
@Composable
fun SettingsActionRow(
    title: String,
    description: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = AppSpacing.RowHorizontal, vertical = AppSpacing.RowVertical),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 16.sp,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = description,
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = AppAlpha.Secondary),
            )
        }
        Spacer(Modifier.width(12.dp))
        Icon(
            imageVector = AppIcons.KeyboardArrowRight,
            // 行内已有标题，图标不再重复播报
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = AppAlpha.Secondary),
            modifier = Modifier.size(20.dp),
        )
    }
}