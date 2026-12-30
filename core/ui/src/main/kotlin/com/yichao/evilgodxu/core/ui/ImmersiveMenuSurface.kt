package com.yichao.evilgodxu.core.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import com.yichao.evilgodxu.core.ui.theme.AppAlpha
import com.yichao.evilgodxu.core.ui.theme.AppShape

/**
 * 统一沉浸浮层菜单容器：下拉菜单与长按菜单共用同一磨砂底与描边，背景处理与对话框一致。
 * 基色取 surface（浅色纯白、深色深炭灰），与列表卡片 surfaceContainerHigh 拉开明暗差。
 */
@Composable
fun ImmersiveMenuSurface(
    modifier: Modifier = Modifier,
    shape: Shape = AppShape.Option,
    baseColor: Color = MaterialTheme.colorScheme.surface,
    content: @Composable () -> Unit,
) {
    Surface(
        shape = shape,
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        modifier = modifier.immersiveBackdrop(
            shape = shape,
            baseColor = baseColor,
            baseAlpha = AppAlpha.ImmersiveDialog,
        ),
        content = content,
    )
}
