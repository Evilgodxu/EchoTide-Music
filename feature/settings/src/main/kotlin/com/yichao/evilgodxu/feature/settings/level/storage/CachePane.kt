package com.yichao.evilgodxu.feature.settings.level.storage

import android.app.Application
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory

/** 存储层级：进入与回前台都重采一次 */
@Composable
internal fun CachePane(innerPadding: PaddingValues) {
    val application = LocalContext.current.applicationContext as Application
    val viewModel: CacheViewModel = viewModel(
        factory = viewModelFactory {
            initializer { CacheViewModel(environment = AndroidCacheEnvironment(application)) }
        },
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { viewModel.refresh() }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }
    CacheUsageGroups(
        state = uiState,
        onRefresh = viewModel::refresh,
        onToggleGroup = viewModel::toggleGroup,
        onToggleCategory = viewModel::toggleCategory,
        onClearCategory = viewModel::clearCategory,
        onClearQuick = viewModel::clearQuick,
        innerPadding = innerPadding,
    )
}
