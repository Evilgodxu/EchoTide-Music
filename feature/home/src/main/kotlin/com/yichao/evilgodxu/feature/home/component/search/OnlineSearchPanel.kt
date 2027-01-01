package com.yichao.evilgodxu.feature.home.component.search

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yichao.evilgodxu.core.data.api.MusicQuality
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore
import com.yichao.evilgodxu.core.model.MusicSearchSource
import com.yichao.evilgodxu.core.model.NeteaseSongSearchResult
import com.yichao.evilgodxu.core.ui.AppDialog
import com.yichao.evilgodxu.core.ui.AppIcons
import com.yichao.evilgodxu.core.ui.DialogOption
import com.yichao.evilgodxu.core.ui.ExpandDirection
import com.yichao.evilgodxu.core.ui.ExpandPicker
import com.yichao.evilgodxu.core.ui.LocalScreenActive
import com.yichao.evilgodxu.core.ui.SEARCH_BAR_BORDER_ALPHA
import com.yichao.evilgodxu.core.ui.SEARCH_BAR_FILL_ALPHA
import com.yichao.evilgodxu.core.ui.rememberSyncedTextFieldState
import com.yichao.evilgodxu.core.ui.theme.AppShape
import com.yichao.evilgodxu.feature.home.R
import com.yichao.evilgodxu.feature.home.component.dialog.SearchResultsLazyList
import com.yichao.evilgodxu.feature.home.component.qualityLabelRes
import com.yichao.evilgodxu.feature.home.component.rememberOnlinePlatformOptions

// 搜索条 44dp 圆角矩形，白填充与描边不依赖封面
private val SearchBarHeight = 44.dp
private val SearchBarShape = AppShape.Control
private val SearchBarFill = Color.White.copy(alpha = SEARCH_BAR_FILL_ALPHA)
private val SearchBarBorder = Color.White.copy(alpha = SEARCH_BAR_BORDER_ALPHA)

// 在线搜索面板：输入、历史与结果在此封装；状态来自 ViewModel，本组件只负责渲染
@Composable
internal fun OnlineSearchPanel(
    uiState: OnlineSearchUiState,
    onQueryChange: (String) -> Unit,
    onClearQuery: () -> Unit,
    onSearch: () -> Unit,
    onSourceSelect: (MusicSearchSource) -> Unit,
    onHistoryClick: (String) -> Unit,
    onHistoryRemove: (String) -> Unit,
    onHistoryClear: () -> Unit,
    onLoadMore: suspend () -> Unit,
    onResultClick: (NeteaseSongSearchResult) -> Unit,
    onQualitySelect: (MusicQuality) -> Unit,
    onQualityDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    proxySourceStore: ProxySourceStore,
) {
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    // 聚焦态，键盘展开时拦截空白点击
    var searchInputFocused by remember { mutableStateOf(false) }
    // 离开搜索页即收起键盘并释放焦点，避免键盘跟到播放页
    val screenActive = LocalScreenActive.current
    LaunchedEffect(screenActive) {
        if (!screenActive) {
            keyboardController?.hide()
            focusManager.clearFocus()
        }
    }
    Box(modifier = modifier) {
        // 拦截层在内容之下，不抢上层交互
        if (searchInputFocused) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(focusManager) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            val up = waitForUpOrCancellation()
                            if (up != null) {
                                up.consume()
                                focusManager.clearFocus()
                            }
                        }
                    }
            )
        }
        // 键盘只压缩上方结果区，把底部历史与搜索框抬到键盘上方；底部导航留白与播放页同规则
        val density = LocalDensity.current
        val navigationBarBottom = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
        val imeBottom = with(density) { WindowInsets.ime.getBottom(this).toDp() }
        val bottomClearance = searchBottomClearance(navigationBarBottom, imeBottom)
        // 键盘由展开变为收起时释放输入焦点，避免搜索框光标继续闪烁
        val keyboardVisible = imeBottom > 0.dp
        var keyboardShown by remember { mutableStateOf(false) }
        LaunchedEffect(keyboardVisible) {
            if (keyboardVisible) {
                keyboardShown = true
            } else if (keyboardShown) {
                keyboardShown = false
                focusManager.clearFocus()
            }
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.ime)
        ) {
            PanelHeader()
            // 上方区域留给结果/空态，把「最近搜索 + 搜索框」压进底部拇指区
            if (uiState.showResults) {
                SearchResultList(
                    uiState = uiState,
                    onSearch = onSearch,
                    // 有历史时刷新并入下方「清空」右侧；无历史时保留在结果标题行兜底
                    showRefresh = uiState.history.isEmpty(),
                    onLoadMore = onLoadMore,
                    onResultClick = onResultClick,
                    modifier = Modifier.weight(1f),
                )
            } else if (uiState.history.isEmpty()) {
                // 无历史无结果时显示空态提示
                SearchEmptyHint(modifier = Modifier.weight(1f))
            } else {
                Spacer(modifier = Modifier.weight(1f))
            }
            // 底部聚合：历史与搜索框紧邻，键盘弹出时整组贴在键盘上方
            if (uiState.history.isNotEmpty()) {
                SearchHistoryTags(
                    history = uiState.history,
                    onQueryClick = onHistoryClick,
                    onRemove = onHistoryRemove,
                    onClear = onHistoryClear,
                    onRefresh = onSearch,
                    refreshEnabled = !uiState.isSearching,
                )
                Spacer(modifier = Modifier.height(8.dp))
            }
            SearchInput(
                uiState = uiState,
                onQueryChange = onQueryChange,
                onClearQuery = onClearQuery,
                onSearch = onSearch,
                onSourceSelect = onSourceSelect,
                onFocusChanged = { searchInputFocused = it },
                proxySourceStore = proxySourceStore,
            )
            Spacer(modifier = Modifier.height(bottomClearance))
            // 音质选择对话框（独立窗口，不参与面板布局）
            SearchQualityDialog(
                track = uiState.qualityPickTrack,
                busy = uiState.qualityBusy,
                pendingQuality = uiState.pendingQuality,
                error = uiState.qualityError,
                onQualitySelect = onQualitySelect,
                onQualityDismiss = onQualityDismiss,
            )
        }
    }
}

// 标题栏只显示标题，保持紧凑 44dp 高度，不附加按钮
@Composable
private fun PanelHeader() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(44.dp)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.music_panel_search_title),
            color = Color.White,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

// 输入框：左侧「平台 + 竖分隔线」分段切换（菜单向上弹出），后接输入区与清空
@Composable
private fun SearchInput(
    uiState: OnlineSearchUiState,
    proxySourceStore: ProxySourceStore,
    onQueryChange: (String) -> Unit,
    onClearQuery: () -> Unit,
    onSearch: () -> Unit,
    onSourceSelect: (MusicSearchSource) -> Unit,
    onFocusChanged: (Boolean) -> Unit,
) {
    val keyboardController = LocalSoftwareKeyboardController.current
    val platformOptions = rememberOnlinePlatformOptions(proxySourceStore = proxySourceStore)
    // 当前平台不在候选时回退平台键
    val currentPlatformName = platformOptions.firstOrNull { it.source == uiState.source }?.name
        ?: uiState.source.key
    // 当前选中平台：菜单高亮以完整候选为准
    val currentPlatform = platformOptions.firstOrNull { it.source == uiState.source }
    val searchState = rememberSyncedTextFieldState(uiState.query, onQueryChange)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp)
            .height(SearchBarHeight)
            .clip(SearchBarShape)
            .background(SearchBarFill)
            .border(
                width = 1.dp,
                color = SearchBarBorder,
                shape = SearchBarShape
            ),
        contentAlignment = Alignment.CenterStart
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 平台切换触发器：搜索框在底部，菜单向上展开避免钻入导航栏/键盘
            ExpandPicker(
                options = platformOptions,
                selected = currentPlatform,
                expandDirection = ExpandDirection.Up,
                horizontalAlignment = Alignment.Start,
                trigger = {
                    Row(
                        modifier = Modifier.padding(start = 14.dp, end = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = currentPlatformName,
                            color = Color.White.copy(alpha = 0.88f),
                            fontSize = 12.sp,
                        )
                        Icon(
                            imageVector = AppIcons.KeyboardArrowDown,
                            contentDescription = null,
                            tint = Color.White.copy(alpha = 0.6f),
                            modifier = Modifier.size(14.dp)
                        )
                    }
                },
                itemContent = { platform, _ ->
                    Text(
                        text = platform.name,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 13.sp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                    )
                },
                onItemClick = { platform -> onSourceSelect(platform.source) },
            )
            // 细分隔线划清「平台切换」与「关键词输入」边界
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(15.dp)
                    .background(Color.White.copy(alpha = 0.22f))
            )
            BasicTextField(
                state = searchState,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 10.dp)
                    .onFocusChanged { onFocusChanged(it.isFocused) },
                textStyle = MaterialTheme.typography.bodyMedium.copy(
                    color = Color.White,
                    fontSize = 14.sp
                ),
                cursorBrush = SolidColor(Color.White),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                onKeyboardAction = KeyboardActionHandler {
                    // 回车触发搜索时收起键盘
                    keyboardController?.hide()
                    onSearch()
                },
                lineLimits = TextFieldLineLimits.SingleLine,
                decorator = TextFieldDecorator { innerTextField ->
                    Box {
                        if (searchState.text.isEmpty()) {
                            Text(
                                text = stringResource(R.string.music_panel_search_placeholder),
                                color = Color.White.copy(alpha = 0.5f),
                                fontSize = 14.sp
                            )
                        }
                        innerTextField()
                    }
                }
            )
            if (searchState.text.isNotEmpty()) {
                IconButton(
                    onClick = onClearQuery,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = AppIcons.Close,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

// 无历史无结果时的空态提示
@Composable
private fun SearchEmptyHint(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = stringResource(R.string.music_panel_search_empty_hint),
            color = Color.White.copy(alpha = 0.35f),
            fontSize = 12.sp,
        )
    }
}

// 搜索状态区：结果计数/刷新/加载/空/列表
@Composable
private fun SearchResultList(
    uiState: OnlineSearchUiState,
    onSearch: () -> Unit,
    showRefresh: Boolean,
    onLoadMore: suspend () -> Unit,
    onResultClick: (NeteaseSongSearchResult) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            // 结果区位于顶栏与底部历史组之间，上下留白收紧
            .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 8.dp)
    ) {
        val resultCount = uiState.results.size
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // 标题贴住内容，与历史区块同规则
                .padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 结果标题，与最近搜索共用样式
            SearchSectionLabel(
                text = pluralStringResource(R.plurals.music_panel_search_result_count, resultCount, resultCount),
            )
            if (showRefresh) {
                // 与历史「清空」共用动作按钮样式
                SearchPanelAction(
                    icon = AppIcons.Refresh,
                    label = stringResource(R.string.music_panel_search_refresh),
                    // 搜索中禁用，避免重复发起
                    enabled = !uiState.isSearching,
                    onClick = onSearch,
                )
            }
        }
        // 加载/空/结果间淡入淡出
        AnimatedContent(
            targetState = when {
                uiState.isSearching -> 0
                uiState.results.isEmpty() -> 1
                else -> 2
            },
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "search_state",
        ) { state ->
            when (state) {
                0 -> Column(
                    modifier = Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(24.dp),
                        strokeWidth = 2.dp,
                        color = Color.White
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = stringResource(R.string.music_panel_search_loading),
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 12.sp
                    )
                }
                1 -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.music_panel_search_no_results),
                        color = Color.White.copy(alpha = 0.6f),
                        fontSize = 12.sp
                    )
                }
                else -> {
                    SearchResultsLazyList(
                        results = uiState.results,
                        hasMore = uiState.hasMoreResults,
                        isSearching = uiState.isSearching,
                        onLoadMore = onLoadMore,
                        onResultClick = onResultClick,
                        titleColor = Color.White,
                        tint = Color.White,
                    )
                }
            }
        }
    }
}

// 音质选择：失败不关闭，保留供换档重试
@Composable
private fun SearchQualityDialog(
    track: NeteaseSongSearchResult?,
    busy: Boolean,
    pendingQuality: MusicQuality?,
    error: String?,
    onQualitySelect: (MusicQuality) -> Unit,
    onQualityDismiss: () -> Unit,
) {
    if (track == null) return
    // 待播歌曲信息
    AppDialog(
        onDismiss = onQualityDismiss,
        title = stringResource(R.string.music_panel_quality_title),
    ) {
        Text(
            text = listOf(track.title, track.artist)
                .filter { it.isNotBlank() }
                .joinToString(" - "),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(bottom = 8.dp),
        )
        // 档位卡片：尝试中禁用，只列可选档位
        MusicQuality.entries.filter { it.userSelectable }.forEach { quality ->
            DialogOption(
                label = stringResource(qualityLabelRes(quality)),
                enabled = !busy,
                // 加载态挂在点选行，不另起一行
                loading = busy && pendingQuality == quality,
                onClick = { onQualitySelect(quality) },
            )
        }
        // 最近一次音质尝试失败提示
        if (error != null) {
            Text(
                text = error,
                color = MaterialTheme.colorScheme.error,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
            )
        }
    }
}
