package com.yichao.evilgodxu.feature.home.component.permission

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import com.yichao.evilgodxu.core.permission.requestAllFilesAccess

@Composable
internal fun rememberAllFilesAccessRequest(onReturn: () -> Unit = {}): () -> Unit {
    val context = LocalContext.current
    val currentOnReturn by rememberUpdatedState(onReturn)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        currentOnReturn()
    }
    return remember(launcher, context) {
        { requestAllFilesAccess(context, launcher::launch) }
    }
}
