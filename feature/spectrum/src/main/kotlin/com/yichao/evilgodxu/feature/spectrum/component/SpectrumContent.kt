package com.yichao.evilgodxu.feature.spectrum.component

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yichao.evilgodxu.core.ui.PageTopBar
import com.yichao.evilgodxu.core.ui.AppWindowWidthClass
import com.yichao.evilgodxu.feature.spectrum.R
import com.yichao.evilgodxu.feature.spectrum.SpectrumUiState

// 留白：窄窗只留底部 8dp，宽窗四周 12dp
private val COMPACT_CONTENT_PADDING = PaddingValues(bottom = 8.dp)
private val EXPANDED_CONTENT_PADDING = PaddingValues(start = 12.dp, end = 12.dp, bottom = 12.dp)

// 频谱页骨架：留白随宽度尺寸类调整
@Composable
internal fun SpectrumContent(
    windowWidthClass: AppWindowWidthClass,
    uiState: SpectrumUiState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val contentPadding = if (windowWidthClass == AppWindowWidthClass.Compact) {
        COMPACT_CONTENT_PADDING
    } else {
        EXPANDED_CONTENT_PADDING
    }
    Scaffold(
        modifier = modifier,
        topBar = {
            PageTopBar(
                title = uiState.title.ifBlank { stringResource(R.string.spectrum_screen_title) },
                onBack = onBack,
            )
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { innerPadding ->
        SpectrumBody(
            uiState = uiState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(contentPadding),
        )
    }
}
