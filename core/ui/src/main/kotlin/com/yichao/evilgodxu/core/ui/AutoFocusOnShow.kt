package com.yichao.evilgodxu.core.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import com.yichao.evilgodxu.core.common.ignoreFailure

// 弹窗输入框首帧挂载后再取焦，让软键盘随弹窗自动唤起
@Composable
fun Modifier.autoFocusOnShow(): Modifier {
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    LaunchedEffect(Unit) {
        withFrameNanos { }
        ignoreFailure { focusRequester.requestFocus() }
        keyboardController?.show()
    }
    return focusRequester(focusRequester)
}
