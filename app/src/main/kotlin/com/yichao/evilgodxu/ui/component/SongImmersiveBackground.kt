package com.yichao.evilgodxu.ui.component

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.ColorUtils
import androidx.core.graphics.createBitmap
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.yichao.evilgodxu.LocalPlaybackState
import com.yichao.evilgodxu.data.music.metadata.CoverBackgroundColors
import com.yichao.evilgodxu.data.music.metadata.CoverColorCache
import com.yichao.evilgodxu.data.music.metadata.CoverSkipRegistry
import com.yichao.evilgodxu.data.music.metadata.extractCoverBackgroundColors
import com.yichao.evilgodxu.data.music.model.MusicTrack
import com.yichao.evilgodxu.data.music.playback.TrackSwitchKind
import com.yichao.evilgodxu.data.settings.backgroundFlowEnabledFlow
import com.yichao.evilgodxu.navigation.LocalScreenActive
import com.yichao.evilgodxu.theme.md_theme_dark_surface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

// 封面取样 64px，取色与代现算共用
internal const val COVER_BACKGROUND_SAMPLE_SIZE = 64

// 帧边长为视口 1/16，像素量约 1/256
private const val COVER_BACKGROUND_DOWNSAMPLE = 16

// 放大到长边 1.3 倍，叠画不露边
private const val COVER_BACKGROUND_OVERSCAN = 1.3f

// 叠画饱和度，灰封面也能出色
private const val COVER_BACKGROUND_SATURATION = 2.5f

// 小图模糊 11px：化开边界，保留明暗层次
private const val COVER_BACKGROUND_BLUR_RADIUS = 11

// 帧间隔上限 1s，超出视为停滞不计入相位
private const val FLOW_FRAME_MAX_GAP_MS = 1_000L

// 从未出过帧时的时刻哨兵，面板据此显示「—」而不是一个巨大的帧龄
internal const val NO_FRAME_UPTIME = 0L

// 压暗下限：保证前景文字与状态栏对比
private const val DIM_MIN_ALPHA = 0.15f

// 明度过 0.12 全额压暗，过 0.60 降至 0.4 倍
private const val DIM_LUMINANCE_DARK = 0.12f
private const val DIM_LUMINANCE_LIGHT = 0.60f

// 最亮底色压暗降至 0.4 倍，不低于下限
private const val DIM_LIGHT_SCALE = 0.4f

// 压暗顶端 0.24、中段 0.06、底端 0.40
private const val COVER_SCRIM_TOP_ALPHA = 0.24f
private const val COVER_SCRIM_BASE_ALPHA = 0.06f
private const val COVER_SCRIM_BOTTOM_ALPHA = 0.40f

// 主色垫底 0.14、中性黑 0.12，色相交给锚定
private const val WASH_PRIMARY_DARKEN = 0.55f
private const val WASH_PRIMARY_ALPHA = 0.14f
private const val WASH_SECONDARY_ALPHA = 0.12f

// 模糊后彩度回补 1.12，避免发灰；与叠画同为饱和度矩阵，乘进叠画省掉一趟回写
private const val FRAME_SATURATION_RESTORE = 1.12f

// 中段基底在视口 50% 处，向两端增强
private const val COVER_SCRIM_ZERO_FRACTION = 0.5f

// 每半段采样 12 次，平滑无折点
private const val COVER_SCRIM_SAMPLE_SEGMENTS = 12

// 压暗色标：两端按明度缩放，中段基底固定
private fun coverScrimStops(scale: Float): Array<Pair<Float, Color>> {
    val topAlpha = dimAlpha(COVER_SCRIM_TOP_ALPHA, scale)
    val bottomAlpha = dimAlpha(COVER_SCRIM_BOTTOM_ALPHA, scale)
    val baseAlpha = COVER_SCRIM_BASE_ALPHA
    return buildList {
        for (segment in 0 until COVER_SCRIM_SAMPLE_SEGMENTS) {
            val t = segment.toFloat() / COVER_SCRIM_SAMPLE_SEGMENTS
            add(
                COVER_SCRIM_ZERO_FRACTION * t to
                    Color.Black.copy(alpha = baseAlpha + (topAlpha - baseAlpha) * smoothFadeAlpha(t)),
            )
        }
        for (segment in 0..COVER_SCRIM_SAMPLE_SEGMENTS) {
            val t = segment.toFloat() / COVER_SCRIM_SAMPLE_SEGMENTS
            add(
                (COVER_SCRIM_ZERO_FRACTION + (1f - COVER_SCRIM_ZERO_FRACTION) * t) to
                    Color.Black.copy(
                        alpha = baseAlpha + (bottomAlpha - baseAlpha) * (1f - smoothFadeAlpha(t)),
                    ),
            )
        }
    }.toTypedArray()
}

/** 按压暗系数缩放强度，下限 DIM_MIN_ALPHA */
private fun dimAlpha(fullAlpha: Float, scale: Float): Float =
    (fullAlpha * scale).coerceAtLeast(DIM_MIN_ALPHA)

/** 底色越亮压暗系数越低，无底色时取 1 */
private fun dimScaleOf(color: Color?): Float {
    val luminance = color?.luminance() ?: return 1f
    val overLight = (luminance - DIM_LUMINANCE_DARK) / (DIM_LUMINANCE_LIGHT - DIM_LUMINANCE_DARK)
    return 1f - overLight.coerceIn(0f, 1f) * (1f - DIM_LIGHT_SCALE)
}

/** 帧尺寸：视口按固定比例缩小，至少 1px；渲染与监控同一口径 */
private fun flowFrameSize(viewport: IntSize) = IntSize(
    (viewport.width / COVER_BACKGROUND_DOWNSAMPLE).coerceAtLeast(1),
    (viewport.height / COVER_BACKGROUND_DOWNSAMPLE).coerceAtLeast(1),
)

/** 模糊半径受短边限制，保证盒式窗口不越界 */
private fun blurRadiusOf(frameSize: IntSize): Int = COVER_BACKGROUND_BLUR_RADIUS.coerceIn(
    minimumValue = 1,
    maximumValue = (minOf(frameSize.width, frameSize.height) / 2).coerceAtLeast(1),
)

// 切歌横移沿用 TRACK_SLIDE_MS，与换图同时落位

// 取色落地淡出 480ms，无方向
private const val COVER_BACKGROUND_FADE_MS = 480

// 三层周期互质且反向，叠画缓慢漂移不显循环
private val COVER_BACKGROUND_LAYERS = listOf(
    CoverBackgroundLayer(periodMs = 120_000L, clockwise = false, offsetX = 0f, offsetY = 0f, rotateAboutCenter = false),
    CoverBackgroundLayer(periodMs = 90_000L, clockwise = true, offsetX = -0.95f, offsetY = -0.7f, rotateAboutCenter = false),
    CoverBackgroundLayer(periodMs = 70_000L, clockwise = true, offsetX = -0.5f, offsetY = 0.7f, rotateAboutCenter = true),
)

private data class CoverBackgroundLayer(
    val periodMs: Long,
    val clockwise: Boolean,
    val offsetX: Float,
    val offsetY: Float,
    // 错位后再绕中心旋转，轨迹更像漂浮
    val rotateAboutCenter: Boolean,
)

// 整屏换色的过渡方式
private enum class BackgroundSwitch {
    // 同曲取色落地：原地淡出
    Fade,

    // 切歌横移：新旧色面同速平移，名称即新色入侧
    SlideFromLeft,
    SlideFromRight,
}

// 换色过渡：旧底色、方式与冻结帧
private data class BackgroundSwitchState(
    val base: BackgroundBase,
    val switch: BackgroundSwitch,
    // 切歌瞬间的帧，用于复现旧背景；空表示当时只有底色
    val frame: ImageBitmap?,
)

// 底色：取色未就绪时铺落盘单色，避免空白
private data class BackgroundBase(
    val colors: CoverBackgroundColors?,
    val solid: Color?,
) {
    // 压暗依据的色调：代表色或落盘单色
    val tone: Color?
        get() = colors?.representative ?: solid

    fun fill(): Brush = SolidColor(tone ?: md_theme_dark_surface)
}

// 歌曲沉浸背景：帧由封面叠画、模糊、色相锚定生成
// 流动开关只推相位，关闭时画面停在首帧
// 压暗随底色明度收敛，浅底更轻，由下限兜底
// 取色优先缓存与落盘，自行按曲目取用并回传
// 切歌横移、同曲取色淡出；回前台不补播过渡
@Composable
internal fun SongImmersiveBackground(
    track: MusicTrack?,
    modifier: Modifier = Modifier,
    // 换色方向；空表示浏览场景，交叠淡出
    switchKind: TrackSwitchKind? = null,
    onBackgroundColor: ((Color) -> Unit)? = null,
    onExtractedColors: ((CoverBackgroundColors) -> Unit)? = null,
) {
    val context = LocalContext.current
    val playbackState = LocalPlaybackState.current
    val audioUri = track?.audioUri
    val coverRevision = playbackState.coverRevision
    // 该曲上次落盘的代表色，取不到色时整幅铺它
    val restoredColor = playbackState.restoredBackgroundColorFor(track)
    // 预取取色，切歌首帧即可用
    val cachedColors = remember(audioUri, coverRevision) { audioUri?.let { CoverColorCache.get(it) } }
    // 与封面共用系统缩略图，重写后重新取色
    val thumbnailState = rememberThumbnailState(track, COVER_BACKGROUND_SAMPLE_SIZE)
    val thumbnail = thumbnailState.bitmap
    var extracted by remember(audioUri, coverRevision) { mutableStateOf(cachedColors) }
    // 取色未定论时沿用旧底色，避免闪黑
    var resolved by remember(audioUri, coverRevision) { mutableStateOf(cachedColors != null) }
    LaunchedEffect(audioUri, coverRevision, thumbnail, thumbnailState.pending) {
        // 优先缓存取色，其次用缩略图现算
        val cached = CoverColorCache.get(audioUri.orEmpty())
        val colors = cached ?: thumbnail?.asAndroidBitmap()?.let { extractCoverBackgroundColors(it) }
        // 封面取图未完成先不定论，沿用旧底色
        if (colors == null && thumbnailState.pending) return@LaunchedEffect
        extracted = colors
        resolved = true
        // 仅回传新算结果，缓存命中不重复落盘
        if (colors != null && cached == null) onExtractedColors?.invoke(colors)
    }
    val colors = extracted
    val background = colors?.representative ?: restoredColor ?: md_theme_dark_surface
    LaunchedEffect(background) { onBackgroundColor?.invoke(background) }

    // 帧提前渲染，静止与流动共用同一帧
    // 流动开关由设置页写入，只控制相位是否推进
    // Flow 须 remember：每次组合新建实例会让收集重建、开关反复回到初值，相位被钉在零点
    val flowPrefs = remember(context) { context.backgroundFlowEnabledFlow() }
    val flowEnabled by flowPrefs.collectAsStateWithLifecycle(initialValue = false)
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    // 当前帧只在绘制阶段读取：换帧只重绘，不触发重组
    val drawnFrame = remember { mutableStateOf<ImageBitmap?>(null) }
    // 已铺开帧所属曲目：同曲目内重启渲染循环时不回退到代现算帧
    var frameOwner by remember { mutableStateOf<String?>(null) }

    // 换色过渡：旧底色连同冻结帧整屏铺在上层
    // 目标为空表示取色未定论，画面沿用当前底色
    val targetBase = remember(colors, restoredColor, resolved) {
        if (!resolved) {
            null
        } else {
            BackgroundBase(colors = colors, solid = if (colors == null) restoredColor else null)
        }
    }
    val visibleSession = rememberVisibleSession()
    // 铺底色时的可见会话，用于识别后台换色
    var lastBaseSession by remember { mutableIntStateOf(visibleSession) }
    // 实际铺开的底色，与退场层同帧落定
    var base by remember { mutableStateOf(targetBase ?: BackgroundBase(colors = null, solid = restoredColor)) }
    // 底色是否已换成当前曲目
    val baseApplied = base == targetBase
    // 代现算备好的同曲目帧，与现算同源同相位
    val preparedFrame = remember(audioUri, coverRevision) { CoverFlowFrameStore.peek(audioUri, coverRevision) }
    // 各层共用的明度压暗系数
    val dimScale = remember(base) { dimScaleOf(base.tone) }
    // 当前底色是否沿用自上一曲，用于判定取色落地
    var baseInherited by remember { mutableStateOf(false) }
    var switching by remember { mutableStateOf<BackgroundSwitchState?>(null) }
    // 过渡进度：1 起点，0 落位
    val switchProgress = remember { Animatable(0f) }
    LaunchedEffect(targetBase, visibleSession) {
        val next = targetBase
        val previous = base
        val previousInherited = baseInherited
        // 重新可见时作废旧过渡，不补播
        val resumed = lastBaseSession != visibleSession
        if (resumed) switching = null
        lastBaseSession = visibleSession
        // 取色未定论：沿用当前底色
        if (next == null) {
            baseInherited = true
            return@LaunchedEffect
        }
        baseInherited = false
        if (previous == next) return@LaunchedEffect
        // 后台换色直接落位，不补横移
        if (resumed) {
            base = next
            return@LaunchedEffect
        }
        // 回落色或继承底色时淡出；有方向才横移
        val kind = switchKind
        val sweep = when {
            previousInherited || previous.colors == null -> BackgroundSwitch.Fade
            kind == null -> BackgroundSwitch.Fade
            kind == TrackSwitchKind.Previous -> BackgroundSwitch.SlideFromLeft
            kind == TrackSwitchKind.Next -> BackgroundSwitch.SlideFromRight
            else -> null
        }
        if (sweep == null) {
            switching = null
            base = next
            return@LaunchedEffect
        }
        // 先复位进度，再一次性立退场层并换底色
        switchProgress.snapTo(1f)
        // 冻结切歌瞬间的帧，复现旧画面
        switching = BackgroundSwitchState(base = previous, switch = sweep, frame = drawnFrame.value)
        // 与换底色同帧写入，不留破绽
        base = next
        switchProgress.animateTo(
            targetValue = 0f,
            animationSpec = tween(
                if (sweep == BackgroundSwitch.Fade) COVER_BACKGROUND_FADE_MS else TRACK_SLIDE_MS
            ),
        )
        switching = null
    }

    // 链路记账：逐帧结算，满一窗交监控
    val sampler = remember { FlowSampler() }
    // 上报权令牌：多条背景同时在场时，只有最上层那条说话，读数不会互相覆盖
    val monitorToken = remember { Any() }
    DisposableEffect(monitorToken) {
        FlowMonitor.claim(monitorToken)
        onDispose { FlowMonitor.release(monitorToken) }
    }
    // 流动时间轴：相位按帧累加，只在本曲可见且页面活跃时推进
    // 不取系统时间，避免回前台一次性跳变；随曲目重置，循环重建时接着走
    var phaseNanos by remember(audioUri) { mutableLongStateOf(0L) }
    // 循环启动次数只作读数，不进组合
    val loopStarts = remember { intArrayOf(0) }
    val screenActive = LocalScreenActive.current
    // 一条循环同时负责推进相位与出帧：谁快谁慢都落在同一个结算窗口里
    // 相位发布与渲染串成一条流水线，渲染超过一帧就自然掉到下一档刷新率，读数即事实
    LaunchedEffect(
        audioUri,
        track,
        thumbnail,
        viewportSize,
        base.tone,
        baseApplied,
        preparedFrame,
        flowEnabled,
        screenActive,
    ) {
        loopStarts[0]++
        val frameSize = flowFrameSize(viewportSize)
        fun publishMetrics(window: FlowWindow?, cover: CoverReadiness) {
            // 被盖住的层不上报，否则多层读数互踩，看起来就是停摆
            if (!FlowMonitor.isOwner(monitorToken)) return
            FlowMonitor.publish(
                FlowMetrics(
                    flowEnabled = flowEnabled,
                    pageActive = screenActive,
                    cover = cover,
                    viewport = viewportSize,
                    frameSize = frameSize,
                    tone = base.tone,
                    dimScale = dimScale,
                    anchorHueDeg = base.tone?.anchorHueOrNull(),
                    blurRadius = blurRadiusOf(frameSize),
                    window = window,
                    loopStarts = loopStarts[0],
                ),
            )
        }
        // 封面进度单独上报：无封面时不出帧，停摆原因须能自证
        val readiness = when {
            thumbnail != null -> CoverReadiness.Ready
            thumbnailState.pending -> CoverReadiness.Loading
            else -> CoverReadiness.Missing
        }
        // 无曲目或确认无封面时撤帧，只留底色
        if (track == null || CoverSkipRegistry.isSkipped(track)) {
            drawnFrame.value = null
            frameOwner = null
            FlowMonitor.markFrame(monitorToken, NO_FRAME_UPTIME)
            publishMetrics(null, CoverReadiness.Skipped)
            return@LaunchedEffect
        }
        // 底色未落位先不算帧
        if (!baseApplied) {
            FlowMonitor.markFrame(monitorToken, NO_FRAME_UPTIME)
            publishMetrics(null, readiness)
            return@LaunchedEffect
        }
        // 封面取图中保留旧帧，避免换帧窗口露底色
        val cover = thumbnail?.asAndroidBitmap()
        // 尺寸未定或页被压住都不出帧：停摆期间不占工作线程
        if (cover == null || viewportSize.width <= 0 || viewportSize.height <= 0 || !screenActive) {
            FlowMonitor.markFrame(monitorToken, NO_FRAME_UPTIME)
            publishMetrics(null, readiness)
            return@LaunchedEffect
        }
        // 换曲先用代现算帧垫底，现算首帧落地即替换
        if (frameOwner != audioUri) {
            preparedFrame?.let { drawnFrame.value = it }
            frameOwner = audioUri
        }
        // 缓冲只在本条循环内复用；重启时旧循环可能仍在收尾，故随循环重建
        val frameRenderer = CoverFlowFrameRenderer()
        suspend fun renderPhase(phase: Long) {
            val startedNanos = System.nanoTime()
            var renderNanos = 0L
            drawnFrame.value = withContext(Dispatchers.Default) {
                val renderStart = System.nanoTime()
                frameRenderer.render(cover, viewportSize, base.tone, phase / 1_000_000L)
                    .also { renderNanos = System.nanoTime() - renderStart }
            }
            val finishedUptimeMs = SystemClock.uptimeMillis()
            val window = sampler.recordFrame(
                renderNanos = renderNanos,
                pipelineNanos = System.nanoTime() - startedNanos,
                phaseMillis = phase / 1_000_000L,
                nowNanos = System.nanoTime(),
            )
            // 帧时刻逐帧更新，帧龄才不会滞后一个结算窗
            FlowMonitor.markFrame(monitorToken, finishedUptimeMs)
            // 满一个窗口才刷新面板，避免逐帧重组
            if (window != null) publishMetrics(window, readiness)
        }
        // 静止：相位归零，只留首帧，不再占用帧时钟
        if (!flowEnabled) {
            phaseNanos = 0L
            renderPhase(0L)
            FlowMonitor.markFrame(monitorToken, SystemClock.uptimeMillis())
            publishMetrics(null, readiness)
            return@LaunchedEffect
        }
        var previousNanos = 0L
        while (true) {
            val nowNanos = withFrameNanos { it }
            // 帧间隔上限，超出视为停摆不计入相位
            val deltaNanos = (nowNanos - previousNanos)
                .takeIf { previousNanos != 0L && it in 0..FLOW_FRAME_MAX_GAP_MS * 1_000_000L } ?: 0L
            previousNanos = nowNanos
            phaseNanos += deltaNanos
            renderPhase(phaseNanos)
        }
    }
    val transition = switching
    // 压暗色标按明度系数缓存
    val scrimStops = remember(dimScale) { coverScrimStops(dimScale) }
    // 色标按绘制尺寸铺满，与尺寸无关，随色标一起缓存
    val scrim = remember(scrimStops) { Brush.verticalGradient(colorStops = scrimStops) }
    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged {
                viewportSize = it
                // 代现算按同一尺寸渲染，构图一致
                CoverFlowFrameStore.setViewport(it)
            },
    ) {
        // 当前底色层：纯色打底，帧铺其上；横移时整层入场
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    // 进度越大离落位越远，方向与封面横移一致
                    translationX = when (transition?.switch) {
                        BackgroundSwitch.SlideFromLeft -> -size.width * switchProgress.value
                        BackgroundSwitch.SlideFromRight -> size.width * switchProgress.value
                        else -> 0f
                    }
                },
        ) {
            Box(modifier = Modifier.fillMaxSize().background(base.fill()))
            // 帧与压暗在绘制阶段取：换帧只重绘，不进重组
            Canvas(modifier = Modifier.fillMaxSize()) {
                val bitmap = drawnFrame.value
                if (bitmap == null) {
                    // 无帧时才铺这层均匀压暗
                    drawRect(Color.Black.copy(alpha = DIM_MIN_ALPHA))
                } else {
                    // 帧铺满，已含整体模糊
                    drawImage(
                        image = bitmap,
                        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                    )
                    // 帧压暗层：两端压住状态栏，按明度收敛
                    drawRect(scrim)
                }
            }
        }
        // 旧底色层：复现切歌瞬间画面，同速移出拼满整屏
        transition?.let { previous ->
            // 旧帧按旧底色明度压暗，复刻当时画面
            val previousDimScale = remember(previous) { dimScaleOf(previous.base.tone) }
            val previousScrimStops = remember(previousDimScale) { coverScrimStops(previousDimScale) }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        alpha = if (previous.switch == BackgroundSwitch.Fade) switchProgress.value else 1f
                        translationX = when (previous.switch) {
                            BackgroundSwitch.SlideFromLeft -> size.width * (1f - switchProgress.value)
                            BackgroundSwitch.SlideFromRight -> -size.width * (1f - switchProgress.value)
                            BackgroundSwitch.Fade -> 0f
                        }
                    },
            ) {
                Box(modifier = Modifier.fillMaxSize().background(previous.base.fill()))
                if (previous.frame == null) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.Black.copy(alpha = DIM_MIN_ALPHA)),
                    )
                }
                // 冻结帧连同压暗层一并复刻
                previous.frame?.let { bitmap ->
                    Image(
                        bitmap = bitmap,
                        contentDescription = null,
                        contentScale = ContentScale.FillBounds,
                        modifier = Modifier.fillMaxSize(),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Brush.verticalGradient(colorStops = previousScrimStops)),
                    )
                }
            }
        }
    }
}

/**
 * 流动帧的唯一口径：叠画三份封面、锚定色相、加蒙层并模糊
 * 像素与模糊缓冲跨帧复用，一次渲染只分配帧位图本身
 * 只在一条渲染循环内串行调用，不做并发保护
 */
internal class CoverFlowFrameRenderer {

    private var pixels = IntArray(0)
    private var rowSums = IntArray(0)
    private val matrix = Matrix()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        isFilterBitmap = true
        // 叠画饱和度与模糊后回补同为饱和度矩阵，乘积一次叠到位
        colorFilter = ColorMatrixColorFilter(
            ColorMatrix().apply { setSaturation(COVER_BACKGROUND_SATURATION * FRAME_SATURATION_RESTORE) },
        )
    }

    fun render(cover: Bitmap, viewport: IntSize, tone: Color?, timeMs: Long): ImageBitmap {
        val dimScale = dimScaleOf(tone)
        val frameSize = flowFrameSize(viewport)
        val width = frameSize.width
        val height = frameSize.height
        ensureCapacity(width * height)
        val frame = createBitmap(width, height)
        val canvas = Canvas(frame)
        val side = max(width, height) * COVER_BACKGROUND_OVERSCAN
        val scale = side / max(cover.width, cover.height)
        for (layer in COVER_BACKGROUND_LAYERS) {
            val rotation = (timeMs % layer.periodMs).toFloat() / layer.periodMs * 360f *
                if (layer.clockwise) 1f else -1f
            matrix.reset()
            matrix.setScale(scale, scale)
            matrix.postRotate(rotation, side / 2f, side / 2f)
            matrix.postTranslate(
                -(side - width) / 2f + width * layer.offsetX,
                -(side - height) / 2f + height * layer.offsetY,
            )
            if (layer.rotateAboutCenter) matrix.postRotate(rotation, width / 2f, height / 2f)
            canvas.drawBitmap(cover, matrix, paint)
        }
        // 模糊前锚定色相，决定整幅色系；蒙层会压低彩度，锚定必须在它之前
        tone?.anchorHueOrNull()?.let { anchorHue ->
            frame.getPixels(pixels, 0, width, 0, 0, width, height)
            if (anchorFrameHues(pixels, anchorHue)) {
                frame.setPixels(pixels, 0, width, 0, 0, width, height)
            }
        }
        // 两层蒙层按明度缩放，强度由下限兜底
        canvas.drawColor(
            lerp(tone ?: md_theme_dark_surface, Color.Black, WASH_PRIMARY_DARKEN * dimScale)
                .copy(alpha = dimAlpha(WASH_PRIMARY_ALPHA, dimScale))
                .toArgb(),
        )
        canvas.drawColor(
            Color.Black.copy(alpha = dimAlpha(WASH_SECONDARY_ALPHA, dimScale)).toArgb(),
        )
        blurInPlace(frame, width, height)
        return frame.asImageBitmap()
    }

    // 缓冲按帧尺寸一次分配，之后复用
    private fun ensureCapacity(size: Int) {
        if (pixels.size < size) pixels = IntArray(size)
        if (rowSums.size < size) rowSums = IntArray(size)
    }

    // 两趟盒式模糊，小图纯 CPU 即可；纵向结果直接写回原位图，省一块中间帧
    private fun blurInPlace(frame: Bitmap, width: Int, height: Int) {
        if (width <= 1 || height <= 1) return
        val r = blurRadiusOf(IntSize(width, height))
        val window = r * 2 + 1
        frame.getPixels(pixels, 0, width, 0, 0, width, height)

        // 横向
        for (y in 0 until height) {
            val row = y * width
            var a = 0
            var red = 0
            var green = 0
            var blue = 0
            for (k in -r..r) {
                val p = pixels[row + k.coerceIn(0, width - 1)]
                a += (p ushr 24) and 0xff
                red += (p ushr 16) and 0xff
                green += (p ushr 8) and 0xff
                blue += p and 0xff
            }
            for (x in 0 until width) {
                rowSums[row + x] = ((a / window) shl 24) or ((red / window) shl 16) or
                    ((green / window) shl 8) or (blue / window)
                val outgoing = pixels[row + (x - r).coerceIn(0, width - 1)]
                val incoming = pixels[row + (x + r + 1).coerceIn(0, width - 1)]
                a += ((incoming ushr 24) and 0xff) - ((outgoing ushr 24) and 0xff)
                red += ((incoming ushr 16) and 0xff) - ((outgoing ushr 16) and 0xff)
                green += ((incoming ushr 8) and 0xff) - ((outgoing ushr 8) and 0xff)
                blue += (incoming and 0xff) - (outgoing and 0xff)
            }
        }

        // 纵向：读 rowSums，覆写 pixels
        for (x in 0 until width) {
            var a = 0
            var red = 0
            var green = 0
            var blue = 0
            for (k in -r..r) {
                val p = rowSums[k.coerceIn(0, height - 1) * width + x]
                a += (p ushr 24) and 0xff
                red += (p ushr 16) and 0xff
                green += (p ushr 8) and 0xff
                blue += p and 0xff
            }
            for (y in 0 until height) {
                pixels[y * width + x] = ((a / window) shl 24) or ((red / window) shl 16) or
                    ((green / window) shl 8) or (blue / window)
                val outgoing = rowSums[(y - r).coerceIn(0, height - 1) * width + x]
                val incoming = rowSums[(y + r + 1).coerceIn(0, height - 1) * width + x]
                a += ((incoming ushr 24) and 0xff) - ((outgoing ushr 24) and 0xff)
                red += ((incoming ushr 16) and 0xff) - ((outgoing ushr 16) and 0xff)
                green += ((incoming ushr 8) and 0xff) - ((outgoing ushr 8) and 0xff)
                blue += (incoming and 0xff) - (outgoing and 0xff)
            }
        }

        frame.setPixels(pixels, 0, width, 0, 0, width, height)
    }
}

// 近灰主色不锚定，避免引入噪声色相
private fun Color.anchorHueOrNull(): Float? {
    val hsl = FloatArray(3)
    ColorUtils.colorToHSL(toArgb(), hsl)
    return hsl[0].takeIf { hsl[1] >= HUE_ANCHOR_MIN_SATURATION }
}

