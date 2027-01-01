package com.yichao.evilgodxu.feature.home.component.panel

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.core.view.drawToBitmap
import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.data.metadata.MetadataEnricher
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.playlist.AlbumOrderStore
import com.yichao.evilgodxu.core.data.playlist.ArtistOrderStore
import com.yichao.evilgodxu.core.data.playlist.FavoriteOrderStore
import com.yichao.evilgodxu.core.data.playlist.PlaylistStore
import com.yichao.evilgodxu.core.data.proxy.ProxySourceStore
import com.yichao.evilgodxu.core.ui.LocalScreenActive
import com.yichao.evilgodxu.core.ui.TRACK_DISSOLVE_ENTER_SCALE
import com.yichao.evilgodxu.core.ui.TRACK_DISSOLVE_EXIT_MS
import com.yichao.evilgodxu.core.ui.TRACK_DISSOLVE_EXIT_SCALE
import com.yichao.evilgodxu.core.ui.TRACK_DISSOLVE_MS
import com.yichao.evilgodxu.feature.home.component.playlist.PlaylistPanelHost
import com.yichao.evilgodxu.feature.home.component.search.OnlineSearchPanelHost
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// 邻居页预组合延时：首帧落定后再补，避免与启动争主线程
private const val NEIGHBOR_PREFETCH_DELAY_MS = 500L

private const val TAG = "HomePanels"

// 并列页面，拖动吸附由 Pager 结算；程序化切页走快照叠化
@Composable
internal fun HomePanels(
    panelState: HomePanelState,
    // 标题栏高度：搜索与歌单页内容下移（歌手页除外）
    topInset: Dp,
    // 歌单总览页继续左滑时的去向：打开设置页
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    playbackState: MusicPlaybackState,
    playlistStore: PlaylistStore,
    artistOrderStore: ArtistOrderStore,
    albumOrderStore: AlbumOrderStore,
    favoriteOrderStore: FavoriteOrderStore,
    proxySourceStore: ProxySourceStore,
    metadataEnricher: MetadataEnricher,
    // 播放器页，主体由调用方按形态提供
    playerPage: @Composable () -> Unit,
) {
    val pagerState = panelState.pagerState
    val view = LocalView.current
    // 覆盖层压住时已整体不活跃；此处再按翻页收窄，同一时刻只让一页推帧
    val ownerActive = LocalScreenActive.current
    val scrolling = pagerState.isScrollInProgress
    val currentPage = pagerState.currentPage
    // 邻居页预组合延后到首帧之后，冷启动不为看不见的页面付组合成本
    var neighborPages by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        delay(NEIGHBOR_PREFETCH_DELAY_MS)
        neighborPages = 1
    }
    // 程序化切页叠化：旧页整屏快照盖在上层散去，新页自轻微收拢显影
    var oldFrame by remember { mutableStateOf<ImageBitmap?>(null) }
    // 入场 0→1：新页缩放与显影；退场 0→1：旧快照缩放与消散
    val enterProgress = remember { Animatable(1f) }
    val exitProgress = remember { Animatable(1f) }
    // 叠化归属：新意图打断旧转场时，旧协程收尾不得清掉新转场的画面
    var dissolveOwner by remember { mutableIntStateOf(0) }
    // 切页意图在此执行：意图留在状态里，动画被打断或 Pager 重建后仍会按目标落位
    val pageRequest = panelState.pageRequest
    LaunchedEffect(pagerState, pageRequest) {
        val target = pageRequest ?: return@LaunchedEffect
        val owner = ++dissolveOwner
        try {
            if (pagerState.currentPage != target.ordinal) {
                val snapshot = captureScreen(view)
                // 先取旧画面再瞬移落位；取图失败则直接落位，不留半截动画
                pagerState.scrollToPage(target.ordinal)
                if (snapshot != null) {
                    oldFrame = snapshot
                    exitProgress.snapTo(0f)
                    enterProgress.snapTo(0f)
                    coroutineScope {
                        launch {
                            enterProgress.animateTo(
                                targetValue = 1f,
                                animationSpec = tween(TRACK_DISSOLVE_MS, easing = LinearOutSlowInEasing),
                            )
                        }
                        launch {
                            exitProgress.animateTo(
                                targetValue = 1f,
                                animationSpec = tween(TRACK_DISSOLVE_EXIT_MS, easing = FastOutLinearInEasing),
                            )
                        }
                    }
                }
            }
        } finally {
            // 被打断也要落位并复位意图，否则意图残留会让翻页一直处于关闭状态
            withContext(NonCancellable) {
                if (dissolveOwner == owner) {
                    oldFrame = null
                    enterProgress.snapTo(1f)
                    exitProgress.snapTo(1f)
                }
                if (panelState.pageRequest == target) {
                    if (pagerState.currentPage != target.ordinal) {
                        pagerState.scrollToPage(target.ordinal)
                    }
                    panelState.onPageRequestDone(target)
                }
            }
        }
    }
    Box(modifier = modifier.fillMaxSize()) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    // 只读动画值，逐帧走绘制层不重组
                    val enter = enterProgress.value
                    val scale = TRACK_DISSOLVE_ENTER_SCALE + (1f - TRACK_DISSOLVE_ENTER_SCALE) * enter
                    scaleX = scale
                    scaleY = scale
                    alpha = enter
                },
            // 面板展开、歌手页、下钻层与切页转场期间关闭翻页：一次滑动只对应一个去向
            userScrollEnabled = pageRequest == null &&
                !panelState.playlistVisible &&
                !panelState.audioInfoVisible &&
                !panelState.playlistImmersive &&
                !panelState.playlistSwipeBack,
            // 首帧只组合当前页；邻居页稍后补上，滑动仍是即见
            beyondViewportPageCount = neighborPages,
            key = { HomePage.entries[it] },
        ) { index ->
            // 滑动中相邻页可见，两页都保持活跃；落定后只留当前页
            val pageActive = scrolling || index == currentPage
            CompositionLocalProvider(LocalScreenActive provides (ownerActive && pageActive)) {
                when (HomePage.entries[index]) {
                    HomePage.SEARCH -> OnlineSearchPanelHost(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(top = topInset),
                            playbackState = playbackState,
                            proxySourceStore = proxySourceStore,
                    )

                    HomePage.PLAYER -> playerPage()
                    HomePage.PLAYLIST -> PlaylistPanelHost(
                        // 离开歌单页即关闭，回退栈复位
                        visible = panelState.currentPage == HomePage.PLAYLIST,
                        // 顶部内边距由面板分配，沉浸头图铺到标题栏后方
                        topInset = topInset,
                        // 歌手页在场时让出标题栏
                        onImmersivePageChange = { panelState.playlistImmersive = it },
                        // 下钻层接管横滑，首页翻页让位
                        onSwipeBackChange = { panelState.playlistSwipeBack = it },
                        // 歌手页回退直接回播放器
                        onClose = { panelState.closePanels() },
                        // 歌单总览页继续左滑进入设置页
                        onOpenSettings = onOpenSettings,
                        // 点击播放器歌手信息后请求打开的歌手歌单
                        pendingArtist = panelState.pendingArtistPlaylist,
                        onPendingArtistHandled = { panelState.pendingArtistPlaylist = null },
                        modifier = Modifier.fillMaxSize(),
                        playbackState = playbackState,
                        playlistStore = playlistStore,
                        artistOrderStore = artistOrderStore,
                        albumOrderStore = albumOrderStore,
                        favoriteOrderStore = favoriteOrderStore,
                        proxySourceStore = proxySourceStore,
                        metadataEnricher = metadataEnricher,
                    )
                }
            }
        }
        // 旧画面快照：与切歌退场同参数，缓慢放大并散去；不接管手势
        val frame = oldFrame
        if (frame != null) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val exit = exitProgress.value
                val scaleFactor = 1f + (TRACK_DISSOLVE_EXIT_SCALE - 1f) * exit
                scale(scaleFactor, pivot = center) {
                    drawImage(image = frame, alpha = 1f - exit)
                }
            }
        }
    }
}

// 整屏快照：与组合根同坐标，叠化时直接铺满同一区域
private fun captureScreen(view: android.view.View): ImageBitmap? =
    runCatching { view.drawToBitmap().asImageBitmap() }
        .onFailure { CrashLogManager.logException(TAG, "首页切页取快照失败", it) }
        .getOrNull()
