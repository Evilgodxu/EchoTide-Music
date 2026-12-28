package com.yichao.evilgodxu.core.ui.plugin

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h873dp-440dpi")
class PaperOverscrollTest {

    @get:Rule
    val rule = createAndroidComposeRule<UiSnapshotActivity>()

    @Test
    fun `列表触底继续上拉会驱动纸墨越界效果`() {
        var effect by mutableStateOf<PaperInkOverscrollEffect?>(null)
        rule.setContent {
            PaperOverscrollContainer(
                refreshable = false,
                overscrollEnabled = true,
                fontFamily = FontFamily.Serif,
                mu = Color.Gray,
                onRefresh = {},
                modifier = Modifier.fillMaxSize(),
                onEffectCreated = { effect = it },
            ) {
                LazyColumn(Modifier.fillMaxSize().testTag("paper-list")) {
                    items(40) { index ->
                        Text("第 $index 行", Modifier.fillMaxWidth().height(56.dp))
                    }
                }
            }
        }
        val list = rule.onNodeWithTag("paper-list")
        list.performScrollToIndex(39)
        rule.waitForIdle()
        list.performTouchInput { swipeUp(startY = bottom - 10f, endY = top + 10f, durationMillis = 240) }
        rule.waitForIdle()

        val created = requireNotNull(effect) { "越界效果未创建" }
        assertTrue("越界效果从未收到列表滚动", created.scrollDispatchCount > 0)
        assertTrue("底部上拉没有产生负向越界偏移：${created.minObservedOffset}", created.minObservedOffset < -4f)
    }

    @Test
    fun `无插件越界容器时同一手势的基准位移`() {
        var listState: LazyListState? = null
        rule.setContent {
            val state = rememberLazyListState()
            listState = state
            LazyColumn(state = state, modifier = Modifier.fillMaxSize().testTag("plain-list")) {
                items(40) { index ->
                    Text("第 $index 行", Modifier.fillMaxWidth().height(56.dp))
                }
            }
        }
        val list = rule.onNodeWithTag("plain-list")
        list.performTouchInput {
            down(center)
            moveBy(Offset(0f, -300f))
            up()
        }
        rule.waitForIdle()
        val state = requireNotNull(listState)
        val rowHeightPx = with(rule.density) { 56.dp.toPx() }
        val offset = state.firstVisibleItemIndex * rowHeightPx + state.firstVisibleItemScrollOffset
        assertTrue("基准列表滚了 ${offset}px", offset >= 250)
    }

    @Test
    fun `列表内容滚动紧跟手指而不是先进入越界阻尼`() {
        var listState: LazyListState? = null
        rule.setContent {
            val state = rememberLazyListState()
            listState = state
            PaperOverscrollContainer(
                refreshable = false,
                overscrollEnabled = true,
                fontFamily = FontFamily.Serif,
                mu = Color.Gray,
                onRefresh = {},
                modifier = Modifier.fillMaxSize(),
            ) {
                LazyColumn(state = state, modifier = Modifier.fillMaxSize().testTag("paper-list")) {
                    items(40) { index ->
                        Text("第 $index 行", Modifier.fillMaxWidth().height(56.dp))
                    }
                }
            }
        }
        val list = rule.onNodeWithTag("paper-list")
        list.performTouchInput {
            down(center)
            moveBy(Offset(0f, -300f))
            up()
        }
        rule.waitForIdle()
        val state = requireNotNull(listState)
        val rowHeightPx = with(rule.density) { 56.dp.toPx() }
        val offset = state.firstVisibleItemIndex * rowHeightPx + state.firstVisibleItemScrollOffset
        assertTrue("列表被越界效果吃掉了位移，只滚了 ${offset}px", offset >= 250)
    }

    @Test
    fun `普通甩动松手后继续惯性滚动`() {
        var listState: LazyListState? = null
        var effect: PaperInkOverscrollEffect? = null
        rule.setContent {
            val state = rememberLazyListState()
            listState = state
            PaperOverscrollContainer(
                refreshable = false,
                overscrollEnabled = true,
                fontFamily = FontFamily.Serif,
                mu = Color.Gray,
                onRefresh = {},
                modifier = Modifier.fillMaxSize(),
                onEffectCreated = { effect = it },
            ) {
                LazyColumn(state = state, modifier = Modifier.fillMaxSize().testTag("fling-list")) {
                    items(80) { index ->
                        Text("第 $index 行", Modifier.fillMaxWidth().height(56.dp))
                    }
                }
            }
        }
        val list = rule.onNodeWithTag("fling-list")
        list.performTouchInput { swipeUp(durationMillis = 120) }
        rule.waitForIdle()
        val state = requireNotNull(listState)
        val rowHeightPx = with(rule.density) { 56.dp.toPx() }
        val offset = state.firstVisibleItemIndex * rowHeightPx + state.firstVisibleItemScrollOffset
        assertTrue("松手后被越界效果截停，只滚了 ${offset}px", offset > 8 * rowHeightPx)
        assertTrue("越界效果未参与普通列表手势", (effect?.scrollDispatchCount ?: 0) > 0)
    }
}