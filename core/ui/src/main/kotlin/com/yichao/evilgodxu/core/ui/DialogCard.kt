package com.yichao.evilgodxu.core.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.yichao.evilgodxu.core.ui.theme.AppAlpha
import com.yichao.evilgodxu.core.ui.theme.AppShape

// 统一卡片对话框容器：首页内复用当前模糊背景帧作磨砂底
@Composable
fun DialogCard(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val surface = MaterialTheme.colorScheme.surface
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = AppShape.Container,
            color = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurface,
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .immersiveBackdrop(
                    shape = AppShape.Container,
                    baseColor = surface,
                    baseAlpha = AppAlpha.ImmersiveDialog,
                ),
        ) {
            content()
        }
    }
}
