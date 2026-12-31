// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.surface.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import io.sunaro.app.R
import io.sunaro.app.core.desk.DeskLaunchContract
import io.sunaro.app.core.surface.IslandActivityKind
import io.sunaro.app.core.surface.LiveIslandSnapshot
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class OrbIcon { VIDEO, VOICE, NIM, MORNING, COMFORT }

data class OrbAction(val id: String, val label: String, val iconType: OrbIcon)

/** Local-only system overlay. It paints safe activity state and fixed launch actions only. */
class FloatingOrbController(
    context: Context,
    private val onOpenTarget: (String) -> Unit,
    private val onToggleComfort: () -> Unit,
    private val onDismissedByUser: () -> Unit
) {
    private val appContext = context.applicationContext
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = appContext.resources.displayMetrics.density.coerceAtLeast(1f)
    private val orbSize = 54f * density
    private val edgeMargin = 12f * density
    private val menuItemSize = 112f * density
    private val touchSlop = ViewConfiguration.get(appContext).scaledTouchSlop.toFloat()
    private val doubleTapTimeout = ViewConfiguration.getDoubleTapTimeout().toLong()
    private val actions = listOf(
        OrbAction(DeskLaunchContract.TARGET_VIDEO_CALL, appContext.getString(R.string.floating_orb_action_video), OrbIcon.VIDEO),
        OrbAction(DeskLaunchContract.TARGET_VOICE_LIVE, appContext.getString(R.string.floating_orb_action_voice), OrbIcon.VOICE),
        OrbAction(DeskLaunchContract.TARGET_LETTERS, appContext.getString(R.string.floating_orb_action_nim), OrbIcon.NIM),
        OrbAction(DeskLaunchContract.TARGET_MORNING, appContext.getString(R.string.floating_orb_action_morning), OrbIcon.MORNING),
        OrbAction(COMFORT_ACTION, appContext.getString(R.string.floating_orb_action_comfort), OrbIcon.COMFORT)
    )

    private var released = false
    private var edge = OrbEdge.RIGHT
    private var orbX = 0f
    private var orbY = 0f
    private var idleOpacity = 0.72f
    private var accentArgb = 0xFFFFB547.toInt()
    private var isDark = true
    private var island = LiveIslandSnapshot()
    private var viewport = OrbViewport(0f, 0f)
    private var orbView: FloatingOrbView? = null
    private var orbParams: WindowManager.LayoutParams? = null
    private var dismissView: OrbDismissTargetView? = null
    private var dismissParams: WindowManager.LayoutParams? = null
    private var menuView: OrbRadialMenuView? = null
    private var menuParams: WindowManager.LayoutParams? = null
    private var positionAnimator: ValueAnimator? = null
    private var idleRunnable: Runnable? = null

    fun sync(
        enabled: Boolean,
        edgeSnap: Boolean,
        idleOpacity: Float,
        accentArgb: Int,
        isDark: Boolean,
        comfortActive: Boolean,
        island: LiveIslandSnapshot
    ) {
        if (released) return
        mainHandler.post {
            if (released) return@post
            val canShow = enabled && Settings.canDrawOverlays(appContext)
            if (!canShow) {
                detachAllOnMain()
                return@post
            }
            edgeSnapEnabled = edgeSnap
            this.idleOpacity = safeOpacity(idleOpacity)
            this.accentArgb = accentArgb
            this.isDark = isDark
            this.island = island
            viewport = displayViewport()
            if (orbView == null) {
                val initial = FloatingOrbGeometry.snapToEdge(
                    viewport.width - orbSize - edgeMargin, viewport.height * 0.48f,
                    0f, orbSize, viewport, edgeMargin
                )
                edge = initial.edge
                orbX = initial.x
                orbY = initial.y
                addOrbOnMain()
                scheduleIdleTuck()
            } else {
                val safe = FloatingOrbGeometry.clampPosition(orbX, orbY, orbSize, viewport, edgeMargin)
                orbX = safe.x
                orbY = safe.y
                updateOrbLayoutOnMain()
                orbView?.invalidate()
                menuView?.invalidate()
            }
            @Suppress("UNUSED_VARIABLE") val ignoredComfortActive = comfortActive
        }
    }

    fun release() {
        released = true
        mainHandler.post { detachAllOnMain() }
    }

    private fun addOrbOnMain() {
        if (orbView != null) return
        val view = FloatingOrbView(appContext)
        val params = orbLayoutParams().apply {
            x = orbX.roundToInt()
            y = orbY.roundToInt()
        }
        val added = runCatching {
            windowManager.addView(view, params)
            true
        }.getOrDefault(false)
        if (added) {
            orbView = view
            orbParams = params
        }
    }

    private fun addDismissOnMain() {
        if (dismissView != null) return
        val view = OrbDismissTargetView(appContext)
        val params = fullScreenParams(touchable = false)
        val added = runCatching {
            windowManager.addView(view, params)
            true
        }.getOrDefault(false)
        if (added) {
            dismissView = view
            dismissParams = params
        }
    }

    private fun openMenuOnMain() {
        cancelIdleTuck()
        val existing = menuView
        if (existing != null) {
            closeMenuOnMain()
            return
        }
        orbView?.visibility = View.INVISIBLE
        val view = OrbRadialMenuView(appContext)
        val params = fullScreenParams(touchable = true)
        val added = runCatching {
            windowManager.addView(view, params)
            true
        }.getOrDefault(false)
        if (added) {
            menuView = view
            menuParams = params
        } else {
            orbView?.visibility = View.VISIBLE
        }
    }

    private fun closeMenuOnMain() {
        val view = menuView ?: return
        menuView = null
        menuParams = null
        runCatching { windowManager.removeViewImmediate(view) }
        orbView?.visibility = View.VISIBLE
        scheduleIdleTuck()
    }

    private fun showDismissOnMain() {
        addDismissOnMain()
        dismissView?.invalidate()
    }

    private fun hideDismissOnMain() {
        val view = dismissView ?: return
        dismissView = null
        dismissParams = null
        runCatching { windowManager.removeViewImmediate(view) }
    }

    private fun dismissByUserOnMain() {
        cancelIdleTuck()
        closeMenuOnMain()
        hideDismissOnMain()
        detachOrbOnMain()
        onDismissedByUser()
    }

    private fun detachAllOnMain() {
        cancelIdleTuck()
        positionAnimator?.cancel()
        positionAnimator = null
        closeMenuOnMain()
        hideDismissOnMain()
        detachOrbOnMain()
    }

    private fun detachOrbOnMain() {
        val view = orbView ?: return
        orbView = null
        orbParams = null
        runCatching { windowManager.removeViewImmediate(view) }
    }

    private fun updateOrbLayoutOnMain() {
        val view = orbView ?: return
        val params = orbParams ?: return
        params.x = orbX.roundToInt()
        params.y = orbY.roundToInt()
        mainHandler.post {
            if (released || orbView !== view) return@post
            runCatching { windowManager.updateViewLayout(view, params) }
        }
    }

    private fun setOrbAlphaOnMain(alpha: Float) {
        val view = orbView ?: return
        val params = orbParams ?: return
        params.alpha = alpha.coerceIn(0.15f, 1f)
        mainHandler.post {
            if (released || orbView !== view) return@post
            runCatching { windowManager.updateViewLayout(view, params) }
        }
    }

    private fun animateOrbTo(targetX: Float, targetY: Float, targetAlpha: Float, then: (() -> Unit)? = null) {
        positionAnimator?.cancel()
        val startX = orbX
        val startY = orbY
        val startAlpha = orbParams?.alpha ?: 1f
        if (!ValueAnimator.areAnimatorsEnabled()) {
            orbX = targetX
            orbY = targetY
            updateOrbLayoutOnMain()
            setOrbAlphaOnMain(targetAlpha)
            then?.invoke()
            return
        }
        positionAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 280L
            interpolator = OvershootInterpolator(0.8f)
            addUpdateListener {
                val t = it.animatedValue as Float
                orbX = startX + (targetX - startX) * t
                orbY = startY + (targetY - startY) * t
                updateOrbLayoutOnMain()
                setOrbAlphaOnMain(startAlpha + (targetAlpha - startAlpha) * t)
            }
            addListener(endListener { positionAnimator = null; then?.invoke() })
            start()
        }
    }

    private fun settleFromDrag(velocityX: Float, edgeSnap: Boolean) {
        hideDismissOnMain()
        if (edgeSnap) {
            val snapped = FloatingOrbGeometry.snapToEdge(orbX, orbY, velocityX, orbSize, viewport, edgeMargin)
            edge = snapped.edge
            animateOrbTo(snapped.x, snapped.y, 1f) { scheduleIdleTuck() }
        } else {
            val safe = FloatingOrbGeometry.clampPosition(orbX, orbY, orbSize, viewport, edgeMargin)
            orbX = safe.x
            orbY = safe.y
            edge = if (orbX + orbSize / 2f <= viewport.width / 2f) OrbEdge.LEFT else OrbEdge.RIGHT
            updateOrbLayoutOnMain()
            setOrbAlphaOnMain(1f)
            scheduleIdleTuck()
        }
    }

    private fun tuckOnMain() {
        if (menuView != null || dismissView != null || orbView == null) return
        edge = if (orbX + orbSize / 2f <= viewport.width / 2f) OrbEdge.LEFT else OrbEdge.RIGHT
        val target = orbX + FloatingOrbGeometry.idleTuckOffsetX(edge, orbSize)
        animateOrbTo(target, orbY, idleOpacity)
    }

    private fun scheduleIdleTuck() {
        cancelIdleTuck()
        idleRunnable = Runnable { tuckOnMain() }.also { mainHandler.postDelayed(it, IDLE_TUCK_DELAY_MS) }
    }

    private fun cancelIdleTuck() {
        idleRunnable?.let(mainHandler::removeCallbacks)
        idleRunnable = null
    }

    private fun restoreFromTuckOnMain() {
        cancelIdleTuck()
        val offset = FloatingOrbGeometry.idleTuckOffsetX(edge, orbSize)
        val restoredX = if (edge == OrbEdge.LEFT) orbX - offset else orbX - offset
        val safe = FloatingOrbGeometry.clampPosition(restoredX, orbY, orbSize, viewport, edgeMargin)
        orbX = safe.x
        orbY = safe.y
        updateOrbLayoutOnMain()
        setOrbAlphaOnMain(1f)
    }

    private fun handleOrbSingleTap() = mainHandler.post { if (!released) openMenuOnMain() }

    private fun handleOrbDoubleTap() = mainHandler.post {
        if (!released) {
            closeMenuOnMain()
            onOpenTarget(DeskLaunchContract.TARGET_VIDEO_CALL)
        }
    }

    private fun handleOrbLongPress() = mainHandler.post {
        if (!released) {
            closeMenuOnMain()
            onOpenTarget(DeskLaunchContract.TARGET_NIM_CALL)
        }
    }

    private fun handleMenuAction(action: OrbAction) {
        closeMenuOnMain()
        if (action.id == COMFORT_ACTION) onToggleComfort() else onOpenTarget(action.id)
    }

    @Suppress("DiscouragedApi")
    private fun displayViewport(): OrbViewport {
        val metrics = appContext.resources.displayMetrics
        fun dimension(name: String): Float {
            val id = appContext.resources.getIdentifier(name, "dimen", "android")
            return if (id == 0) 0f else appContext.resources.getDimensionPixelSize(id).toFloat().coerceAtLeast(0f)
        }
        return OrbViewport(
            width = metrics.widthPixels.toFloat().coerceAtLeast(0f),
            height = metrics.heightPixels.toFloat().coerceAtLeast(0f),
            topInset = dimension("status_bar_height"),
            bottomInset = dimension("navigation_bar_height")
        )
    }

    private fun orbLayoutParams() = WindowManager.LayoutParams(
        orbSize.roundToInt(), orbSize.roundToInt(), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.START; alpha = 1f }

    private fun fullScreenParams(touchable: Boolean) = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        if (!touchable) flags = flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
    }

    private fun safeOpacity(value: Float): Float =
        if (value.isFinite()) value.coerceIn(0.35f, 1f) else 0.72f

    private fun dp(value: Float): Float = value * density

    private inner class FloatingOrbView(context: Context) : View(context) {
        private val tracker = android.view.VelocityTracker.obtain()
        private var downRawX = 0f
        private var downRawY = 0f
        private var dragging = false
        private var longPressTriggered = false
        private var lastTapAt = 0L
        private var singleTap: Runnable? = null
        private val longPress = Runnable {
            if (!dragging) {
                longPressTriggered = true
                performClick()
                handleOrbLongPress()
            }
        }

        init {
            isClickable = true
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = appContext.getString(R.string.floating_orb_content_description)
            setLayerType(LAYER_TYPE_HARDWARE, null)
        }

        override fun onDraw(canvas: Canvas) {
            drawOrbVisual(canvas, 0f, 0f, width.toFloat(), if (dragging) 1.08f else 1f)
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    restoreFromTuckOnMain()
                    tracker.clear()
                    tracker.addMovement(event)
                    downRawX = event.rawX
                    downRawY = event.rawY
                    dragging = false
                    longPressTriggered = false
                    singleTap?.let(mainHandler::removeCallbacks)
                    singleTap = null
                    if (lastTapAt > 0L && SystemClock.uptimeMillis() - lastTapAt > doubleTapTimeout) lastTapAt = 0L
                    mainHandler.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    tracker.addMovement(event)
                    val moved = abs(event.rawX - downRawX) > touchSlop || abs(event.rawY - downRawY) > touchSlop
                    if (moved && !dragging) {
                        dragging = true
                        mainHandler.removeCallbacks(longPress)
                        showDismissOnMain()
                        scaleX = 1.08f
                        scaleY = 1.08f
                        invalidate()
                    }
                    if (dragging) {
                        val next = FloatingOrbGeometry.clampPosition(
                            orbX + event.rawX - downRawX,
                            orbY + event.rawY - downRawY,
                            orbSize, viewport, edgeMargin
                        )
                        downRawX = event.rawX
                        downRawY = event.rawY
                        orbX = next.x
                        orbY = next.y
                        updateOrbLayoutOnMain()
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    tracker.addMovement(event)
                    mainHandler.removeCallbacks(longPress)
                    val wasDragging = dragging
                    dragging = false
                    scaleX = 1f
                    scaleY = 1f
                    invalidate()
                    if (wasDragging) {
                        tracker.computeCurrentVelocity(1000)
                        val orbCenter = OrbPoint(orbX + orbSize / 2f, orbY + orbSize / 2f)
                        if (FloatingOrbGeometry.isInDismissZone(orbCenter, dismissCenter(), dp(78f))) {
                            dismissByUserOnMain()
                        } else {
                            settleFromDrag(tracker.xVelocity, latestEdgeSnap)
                        }
                    } else if (!longPressTriggered) {
                        val now = SystemClock.uptimeMillis()
                        if (lastTapAt > 0L && now - lastTapAt <= doubleTapTimeout) {
                            lastTapAt = 0L
                            singleTap?.let(mainHandler::removeCallbacks)
                            singleTap = null
                            performClick()
                            handleOrbDoubleTap()
                        } else {
                            lastTapAt = now
                            val task = Runnable {
                                singleTap = null
                                lastTapAt = 0L
                                performClick()
                                handleOrbSingleTap()
                            }
                            singleTap = task
                            mainHandler.postDelayed(task, doubleTapTimeout)
                        }
                    }
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    mainHandler.removeCallbacks(longPress)
                    dragging = false
                    scaleX = 1f
                    scaleY = 1f
                    hideDismissOnMain()
                    invalidate()
                    return true
                }
            }
            return true
        }

        override fun onDetachedFromWindow() {
            mainHandler.removeCallbacks(longPress)
            singleTap?.let(mainHandler::removeCallbacks)
            singleTap = null
            tracker.recycle()
            super.onDetachedFromWindow()
        }

        private val latestEdgeSnap: Boolean
            get() = edgeSnapEnabled
    }

    private var edgeSnapEnabled = true

    private inner class OrbDismissTargetView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = dp(15f)
            textAlign = Paint.Align.CENTER
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        }

        override fun onDraw(canvas: Canvas) {
            val center = dismissCenter()
            val width = dp(156f)
            val height = dp(52f)
            paint.color = 0xE51F242B.toInt()
            canvas.drawRoundRect(
                center.x - width / 2f, center.y - height / 2f,
                center.x + width / 2f, center.y + height / 2f,
                height / 2f, height / 2f, paint
            )
            canvas.drawText(appContext.getString(R.string.floating_orb_dismiss), center.x, center.y - (text.ascent() + text.descent()) / 2f, text)
        }
    }

    private inner class OrbRadialMenuView(context: Context) : View(context) {
        private val scrim = Paint(Paint.ANTI_ALIAS_FLAG)
        private val button = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(1.1f)
        }
        private val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dp(2f)
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = dp(12f)
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        }
        private var slots: List<OrbPoint> = emptyList()
        private var activeIndex = -1
        private var downX = 0f
        private var downY = 0f

        @Suppress("DrawAllocation")
        override fun onDraw(canvas: Canvas) {
            scrim.color = 0x80000000.toInt()
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrim)
            val center = OrbPoint(orbX + orbSize / 2f, orbY + orbSize / 2f)
            val orbRadius = dp(24f)
            val radialRadius = minOf(dp(146f), maxOf(dp(116f), viewport.width * 0.34f))
            val circleSpan = orbRadius * 2f
            drawOrbVisual(canvas, center.x - orbSize / 2f, center.y - orbSize / 2f, orbSize, 1f)
            slots = FloatingOrbGeometry.computeRadialSlots(
                center, actions.size, radialRadius, circleSpan, edge, viewport, dp(14f)
            )
            val labelOnLeft = edge == OrbEdge.RIGHT
            actions.forEachIndexed { index, action ->
                val point = slots[index]
                val selected = index == activeIndex
                val cx = point.x + circleSpan / 2f
                val cy = point.y + circleSpan / 2f

                // Sleek obsidian circular glass button with warm specular rim
                button.color = if (selected) accentArgb.withAlpha(0xF0) else 0xEC18191D.toInt()
                canvas.drawCircle(cx, cy, orbRadius, button)
                rim.color = if (selected) 0xFFFFF4D2.toInt() else accentArgb.withAlpha(0x78)
                canvas.drawCircle(cx, cy, orbRadius - dp(0.55f), rim)
                icon.color = Color.WHITE
                drawIcon(canvas, action.iconType, cx, cy, dp(20f), icon)

                // Compact translucent label pill tucked cleanly on the inward side of the circle
                val textWidth = label.measureText(action.label)
                val pillW = textWidth + dp(20f)
                val pillH = dp(28f)
                val gap = dp(8f)
                val rawPillLeft = if (labelOnLeft) cx - orbRadius - gap - pillW else cx + orbRadius + gap
                val pillLeft = rawPillLeft.coerceIn(viewport.leftInset + dp(8f), viewport.width - viewport.rightInset - dp(8f) - pillW)
                val pillTop = cy - pillH / 2f
                button.color = if (selected) accentArgb.withAlpha(0xE8) else 0xDE1B1C20.toInt()
                canvas.drawRoundRect(pillLeft, pillTop, pillLeft + pillW, pillTop + pillH, pillH / 2f, pillH / 2f, button)
                rim.color = 0x38FFFFFF
                canvas.drawRoundRect(pillLeft + dp(0.5f), pillTop + dp(0.5f), pillLeft + pillW - dp(0.5f), pillTop + pillH - dp(0.5f), pillH / 2f, pillH / 2f, rim)
                label.color = Color.WHITE
                canvas.drawText(action.label, pillLeft + pillW / 2f, cy - (label.ascent() + label.descent()) / 2f, label)
            }
            if (ValueAnimator.areAnimatorsEnabled()) postInvalidateDelayed(50L)
        }

        override fun performClick(): Boolean {
            super.performClick()
            return true
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    activeIndex = hitIndex(event.x, event.y)
                    invalidate()
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    val hit = hitIndex(event.x, event.y)
                    if (hit >= 0 && hit == activeIndex && abs(event.x - downX) < touchSlop * 2f && abs(event.y - downY) < touchSlop * 2f) {
                        performClick()
                        handleMenuAction(actions[hit])
                    } else {
                        performClick()
                        closeMenuOnMain()
                    }
                    activeIndex = -1
                    return true
                }
                MotionEvent.ACTION_CANCEL -> {
                    activeIndex = -1
                    closeMenuOnMain()
                    return true
                }
            }
            return true
        }

        private fun hitIndex(x: Float, y: Float): Int {
            val orbRadius = dp(24f)
            val circleSpan = orbRadius * 2f
            val radialRadius = minOf(dp(146f), maxOf(dp(116f), viewport.width * 0.34f))
            val center = OrbPoint(orbX + orbSize / 2f, orbY + orbSize / 2f)
            if (slots.size != actions.size) {
                slots = FloatingOrbGeometry.computeRadialSlots(center, actions.size, radialRadius, circleSpan, edge, viewport, dp(14f))
            }
            val labelOnLeft = edge == OrbEdge.RIGHT
            return slots.indexOfFirst { point ->
                val cx = point.x + circleSpan / 2f
                val cy = point.y + circleSpan / 2f
                val hitCircle = kotlin.math.hypot((x - cx).toDouble(), (y - cy).toDouble()) <= dp(32f).toDouble()
                val hitLabel = if (labelOnLeft) x in (cx - orbRadius - dp(116f))..(cx - orbRadius) && kotlin.math.abs(y - cy) <= dp(24f)
                    else x in (cx + orbRadius)..(cx + orbRadius + dp(116f)) && kotlin.math.abs(y - cy) <= dp(24f)
                hitCircle || hitLabel
            }
        }
    }

    private fun drawOrbVisual(canvas: Canvas, left: Float, top: Float, size: Float, scale: Float) {
        val cx = left + size / 2f
        val cy = top + size / 2f
        val breathing = if (ValueAnimator.areAnimatorsEnabled()) {
            1f + 0.045f * kotlin.math.sin(SystemClock.uptimeMillis().toDouble() / 700.0).toFloat()
        } else 1f
        val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(cx, cy, size * 0.58f * breathing, intArrayOf(accentArgb.withAlpha(0x60), accentArgb.withAlpha(0x00)), floatArrayOf(0.45f, 1f), Shader.TileMode.CLAMP)
        }
        canvas.drawCircle(cx, cy, size * 0.57f * breathing * scale, halo)
        val body = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(cx - size * 0.20f, cy - size * 0.23f, size * 0.70f, intArrayOf(0xFF4A4B50.toInt(), 0xFF17191D.toInt(), 0xFF07080A.toInt()), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        }
        canvas.drawCircle(cx, cy, size * 0.42f * scale, body)
        val core = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = RadialGradient(cx - size * 0.10f, cy - size * 0.10f, size * 0.28f, intArrayOf(0xFFFFE1A0.toInt(), accentArgb.withAlpha(0xD8), accentArgb.withAlpha(0x25)), floatArrayOf(0f, 0.48f, 1f), Shader.TileMode.CLAMP)
        }
        canvas.drawCircle(cx, cy, size * 0.23f * scale, core)
        val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = size * 0.035f
            shader = LinearGradient(left, top, left + size, top + size, 0xFFFFF4D2.toInt(), accentArgb.withAlpha(0xD0), Shader.TileMode.CLAMP)
        }
        canvas.drawCircle(cx, cy, size * 0.415f * scale, rim)
        val specular = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB8FFFFFF.toInt() }
        canvas.drawOval(RectF(cx - size * 0.22f, cy - size * 0.34f, cx + size * 0.08f, cy - size * 0.20f), specular)

        if (island.active) {
            val energy = if (island.audioEnergy.isFinite()) island.audioEnergy.coerceIn(0f, 1f) else 0f
            val bars = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; strokeWidth = size * 0.035f; strokeCap = Paint.Cap.ROUND }
            val baseY = cy + size * 0.27f
            val heights = floatArrayOf(0.10f + energy * 0.11f, 0.16f + energy * 0.18f, 0.08f + energy * 0.15f)
            heights.forEachIndexed { index, height ->
                val x = cx + (index - 1) * size * 0.10f
                canvas.drawLine(x, baseY, x, baseY - size * height, bars)
            }
        }
        if (island.satellite != null || island.kind == IslandActivityKind.WORKFLOW_PENDING) {
            val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF6B55.toInt() }
            canvas.drawCircle(cx + size * 0.34f, cy - size * 0.34f, size * 0.07f, badge)
        }
        if (ValueAnimator.areAnimatorsEnabled()) orbView?.postInvalidateDelayed(50L)
    }

    private fun drawIcon(canvas: Canvas, type: OrbIcon, cx: Float, cy: Float, size: Float, paint: Paint) {
        val half = size / 2f
        when (type) {
            OrbIcon.VIDEO -> {
                canvas.drawRoundRect(cx - half, cy - half * .72f, cx + half * .35f, cy + half * .72f, half * .25f, half * .25f, paint)
                val path = Path().apply { moveTo(cx + half * .35f, cy - half * .5f); lineTo(cx + half, cy - half * .85f); lineTo(cx + half, cy + half * .85f); lineTo(cx + half * .35f, cy + half * .5f) }
                canvas.drawPath(path, paint)
            }
            OrbIcon.VOICE -> {
                canvas.drawRoundRect(cx - half * .35f, cy - half, cx + half * .35f, cy + half * .25f, half * .35f, half * .35f, paint)
                canvas.drawArc(cx - half * .72f, cy - half * .30f, cx + half * .72f, cy + half * .75f, 0f, 180f, false, paint)
                canvas.drawLine(cx, cy + half * .75f, cx, cy + half, paint)
            }
            OrbIcon.NIM -> {
                canvas.drawCircle(cx, cy, half * .86f, paint)
                canvas.drawCircle(cx - half * .28f, cy - half * .08f, half * .08f, paint)
                canvas.drawCircle(cx + half * .28f, cy - half * .08f, half * .08f, paint)
            }
            OrbIcon.MORNING -> {
                canvas.drawArc(cx - half, cy - half * .15f, cx + half, cy + half * 1.15f, 200f, 140f, false, paint)
                canvas.drawLine(cx - half * .95f, cy + half * .15f, cx + half * .95f, cy + half * .15f, paint)
                canvas.drawLine(cx, cy - half, cx, cy - half * .65f, paint)
            }
            OrbIcon.COMFORT -> {
                canvas.drawCircle(cx, cy, half * .62f, paint)
                canvas.drawLine(cx, cy - half, cx, cy - half * .74f, paint)
                canvas.drawLine(cx, cy + half * .74f, cx, cy + half, paint)
                canvas.drawLine(cx - half, cy, cx - half * .74f, cy, paint)
                canvas.drawLine(cx + half * .74f, cy, cx + half, cy, paint)
            }
        }
    }

    private fun dismissCenter() = OrbPoint(viewport.width / 2f, viewport.height - viewport.bottomInset - dp(54f))

    private fun Int.withAlpha(alpha: Int): Int = (alpha.coerceIn(0, 255) shl 24) or (this and 0x00FFFFFF)

    private fun endListener(onEnd: () -> Unit): android.animation.AnimatorListenerAdapter =
        object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) = onEnd()
        }

    companion object {
        private const val COMFORT_ACTION = "comfort_toggle"
        private const val IDLE_TUCK_DELAY_MS = 3500L
    }
}
