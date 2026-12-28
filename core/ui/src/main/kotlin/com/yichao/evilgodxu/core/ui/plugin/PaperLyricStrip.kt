package com.yichao.evilgodxu.core.ui.plugin

import android.os.Build
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yichao.evilgodxu.core.model.LyricLine
import com.yichao.evilgodxu.core.model.lyricIntroCountInStep
import com.yichao.evilgodxu.core.model.uiplugin.UiNode

internal const val PaperLyricStripMorphMs = 460
private val PaperLyricStripEase = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)

internal fun introCountInStep(lines: List<LyricLine>, positionMs: Long): Int? =
    lyricIntroCountInStep(lines, positionMs)

internal data class LyricStripFrame(
    val key: Any,
    val introStep: Int?,
    val main: String,
    val translation: String,
)

/**
 * 播放页底部歌词条：与参考主题同一 70dp（含 8dp 顶边距）容器，主歌词与译文作为一个 Pair 单元做 460ms
 * 墨迹颗粒过渡；前奏三段倒数圆点居中放在 62dp 内容盒里，步进切换只原位点亮不参与过渡。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PaperLyricStripNode(
    node: UiNode,
    env: UiRenderEnv,
    modifier: Modifier,
    fontFamily: FontFamily,
) {
    val lyrics by env.bridge.lyrics.collectAsStateWithLifecycle()
    val scopeMap = env.stateMaps["lyrics"]
    val showTranslation = boolValue(scopeMap?.get("showTranslation"), true)
    // 直接读引擎歌词时间轴：作用域快照每 250ms 才推一次，底部歌词条再等一次轮询会明显慢半拍。
    val livePos = produceState(
        initialValue = env.bridge.lyricPositionMsProvider(),
        key1 = lyrics.trackId,
        key2 = lyrics.isPlaying,
    ) {
        while (true) {
            value = env.bridge.lyricPositionMsProvider()
            delay(if (lyrics.isPlaying) 40L else 200L)
        }
    }
    val liveDriven = lyrics.lines.isNotEmpty()
    val liveIndex by remember(lyrics.lines, liveDriven) {
        derivedStateOf { if (liveDriven) findLyricIndexAt(lyrics.lines, livePos.value) else -1 }
    }
    val liveIntroStep by remember(lyrics.lines, liveDriven) {
        derivedStateOf { if (liveDriven) introCountInStep(lyrics.lines, livePos.value) else null }
    }
    val introStep = if (liveDriven) liveIntroStep else (scopeMap?.get("introStep") as? Number)?.toInt()
    val scopeLineText = scopeMap?.get("currentText") as? String
    val fallbackLine = lyrics.lines.getOrNull(liveIndex.coerceAtLeast(0))
    val loading = boolValue(scopeMap?.get("loading"), lyrics.loading)
    val failed = boolValue(scopeMap?.get("failed"), lyrics.failed)
    val mainText = when {
        introStep != null -> ""
        liveDriven -> fallbackLine?.text.orEmpty()
        scopeLineText != null -> scopeLineText
        fallbackLine != null -> fallbackLine.text
        loading -> "正在加载…"
        failed -> "歌词加载失败"
        else -> "暂无歌词"
    }
    val rawTranslation = if (introStep == null && showTranslation) {
        when {
            !liveDriven -> (scopeMap?.get("translation") as? String) ?: fallbackLine?.translation.orEmpty()
            // 测试或宿主覆盖译文时，作用域里的当前句仍与实时句一致；换句瞬间快照尚未追上时以实时句为准，避免译文慢半拍。
            scopeLineText == fallbackLine?.text ->
                (scopeMap?.get("translation") as? String)?.takeIf { it.isNotBlank() }
                    ?: fallbackLine?.translation.orEmpty()
            else -> fallbackLine?.translation.orEmpty()
        }
    } else {
        ""
    }
    val translation = rawTranslation.takeIf { it.isNotBlank() }.orEmpty()
    val trackKey = scopeMap?.get("trackId") ?: lyrics.trackId
    val frame = when {
        introStep != null -> LyricStripFrame("count-in:$trackKey", introStep, "", "")
        else -> LyricStripFrame("line:$trackKey:$mainText:$translation", null, mainText, translation)
    }

    val fg = parseUiColor(
        evalBindingValue(node.prop("color"), env, UiRenderContext()),
        env.colorToken("colors.fg", Color(0xFF191919)),
    )
    val mu = env.colorToken("colors.mu", Color(0xFF6E6D68))

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        PaperGrainRefresh(
            target = frame,
            targetKey = frame.key,
            modifier = Modifier.fillMaxWidth(),
            durationMs = PaperLyricStripMorphMs,
            easing = PaperLyricStripEase,
            contentAlignment = Alignment.TopStart,
            grainScale = 1f,
            blur = true,
            picture = false,
        ) { item ->
            if (item.introStep != null) {
                Box(
                    modifier = Modifier.fillMaxWidth().height(62.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    PaperCountInDots(step = item.introStep, dot = 10.dp, color = fg)
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    PaperInkText(
                        text = item.main,
                        color = fg,
                        fontFamily = fontFamily,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        lineHeight = 19.6.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(horizontal = 26.dp),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (item.translation.isNotBlank()) {
                        PaperInkText(
                            text = item.translation,
                            color = mu,
                            fontFamily = fontFamily,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Normal,
                            lineHeight = 15.4.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 26.dp)
                                .paperLyricMarquee(),
                            maxLines = 1,
                            overflow = TextOverflow.Clip,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 参考 InkText 主题 A 的纸墨文字：字形用墨粉颗粒 brush 填充（低频浓淡 + 针孔），并加 1.2px、55% 不透明度的
 * 零偏移阴影作笔画边缘墨晕，避免纯平色字形显得过细过硬。
 */
@Composable
private fun PaperInkText(
    text: String,
    color: Color,
    fontFamily: FontFamily,
    fontSize: TextUnit,
    fontWeight: FontWeight,
    lineHeight: TextUnit,
    textAlign: TextAlign,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Ellipsis,
) {
    val brush = remember(color) { paperInkGlyphBrush(color) }
    BasicText(
        text = text,
        style = TextStyle(
            brush = brush,
            fontFamily = fontFamily,
            fontSize = fontSize,
            fontWeight = fontWeight,
            lineHeight = lineHeight,
            textAlign = textAlign,
            shadow = Shadow(color = color.copy(alpha = 0.55f), offset = Offset.Zero, blurRadius = 1.2f),
        ),
        modifier = modifier,
        maxLines = maxLines,
        overflow = overflow,
    )
}

/** 参考译文超宽时横向滚动并在右侧渐隐；快照测试环境不跑无限循环以免测试时钟无法空闲。 */
@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.paperLyricMarquee(): Modifier =
    if (Build.FINGERPRINT != "robolectric") this.basicMarquee() else this

@Composable
private fun PaperCountInDots(step: Int, dot: Dp, color: Color) {
    // 与参考 IntroDots 一致：7.7 倍直径宽、2 倍直径高的画布，三颗实心圆，未点亮为同色 22% 不透明度
    Canvas(Modifier.size(dot * 7.7f, dot * 2f)) {
        val d = dot.toPx()
        val gap = (size.width - 3f * d) / 2f
        for (i in 0 until 3) {
            val alpha = if (i <= step) 1f else 0.22f
            val cx = i * (d + gap) + d / 2f
            val cy = (size.height - d) / 2f + d / 2f
            drawCircle(color = color.copy(alpha = alpha), radius = d / 2f, center = Offset(cx, cy))
        }
    }
}
