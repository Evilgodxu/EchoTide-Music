package com.yichao.evilgodxu.screens.home.component.panel

import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Stable
import androidx.compose.ui.platform.LocalContext
import com.yichao.evilgodxu.data.music.playback.MusicPlaybackState
import com.yichao.evilgodxu.screens.home.component.analysis.LibraryAnalysisController
import com.yichao.evilgodxu.screens.home.component.audioinfo.timerSwitchEffect
import com.yichao.evilgodxu.theme.md_theme_dark_surface
import com.yichao.evilgodxu.LocalPlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

// 跨形态共享状态：旋转不重建 Activity，页面位置需保持
@Stable
internal class HomePanelState(
    val playbackState: MusicPlaybackState,
    // 曲库分析对话框显隐，关闭仅收起
    val libraryAnalysis: LibraryAnalysisController,
    // 并列页面位置，页面本身不感知滑动
    val pagerState: PagerState,
    private val scope: CoroutineScope,
) {
    // 播放列表面板显隐，显示时让出纵向手势
    var playlistVisible by mutableStateOf(false)
    // 音频信息面板显隐，与播放列表同为底部弹层
    var audioInfoVisible by mutableStateOf(false)
    var showTimer by mutableStateOf(false)
    // 背景代表色，供搜索与歌单浮层复用
    var backgroundColor by mutableStateOf(md_theme_dark_surface)
    // 待打开的歌手歌单，由歌单面板消费
    var pendingArtistPlaylist by mutableStateOf<String?>(null)
    // 停留在歌手页：标题栏隐藏；须在同一次回调写入，否则首帧闪出
    var playlistImmersive by mutableStateOf(false)
    // 下钻页：右滑回退并关闭首页翻页（仍显示标题栏）
    var playlistSwipeBack by mutableStateOf(false)

    val currentPage: HomePage
        get() = HomePage.entries[pagerState.currentPage]

    // 程序化切页意图：落位前一直保留，由当前在组合中的 Pager 执行
    // 存成状态而非一次协程，Pager 重建或转场被手势打断后仍能续上
    var pageRequest by mutableStateOf<HomePage?>(null)
        private set

    fun goToPage(page: HomePage) {
        pageRequest = page
    }

    internal fun onPageRequestDone(page: HomePage) {
        if (pageRequest == page) pageRequest = null
    }

    fun closePanels() {
        goToPage(HomePage.PLAYER)
    }

    // 定时关闭开关：开启照旧弹定时对话框，关闭直接重置并关闭
    fun applyTimerSwitch(enabled: Boolean) {
        val effect = timerSwitchEffect(enabled)
        if (effect.stopTimer) playbackState.stopTimer()
        showTimer = effect.showDialog
    }

    // 宽屏仅保留播放页：清掉其它页状态并落回播放器
    fun resetToPlayer() {
        pageRequest = null
        pendingArtistPlaylist = null
        playlistImmersive = false
        playlistSwipeBack = false
        scope.launch { pagerState.scrollToPage(HomePage.PLAYER.ordinal) }
    }

    // 打开歌手歌单：切到歌单面板并跳转
    // 直达歌手页时 Pager 直接落位，只留面板内那一层滑入；
    // 两段整宽位移同向叠加会让转场看起来快一倍
    fun openArtistPlaylist(artist: String) {
        pendingArtistPlaylist = artist
        // 直达歌手页不能再被未完成的切页意图拉走
        pageRequest = null
        scope.launch { pagerState.scrollToPage(HomePage.PLAYLIST.ordinal) }
    }
}

@Composable
internal fun rememberHomePanelState(): HomePanelState {
    val context = LocalContext.current
    val playbackState = LocalPlaybackState.current
    val scope = rememberCoroutineScope()
    // 默认播放器页，两侧页靠滑动进入
    val pagerState = rememberPagerState(initialPage = HomePage.PLAYER.ordinal) {
        HomePage.entries.size
    }
    return remember(context, playbackState, pagerState) {
        HomePanelState(
            playbackState = playbackState,
            libraryAnalysis = LibraryAnalysisController(),
            pagerState = pagerState,
            scope = scope,
        )
    }
}
