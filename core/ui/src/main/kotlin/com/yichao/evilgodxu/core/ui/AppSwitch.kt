package com.yichao.evilgodxu.core.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.yichao.evilgodxu.core.ui.theme.AppAlpha
import com.yichao.evilgodxu.core.ui.theme.AppMotion
import com.yichao.evilgodxu.core.ui.theme.AppShape

private val SWITCH_TRACK_WIDTH = 40.dp
private val SWITCH_TRACK_HEIGHT = 24.dp
private val SWITCH_THUMB_SIZE = 16.dp
private val SWITCH_THUMB_MARGIN = 4.dp
private val SWITCH_THUMB_TRAVEL =
    SWITCH_TRACK_WIDTH - SWITCH_THUMB_SIZE - SWITCH_THUMB_MARGIN * 2

// Material3 Switch 内部固定圆形滑块且未开放 thumbShape；自绘同款轨道以承载圆角矩形滑块
@Composable
fun AppSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    uncheckedTrackColor: Color? = null,
    uncheckedThumbColor: Color? = null,
) {
    val colors = MaterialTheme.colorScheme
    val trackColor by animateColorAsState(
        targetValue = if (checked) colors.primary else (uncheckedTrackColor ?: colors.surfaceContainerHighest),
        animationSpec = tween(AppMotion.SwitchToggle),
        label = "switchTrackColor",
    )
    val thumbColor by animateColorAsState(
        targetValue = if (checked) colors.onPrimary else (uncheckedThumbColor ?: colors.onSurfaceVariant),
        animationSpec = tween(AppMotion.SwitchToggle),
        label = "switchThumbColor",
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) SWITCH_THUMB_TRAVEL else 0.dp,
        animationSpec = tween(AppMotion.SwitchToggle),
        label = "switchThumbOffset",
    )
    val interactionSource = remember { MutableInteractionSource() }

    // onCheckedChange 为 null 时由外层卡片统一接管点击与开关语义，避免重复可点节点
    val toggleModifier = if (onCheckedChange != null) {
        Modifier
            .minimumInteractiveComponentSize()
            .toggleable(
                value = checked,
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
    } else {
        Modifier
    }

    Box(
        modifier = modifier.then(toggleModifier),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(SWITCH_TRACK_WIDTH, SWITCH_TRACK_HEIGHT)
                .then(if (enabled) Modifier else Modifier.alpha(AppAlpha.Disabled))
                .clip(AppShape.Micro)
                .background(trackColor, AppShape.Micro)
                .padding(SWITCH_THUMB_MARGIN),
        ) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(thumbOffset.roundToPx(), 0) }
                    .size(SWITCH_THUMB_SIZE)
                    .background(thumbColor, AppShape.Thumb),
            )
        }
    }
}
