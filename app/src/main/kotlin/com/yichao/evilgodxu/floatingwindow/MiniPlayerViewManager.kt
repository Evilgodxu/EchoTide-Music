package com.yichao.evilgodxu.floatingwindow

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.yichao.evilgodxu.App
import com.yichao.evilgodxu.ProvideAppDependencies
import com.yichao.evilgodxu.core.common.CrashLogManager
import com.yichao.evilgodxu.core.common.ignoreFailure
import com.yichao.evilgodxu.core.data.playback.state.MusicPlaybackState
import com.yichao.evilgodxu.core.data.settings.MiniPlayerLayoutConfig
import com.yichao.evilgodxu.floatingwindow.miniplayer.MINI_BUTTON_COUNT
import com.yichao.evilgodxu.floatingwindow.miniplayer.MINI_BUTTON_DP
import com.yichao.evilgodxu.floatingwindow.miniplayer.MINI_COVER_DP
import com.yichao.evilgodxu.floatingwindow.miniplayer.MINI_PADDING_H_DP
import com.yichao.evilgodxu.floatingwindow.miniplayer.MINI_PLAYLIST_ANIM_MS
import com.yichao.evilgodxu.floatingwindow.miniplayer.MINI_PLAYLIST_CONTENT_PADDING_V_DP
import com.yichao.evilgodxu.floatingwindow.miniplayer.MINI_PLAYLIST_ROW_HEIGHT_DP
import com.yichao.evilgodxu.floatingwindow.miniplayer.MINI_PLAYLIST_ROW_SPACING_DP
import com.yichao.evilgodxu.floatingwindow.miniplayer.MINI_PLAYLIST_VISIBLE_ROWS
import com.yichao.evilgodxu.floatingwindow.miniplayer.MiniPlayerOverlay
import kotlin.math.abs
import kotlin.math.roundToInt

class MiniPlayerViewManager(
    private val context: Context,
    private val playbackState: MusicPlaybackState,
    initialLayoutConfig: MiniPlayerLayoutConfig,
    private val onOpenApp: () -> Unit,
    private val onSwipedDismiss: () -> Unit,
    private val onPositionSettled: (xRatio: Float, yRatio: Float) -> Unit,
) {
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val displayManager = context.getSystemService(DisplayManager::class.java)
    private var composeView: View? = null
    private var isDismissing = false

    private val layoutConfigState = mutableStateOf(initialLayoutConfig.sanitized())
    private val playlistExpandedState = mutableStateOf(false)
    private val expansionUpState = mutableStateOf(false)
    private val extraHeightState = mutableIntStateOf(0)
    private val dockedEdgeState = mutableStateOf<HorizontalEdge?>(null)
    private val isDraggingState = mutableStateOf(false)
    // MotionEvent.rawX/rawY 是显示屏绝对坐标，不随悬浮窗自身位置改变
    private var rawPointerScreenX = Float.NaN
    private var rawPointerScreenY = Float.NaN

    private var safeArea = computeSafeArea()
    private var contentX = 0f
    private var contentY = 0f
    private var currentRatios = initialLayoutConfig.sanitized().let { it.xRatio to it.yRatio }
    private var lastPersistedRatios = currentRatios
    private val pendingLocalRatios = ArrayDeque<Pair<Float, Float>>()

    private var heightAnimator: ValueAnimator? = null
    private var positionAnimator: ValueAnimator? = null
    private var pendingPointerX = 0f
    private var pendingPointerY = 0f
    private var hasPendingPointer = false
    private var grabOffsetX = 0f
    private var grabOffsetY = 0f
    private var hasGrabAnchor = false
    private var dragFramePosted = false

    private val lifecycleOwner = object : LifecycleOwner {
        private val lifecycleRegistry = LifecycleRegistry(this)
        override val lifecycle: Lifecycle get() = lifecycleRegistry
        fun handleLifecycleEvent(event: Lifecycle.Event) = lifecycleRegistry.handleLifecycleEvent(event)
    }

    private val viewModelStoreOwner = object : ViewModelStoreOwner {
        private val store = ViewModelStore()
        override val viewModelStore: ViewModelStore get() = store
    }

    private val savedStateRegistryOwner = object : SavedStateRegistryOwner {
        private val controller = SavedStateRegistryController.create(this)
        override val savedStateRegistry: SavedStateRegistry get() = controller.savedStateRegistry
        override val lifecycle: Lifecycle get() = lifecycleOwner.lifecycle
        fun performAttach() = controller.performAttach()
        fun performRestore() = controller.performRestore(null)
    }

    private val reconcileRunnable = Runnable { reconcileSafeArea() }

    private val dragFrameRunnable = Runnable {
        dragFramePosted = false
        flushPendingDrag()
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit

        override fun onDisplayRemoved(displayId: Int) = Unit

        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY) scheduleSafeAreaReconcile()
        }
    }

    private fun app(): App = context.applicationContext as App

    init {
        val initial = positionForBar(initialLayoutConfig.xRatio, initialLayoutConfig.yRatio)
        contentX = initial.x.toFloat()
        contentY = initial.y.toFloat()
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        if (composeView != null) return

        safeArea = computeSafeArea()
        val initial = positionForBar(currentRatios.first, currentRatios.second)
        contentX = initial.x.toFloat()
        contentY = initial.y.toFloat()

        val barH = barHeightPx()
        val flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH

        val params = WindowManager.LayoutParams(
            barWidthPx(),
            barH,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            fitInsetsTypes = 0
            x = contentX.roundToInt()
            y = contentY.roundToInt()
            preferredRefreshRate = peakRefreshRate()
        }

        val contentView = ComposeView(context).apply {
            setContent {
                val dockedEdge = dockedEdgeState.value
                val playlistExpanded = playlistExpandedState.value
                ProvideAppDependencies(app().container) {
                    MiniPlayerOverlay(
                        settingsRepository = app().container.settingsRepository,
                        playbackState = playbackState,
                        barHeightPx = barHeightPx(),
                        contentWidthPx = if (dockedEdge != null) dockHandleWidthPx() else barWidthPx(),
                        playlistExpanded = playlistExpanded,
                        expansionUp = expansionUpState.value,
                        dockedEdge = dockedEdge,
                        isDragging = isDraggingState.value,
                        onTogglePlaylist = { togglePlaylist() },
                        onOpenApp = onOpenApp,
                        onDismissRequest = { temporaryDismiss() },
                        onDockToEdge = { dockToNearestEdge() },
                        onRestoreFromDock = { restoreFromDock() },
                        onDragStart = { beginDrag() },
                        onDragMove = { dragToRawPointer() },
                        onDragEnd = { endDrag() },
                    )
                }
            }
        }
        // 根容器只旁路读取显示屏原始触点坐标，事件仍原样交给 Compose 手势处理
        val view = object : FrameLayout(context) {
            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.pointerCount > 0) {
                    rawPointerScreenX = event.getRawX(0)
                    rawPointerScreenY = event.getRawY(0)
                }
                return super.dispatchTouchEvent(event)
            }
        }.apply {
            addView(
                contentView,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ),
            )
            translationY = (-barH).toFloat()
            // ACTION_OUTSIDE 与下层应用的触摸并行：这里只负责收起列表，不再拦截下层点击
            setOnTouchListener { _, event ->
                if (event.action == MotionEvent.ACTION_OUTSIDE && playlistExpandedState.value) {
                    togglePlaylist(forceExpand = false)
                    true
                } else {
                    false
                }
            }
            setOnApplyWindowInsetsListener { _, insets ->
                scheduleSafeAreaReconcile()
                insets
            }
        }

        savedStateRegistryOwner.performAttach()
        savedStateRegistryOwner.performRestore()
        view.setViewTreeLifecycleOwner(lifecycleOwner)
        view.setViewTreeViewModelStoreOwner(viewModelStoreOwner)
        view.setViewTreeSavedStateRegistryOwner(savedStateRegistryOwner)

        composeView = view
        try {
            windowManager.addView(view, params)
        } catch (e: SecurityException) {
            CrashLogManager.logException("MiniPlayerViewManager", "添加迷你播放器失败（缺少悬浮窗权限）", e)
            composeView = null
            return
        } catch (e: WindowManager.BadTokenException) {
            CrashLogManager.logException("MiniPlayerViewManager", "添加迷你播放器失败（窗口令牌失效）", e)
            composeView = null
            return
        }
        lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        displayManager?.registerDisplayListener(displayListener, null)
        view.postOnAnimation(reconcileRunnable)

        view.animate()
            .translationY(0f)
            .alpha(1f)
            .setDuration(260)
            .setInterpolator(DecelerateInterpolator())
            .start()
    }

    fun updateLayoutConfig(config: MiniPlayerLayoutConfig) {
        val clean = config.sanitized()
        layoutConfigState.value = clean

        val localEchoIndex = pendingLocalRatios.indexOfFirst { submitted ->
            abs(clean.xRatio - submitted.first) <= RATIO_EPSILON &&
                abs(clean.yRatio - submitted.second) <= RATIO_EPSILON
        }
        if (localEchoIndex >= 0) {
            repeat(localEchoIndex + 1) { pendingLocalRatios.removeFirst() }
            return
        }

        val positionChanged = abs(clean.xRatio - lastPersistedRatios.first) > RATIO_EPSILON ||
            abs(clean.yRatio - lastPersistedRatios.second) > RATIO_EPSILON
        if (positionChanged) {
            lastPersistedRatios = clean.xRatio to clean.yRatio
            currentRatios = clean.xRatio to clean.yRatio
            if (dockedEdgeState.value != null) {
                heightAnimator?.cancel()
                heightAnimator = null
                extraHeightState.intValue = 0
                playlistExpandedState.value = false
                dockedEdgeState.value = null
            }
            val target = positionForBar(clean.xRatio, clean.yRatio)
            animatePositionTo(target.x.toFloat(), target.y.toFloat(), persistOnEnd = false)
        }
    }

    private fun togglePlaylist(forceExpand: Boolean? = null) {
        if (composeView == null || dockedEdgeState.value != null || isDismissing) return
        val expand = forceExpand ?: !playlistExpandedState.value
        if (expand && playlistExpandedState.value && heightAnimator?.isRunning != true) return

        heightAnimator?.cancel()
        val targetExtra = if (expand) expandedExtraHeightPx() else 0
        if (expand) {
            expansionUpState.value = MiniPlayerPositionSolver.expansionDirection(
                barY = contentY.roundToInt(),
                barHeight = barHeightPx(),
                expandedHeight = barHeightPx() + targetExtra,
                area = safeArea,
            ) == ExpansionDirection.UP
            playlistExpandedState.value = true
        }

        val animator = ValueAnimator.ofInt(extraHeightState.intValue, targetExtra).apply {
            duration = MINI_PLAYLIST_ANIM_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { animation ->
                extraHeightState.intValue = animation.animatedValue as Int
                applyWindowFrame()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (heightAnimator !== animation) return
                    heightAnimator = null
                    if (!cancelled && !expand) {
                        extraHeightState.intValue = 0
                        playlistExpandedState.value = false
                        applyWindowFrame()
                    }
                }
            })
        }
        heightAnimator = animator
        animator.start()
    }

    private fun collapsePlaylistImmediately() {
        heightAnimator?.cancel()
        heightAnimator = null
        extraHeightState.intValue = 0
        playlistExpandedState.value = false
        applyWindowFrame()
    }

    private fun beginDrag() {
        if (isDismissing) return
        positionAnimator?.cancel()
        positionAnimator = null
        if (playlistExpandedState.value || extraHeightState.intValue != 0) {
            collapsePlaylistImmediately()
        }
        hasGrabAnchor = false
        hasPendingPointer = false
        isDraggingState.value = true
    }

    private fun dragToRawPointer() {
        if (!isDraggingState.value) return
        if (!rawPointerScreenX.isFinite() || !rawPointerScreenY.isFinite()) return
        // 抓取偏移只在首个移动样本建立一次，触点与窗口解耦
        if (!hasGrabAnchor) {
            grabOffsetX = contentX - rawPointerScreenX
            grabOffsetY = contentY - rawPointerScreenY
            hasGrabAnchor = true
        }
        pendingPointerX = rawPointerScreenX
        pendingPointerY = rawPointerScreenY
        hasPendingPointer = true
        val view = composeView ?: return
        if (!dragFramePosted) {
            dragFramePosted = true
            view.postOnAnimation(dragFrameRunnable)
        }
    }

    private fun flushPendingDrag() {
        val view = composeView
        view?.removeCallbacks(dragFrameRunnable)
        dragFramePosted = false
        if (!hasPendingPointer) return
        val pointerX = pendingPointerX
        val pointerY = pendingPointerY
        hasPendingPointer = false

        val docked = dockedEdgeState.value != null
        val width = if (docked) dockHandleWidthPx() else barWidthPx()
        val target = MiniPlayerPositionSolver.positionForPointer(
            pointerScreenX = pointerX,
            pointerScreenY = pointerY,
            grabOffsetX = grabOffsetX,
            grabOffsetY = grabOffsetY,
            windowWidth = width,
            windowHeight = barHeightPx(),
            area = safeArea,
        )
        // 收纳圆钮同样允许脱离原边缘横向移动
        contentX = target.x.toFloat()
        contentY = target.y.toFloat()
        currentRatios = MiniPlayerPositionSolver.ratiosForPosition(
            contentX, contentY, width, barHeightPx(), safeArea,
        )
        applyWindowFrame()
    }

    private fun endDrag() {
        if (!isDraggingState.value) return
        finishDrag()
    }

    private fun finishDrag() {
        composeView?.removeCallbacks(dragFrameRunnable)
        flushPendingDrag()
        isDraggingState.value = false

        if (dockedEdgeState.value != null) {
            val dockTarget = MiniPlayerPositionSolver.dockEdgeSnapPosition(
                x = contentX,
                y = contentY,
                windowWidth = dockHandleWidthPx(),
                windowHeight = barHeightPx(),
                area = safeArea,
            )
            animatePositionTo(
                targetX = dockTarget.position.x.toFloat(),
                targetY = dockTarget.position.y.toFloat(),
                persistOnEnd = true,
                settledDockEdge = dockTarget.edge,
            )
            return
        }

        val target = MiniPlayerPositionSolver.snapPosition(
            x = contentX,
            y = contentY,
            windowWidth = barWidthPx(),
            windowHeight = barHeightPx(),
            area = safeArea,
            snapDistancePx = dpToPx(EDGE_SNAP_DISTANCE_DP),
            defaultPosition = positionForBar(
                MiniPlayerLayoutConfig.DEFAULT_X_RATIO,
                MiniPlayerLayoutConfig.DEFAULT_Y_RATIO,
            ),
        )
        animatePositionTo(target.x.toFloat(), target.y.toFloat(), persistOnEnd = true)
    }

    private fun animatePositionTo(
        targetX: Float,
        targetY: Float,
        persistOnEnd: Boolean,
        settledDockEdge: HorizontalEdge? = null,
    ) {
        positionAnimator?.cancel()
        val startX = contentX
        val startY = contentY
        if (abs(startX - targetX) < 0.5f && abs(startY - targetY) < 0.5f) {
            contentX = targetX
            contentY = targetY
            currentRatios = currentContentRatios()
            if (settledDockEdge != null) dockedEdgeState.value = settledDockEdge
            applyWindowFrame()
            if (persistOnEnd) persistBarPosition()
            return
        }
        val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = POSITION_SETTLE_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { animation ->
                val fraction = animation.animatedValue as Float
                contentX = startX + (targetX - startX) * fraction
                contentY = startY + (targetY - startY) * fraction
                currentRatios = currentContentRatios()
                applyWindowFrame()
            }
            addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationCancel(animation: Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    if (positionAnimator !== animation) return
                    positionAnimator = null
                    if (!cancelled) {
                        if (settledDockEdge != null) dockedEdgeState.value = settledDockEdge
                        applyWindowFrame()
                        if (persistOnEnd) persistBarPosition()
                    }
                }
            })
        }
        positionAnimator = animator
        animator.start()
    }

    private fun persistBarPosition() {
        val barW = barWidthPx()
        val barX = when (dockedEdgeState.value) {
            HorizontalEdge.LEFT -> safeArea.left.toFloat()
            HorizontalEdge.RIGHT -> (safeArea.right - barW).toFloat()
            null -> contentX
        }
        val ratios = MiniPlayerPositionSolver.ratiosForPosition(
            barX, contentY, barW, barHeightPx(), safeArea,
        )
        currentRatios = ratios
        val changed = abs(ratios.first - lastPersistedRatios.first) > RATIO_EPSILON ||
            abs(ratios.second - lastPersistedRatios.second) > RATIO_EPSILON
        lastPersistedRatios = ratios
        if (changed) {
            if (pendingLocalRatios.size >= MAX_PENDING_LOCAL_POSITIONS) pendingLocalRatios.removeFirst()
            pendingLocalRatios.addLast(ratios)
            onPositionSettled(ratios.first, ratios.second)
        }
    }

    private fun currentContentRatios(): Pair<Float, Float> {
        val width = if (dockedEdgeState.value != null) dockHandleWidthPx() else barWidthPx()
        return MiniPlayerPositionSolver.ratiosForPosition(
            contentX, contentY, width, barHeightPx(), safeArea,
        )
    }

    private fun dockToNearestEdge() {
        if (dockedEdgeState.value != null || isDismissing) return
        positionAnimator?.cancel()
        positionAnimator = null
        collapsePlaylistImmediately()
        val edge = MiniPlayerPositionSolver.nearestHorizontalEdge(contentX, barWidthPx(), safeArea)
        val handleW = dockHandleWidthPx()
        dockedEdgeState.value = edge
        contentX = if (edge == HorizontalEdge.LEFT) {
            safeArea.left.toFloat()
        } else {
            (safeArea.right - handleW).toFloat()
        }
        contentY = MiniPlayerPositionSolver.clampedPosition(
            contentX, contentY, handleW, barHeightPx(), safeArea,
        ).y.toFloat()
        applyWindowFrame()
        persistBarPosition()
        composeView?.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun restoreFromDock() {
        if (dockedEdgeState.value == null) return
        positionAnimator?.cancel()
        positionAnimator = null
        dockedEdgeState.value = null
        val position = positionForBar(currentRatios.first, currentRatios.second)
        contentX = position.x.toFloat()
        contentY = position.y.toFloat()
        applyWindowFrame()
    }

    private fun positionForBar(xRatio: Float, yRatio: Float): WindowPoint =
        MiniPlayerPositionSolver.positionForRatios(
            xRatio, yRatio, barWidthPx(), barHeightPx(), safeArea,
        )

    private fun scheduleSafeAreaReconcile() {
        val view = composeView ?: return
        view.removeCallbacks(reconcileRunnable)
        view.postOnAnimation(reconcileRunnable)
    }

    private fun reconcileSafeArea() {
        if (isDismissing) return
        val newArea = computeSafeArea()
        if (newArea == safeArea) return
        if (positionAnimator?.isRunning == true) {
            positionAnimator?.cancel()
            positionAnimator = null
            persistBarPosition()
        }
        safeArea = newArea
        // 拖动中只更新安全边界，不按旧比例重算位置，避免打断触点连续性
        if (isDraggingState.value) {
            applyWindowFrame()
            return
        }
        val position = positionForBar(currentRatios.first, currentRatios.second)
        contentY = position.y.toFloat()
        val edge = dockedEdgeState.value
        contentX = when (edge) {
            HorizontalEdge.LEFT -> newArea.left.toFloat()
            HorizontalEdge.RIGHT -> (newArea.right - dockHandleWidthPx()).toFloat()
            null -> position.x.toFloat()
        }
        applyWindowFrame()
    }

    private fun applyWindowFrame() {
        val view = composeView ?: return
        val params = view.layoutParams as? WindowManager.LayoutParams ?: return
        val docked = dockedEdgeState.value
        val targetWidth = if (docked != null) dockHandleWidthPx() else barWidthPx()
        val extraHeight = if (docked != null) 0 else extraHeightState.intValue
        val targetHeight = barHeightPx() + extraHeight
        // 圆钮拖动和向边缘收敛期间都使用实时 contentX，由调用方决定目标横向位置
        val targetX = contentX
        val targetY = contentY - if (docked == null && expansionUpState.value) extraHeight else 0
        val targetXInt = targetX.roundToInt()
        val targetYInt = targetY.roundToInt()
        if (params.width == targetWidth && params.height == targetHeight &&
            params.x == targetXInt && params.y == targetYInt
        ) {
            return
        }
        params.width = targetWidth
        params.height = targetHeight
        params.x = targetXInt
        params.y = targetYInt
        ignoreFailure { windowManager.updateViewLayout(view, params) }
    }

    private fun computeSafeArea(): SafeDisplayArea {
        val metrics = windowManager.currentWindowMetrics
        val bounds = metrics.bounds
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.statusBars() or
                WindowInsets.Type.navigationBars() or
                WindowInsets.Type.displayCutout(),
        )
        val margin = dpToPx(SAFE_AREA_MARGIN_DP)
        return SafeDisplayArea(
            left = bounds.left + insets.left + margin,
            top = bounds.top + insets.top + margin,
            right = bounds.right - insets.right - margin,
            bottom = bounds.bottom - insets.bottom - margin,
        )
    }

    private fun expandedExtraHeightPx(): Int = dpToPx(
        MINI_PLAYLIST_VISIBLE_ROWS * MINI_PLAYLIST_ROW_HEIGHT_DP +
            (MINI_PLAYLIST_VISIBLE_ROWS - 1) * MINI_PLAYLIST_ROW_SPACING_DP +
            MINI_PLAYLIST_CONTENT_PADDING_V_DP * 2,
    )

    private fun barHeightPx(): Int = dpToPx(BAR_HEIGHT_DP)

    // 紧凑条宽高沿用既有公式，不随交互模式改变
    private fun barWidthPx(): Int =
        dpToPx(MINI_PADDING_H_DP * 2 + MINI_COVER_DP + MINI_BUTTON_COUNT * MINI_BUTTON_DP)

    private fun dockHandleWidthPx(): Int = barHeightPx()

    private fun peakRefreshRate(): Float {
        val display = displayManager?.getDisplay(Display.DEFAULT_DISPLAY) ?: return 0f
        return display.supportedModes.maxOfOrNull { it.refreshRate } ?: 0f
    }

    private fun dpToPx(value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()

    private fun temporaryDismiss() {
        dismiss(notifySwiped = true)
    }

    fun dismiss(notifySwiped: Boolean = false) {
        val view = composeView ?: return
        if (isDismissing) return
        isDismissing = true
        if (notifySwiped) onSwipedDismiss()
        heightAnimator?.cancel()
        heightAnimator = null
        positionAnimator?.cancel()
        positionAnimator = null
        view.removeCallbacks(reconcileRunnable)
        view.removeCallbacks(dragFrameRunnable)
        displayManager?.unregisterDisplayListener(displayListener)

        lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        view.animate()
            .translationY((-view.height).toFloat())
            .alpha(0f)
            .setDuration(240)
            .setInterpolator(AccelerateInterpolator())
            .withEndAction {
                lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
                lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
                try {
                    if (view.windowToken != null) windowManager.removeView(view)
                } catch (e: Exception) {
                    CrashLogManager.logException("MiniPlayerViewManager", "移除迷你播放器失败", e)
                }
                composeView = null
                isDismissing = false
            }
            .start()
    }

    companion object {
        // 紧凑容纳两行文本与最小触控热区
        private const val BAR_HEIGHT_DP = 32
        private const val SAFE_AREA_MARGIN_DP = 4
        private const val EDGE_SNAP_DISTANCE_DP = 28
        private const val POSITION_SETTLE_MS = 220L
        private const val RATIO_EPSILON = 0.0005f
        private const val MAX_PENDING_LOCAL_POSITIONS = 32
    }
}
