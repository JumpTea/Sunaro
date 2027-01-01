// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.surface.overlay

import android.animation.ValueAnimator
import android.app.KeyguardManager
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import androidx.core.graphics.ColorUtils
import io.sunaro.app.R
import io.sunaro.app.core.desk.DeskLaunchContract
import io.sunaro.app.core.surface.OrbEnvironment
import io.sunaro.app.core.surface.OrbReturn
import io.sunaro.app.withAppLanguage
import kotlin.math.abs
import kotlin.math.roundToInt

internal enum class OrbIcon(val label: Int) {
    CONVERSATION(R.string.floating_orb_action_conversation),
    MORNING(R.string.floating_orb_action_morning),
    NIM(R.string.floating_orb_action_nim),
    VOICE(R.string.floating_orb_action_voice),
    VIDEO(R.string.floating_orb_action_video);

    fun target(history: OrbReturn): String = when (this) {
        CONVERSATION -> history.target
        MORNING -> DeskLaunchContract.TARGET_MORNING
        NIM -> DeskLaunchContract.TARGET_LETTERS
        VOICE -> DeskLaunchContract.TARGET_VOICE_LIVE
        VIDEO -> DeskLaunchContract.TARGET_VIDEO_CALL
    }
}

internal data class OrbPalette(
    val background: Int, val surface: Int, val onSurface: Int, val accent: Int, val error: Int
) {
    fun foreground(fill: Int, preferred: Int = onSurface): Int {
        val opaque = fill or Color.BLACK
        return when {
            ColorUtils.calculateContrast(preferred, opaque) >= 4.5 -> preferred
            ColorUtils.calculateContrast(Color.WHITE, opaque) >= 4.5 -> Color.WHITE
            else -> Color.BLACK
        }
    }
}

internal data class OrbPresentation(
    val enabled: Boolean,
    val edgeSnap: Boolean,
    val idleOpacity: Float,
    val palette: OrbPalette,
    val environment: OrbEnvironment,
    val pending: Boolean
)

/** Local-only system overlay. It paints safe activity state and fixed launch actions only. */
class FloatingOrbController internal constructor(
    context: Context,
    private val onOpenTarget: (String) -> Unit,
    private val history: OrbReturn,
    private val onDismissedByUser: () -> Unit
) {
    private val appContext = context.applicationContext
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val keyguard = appContext.getSystemService(KeyguardManager::class.java)
    private val power = appContext.getSystemService(PowerManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val density = appContext.resources.displayMetrics.density.coerceAtLeast(1f)
    private val orbSize = 54f * density
    private val edgeMargin = 12f * density
    private val touchSlop = ViewConfiguration.get(appContext).scaledTouchSlop.toFloat()
    private val doubleTapTimeout = ViewConfiguration.getDoubleTapTimeout().toLong()
    private val mark = requireNotNull(appContext.getDrawable(R.drawable.launcher_mark_white)).mutate()

    private var released = false
    private var edge = OrbEdge.RIGHT
    private var edgeSnapEnabled = true
    private var orbX = 0f
    private var orbY = 0f
    private var idleOpacity = 0.72f
    private lateinit var palette: OrbPalette
    private var pending = false
    private var untuckedX: Float? = null
    private var positioned = false
    private var viewport = OrbViewport(0f, 0f)
    private var orbView: FloatingOrbView? = null
    private var orbParams: WindowManager.LayoutParams? = null
    private var dismissView: OrbDismissTargetView? = null
    private var menuView: OrbRadialMenuView? = null
    private var positionAnimator: ValueAnimator? = null
    private var idleRunnable: Runnable? = null

    /** Called by the application collector on Main.immediate, including lock and foreground changes. */
    internal fun sync(state: OrbPresentation) {
        if (released) return
        val allowed = state.enabled && Settings.canDrawOverlays(appContext)
        if (!state.environment.canShow(state.enabled, allowed)) {
            detachAllOnMain()
            return
        }
        edgeSnapEnabled = state.edgeSnap
        idleOpacity = safeOpacity(state.idleOpacity)
        palette = state.palette
        pending = state.pending
        val next = displayViewport()
        val changed = next != viewport
        viewport = next
        if (!positioned) {
            orbX = viewport.width - orbSize - edgeMargin
            orbY = viewport.height * 0.48f
            positioned = true
        }
        if (orbView == null || changed) {
            detachAllOnMain()
            val safe = FloatingOrbGeometry.clampPosition(orbX, orbY, orbSize, viewport, edgeMargin)
            orbX = safe.x
            orbY = safe.y
            if (edgeSnapEnabled) orbX = FloatingOrbGeometry.snapToEdge(
                if (edge == OrbEdge.RIGHT) viewport.width else 0f, orbY, 0f, orbSize, viewport, edgeMargin
            ).x
            addOrbOnMain()
            scheduleIdleTuck()
        } else {
            orbView?.invalidate()
            menuView?.refresh()
            dismissView?.invalidate()
        }
    }

    private fun canInteract(): Boolean {
        if (released || orbView == null) return false
        // Recheck delayed taps even if the lock broadcast has not reached the collector yet.
        if (power?.isInteractive == true && keyguard?.isKeyguardLocked == false &&
            Settings.canDrawOverlays(appContext)) return true
        detachAllOnMain()
        return false
    }

    fun release() {
        released = true
        mainHandler.post { detachAllOnMain() }
    }

    private fun addOrbOnMain() {
        if (orbView != null) return
        val view = FloatingOrbView(appContext.withAppLanguage())
        val params = orbLayoutParams().apply {
            x = horizontalOffset()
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
        val view = OrbDismissTargetView(appContext.withAppLanguage())
        val params = fullScreenParams(touchable = false)
        val added = runCatching {
            windowManager.addView(view, params)
            true
        }.getOrDefault(false)
        if (added) {
            dismissView = view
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
        val view = OrbRadialMenuView(appContext.withAppLanguage())
        val params = fullScreenParams(touchable = true)
        val added = runCatching {
            windowManager.addView(view, params)
            true
        }.getOrDefault(false)
        if (added) {
            menuView = view
        } else {
            orbView?.visibility = View.VISIBLE
            scheduleIdleTuck()
        }
    }

    private fun closeMenuOnMain() {
        val view = menuView ?: return
        menuView = null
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
        runCatching { windowManager.removeViewImmediate(view) }
    }

    private fun dismissByUserOnMain() {
        detachAllOnMain()
        onDismissedByUser()
    }

    private fun stopAnimation() {
        positionAnimator?.removeAllListeners()
        positionAnimator?.cancel()
        positionAnimator = null
    }

    private fun detachAllOnMain() {
        stopAnimation()
        closeMenuOnMain()
        cancelIdleTuck()
        hideDismissOnMain()
        detachOrbOnMain()
        untuckedX?.let { orbX = it }
        untuckedX = null
    }

    private fun detachOrbOnMain() {
        val view = orbView ?: return
        orbView = null
        orbParams = null
        runCatching { windowManager.removeViewImmediate(view) }
    }

    private fun updateOrbLayoutOnMain(alpha: Float = 1f) {
        val view = orbView ?: return
        val params = orbParams ?: return
        params.x = horizontalOffset()
        params.y = orbY.roundToInt()
        params.alpha = alpha.coerceIn(0.15f, 1f)
        runCatching { windowManager.updateViewLayout(view, params) }
    }

    private fun animateOrbTo(targetX: Float, targetY: Float, targetAlpha: Float, then: (() -> Unit)? = null) {
        stopAnimation()
        val startX = orbX
        val startY = orbY
        val startAlpha = orbParams?.alpha ?: 1f
        if (!ValueAnimator.areAnimatorsEnabled()) {
            orbX = targetX
            orbY = targetY
            updateOrbLayoutOnMain(targetAlpha)
            then?.invoke()
            return
        }
        positionAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 280L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val t = it.animatedValue as Float
                orbX = startX + (targetX - startX) * t
                orbY = startY + (targetY - startY) * t
                updateOrbLayoutOnMain(startAlpha + (targetAlpha - startAlpha) * t)
            }
            addListener(endListener { positionAnimator = null; then?.invoke() })
            start()
        }
    }

    private fun settleFromDrag(velocityX: Float) {
        hideDismissOnMain()
        if (edgeSnapEnabled) {
            val snapped = FloatingOrbGeometry.snapToEdge(orbX, orbY, velocityX, orbSize, viewport, edgeMargin)
            edge = snapped.edge
            animateOrbTo(snapped.x, snapped.y, 1f) { scheduleIdleTuck() }
        } else {
            val safe = FloatingOrbGeometry.clampPosition(orbX, orbY, orbSize, viewport, edgeMargin)
            orbX = safe.x
            orbY = safe.y
            edge = if (orbX + orbSize / 2f <= viewport.width / 2f) OrbEdge.LEFT else OrbEdge.RIGHT
            updateOrbLayoutOnMain()
            scheduleIdleTuck()
        }
    }

    private fun tuckOnMain() {
        if (menuView != null || dismissView != null || orbView == null) return
        edge = if (orbX + orbSize / 2f <= viewport.width / 2f) OrbEdge.LEFT else OrbEdge.RIGHT
        untuckedX = orbX
        val target = if (edgeSnapEnabled) FloatingOrbGeometry.clampPosition(
            orbX + FloatingOrbGeometry.idleTuckOffsetX(edge, orbSize), orbY, orbSize, viewport
        ).x else orbX
        animateOrbTo(target, orbY, idleOpacity)
    }

    private fun scheduleIdleTuck() {
        cancelIdleTuck()
        if (orbView == null) return
        idleRunnable = Runnable { tuckOnMain() }.also { mainHandler.postDelayed(it, IDLE_TUCK_DELAY_MS) }
    }

    private fun cancelIdleTuck() {
        idleRunnable?.let(mainHandler::removeCallbacks)
        idleRunnable = null
    }

    private fun restoreFromTuckOnMain() {
        cancelIdleTuck()
        stopAnimation()
        untuckedX?.let { orbX = it }
        untuckedX = null
        updateOrbLayoutOnMain()
    }

    private fun launch(target: String) {
        if (!canInteract()) return
        closeMenuOnMain()
        scheduleIdleTuck()
        onOpenTarget(target)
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

    // Raw touch coordinates are physical. A centre-relative offset keeps the
    // orb under the finger in both layout directions.
    private fun horizontalOffset() = (orbX - (viewport.width - orbSize) / 2f).roundToInt()

    private fun orbLayoutParams() = WindowManager.LayoutParams(
        orbSize.roundToInt(), orbSize.roundToInt(), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; alpha = 1f }

    private fun fullScreenParams(touchable: Boolean) = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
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
            if (!dragging && orbView === this) {
                longPressTriggered = true
                lastTapAt = 0L
                launch(DeskLaunchContract.TARGET_NIM_CALL)
            }
        }

        init {
            isClickable = true
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = context.getString(R.string.floating_orb_content_description)
            setOnLongClickListener {
                if (orbView === this) launch(DeskLaunchContract.TARGET_NIM_CALL)
                true
            }
        }

        override fun onDraw(canvas: Canvas) {
            drawOrbVisual(canvas, 0f, 0f, width.toFloat(), if (dragging) 1.08f else 1f)
        }

        override fun performClick(): Boolean {
            super.performClick()
            if (orbView !== this || !canInteract()) return false
            restoreFromTuckOnMain()
            openMenuOnMain()
            return true
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (orbView !== this || released) return false
            if (event.actionMasked == MotionEvent.ACTION_DOWN && !canInteract()) return false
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
                    if (moved && !dragging && !longPressTriggered) {
                        lastTapAt = 0L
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
                            settleFromDrag(tracker.xVelocity)
                        }
                    } else if (!longPressTriggered) {
                        val now = SystemClock.uptimeMillis()
                        if (lastTapAt > 0L && now - lastTapAt <= doubleTapTimeout) {
                            lastTapAt = 0L
                            singleTap?.let(mainHandler::removeCallbacks)
                            singleTap = null
                            launch(DeskLaunchContract.TARGET_VIDEO_CALL)
                        } else {
                            lastTapAt = now
                            val task = Runnable {
                                singleTap = null
                                lastTapAt = 0L
                                performClick()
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
                    lastTapAt = 0L
                    settleFromDrag(0f)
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
    }

    private inner class OrbDismissTargetView(context: Context) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = dp(15f)
            textAlign = Paint.Align.CENTER
            typeface = android.graphics.Typeface.create(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD)
        }

        override fun onDraw(canvas: Canvas) {
            val center = dismissCenter()
            val width = dp(156f)
            val height = dp(52f)
            paint.color = palette.error
            text.color = palette.foreground(paint.color)
            canvas.drawRoundRect(
                center.x - width / 2f, center.y - height / 2f,
                center.x + width / 2f, center.y + height / 2f,
                height / 2f, height / 2f, paint
            )
            canvas.drawText(context.getString(R.string.floating_orb_dismiss), center.x, center.y - (text.ascent() + text.descent()) / 2f, text)
        }
    }

    /** Native children expose the entire icon/label pair as one accessible button. */
    private inner class OrbRadialMenuView(context: Context) : ViewGroup(context) {
        private val buttons = OrbIcon.entries.map { MenuButton(context, it) }
        private val close = MenuButton(context, null)
        private val places = Array(buttons.size + 1) { android.graphics.Point() }

        init {
            setOnClickListener { closeMenuOnMain() }
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
            buttons.forEach { addView(it) }
            addView(close)
            refresh()
        }

        fun refresh() {
            // A bright app or launcher otherwise merges with a light menu.
            setBackgroundColor(ColorUtils.blendARGB(palette.background, Color.BLACK, .82f).withAlpha(0x82))
            buttons.forEach { it.invalidate() }
            close.invalidate()
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), MeasureSpec.getSize(heightMeasureSpec))
            val available = measuredWidth - viewport.leftInset - viewport.rightInset - dp(16f)
            val item = dp(48f).roundToInt()
            val maxButton = (available - dp(118f)).roundToInt().coerceAtLeast(item)
            for (button in buttons) {
                val width = (button.textWidth + dp(74f)).roundToInt().coerceIn(item, maxButton)
                button.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(item, MeasureSpec.EXACTLY))
            }
            val side = MeasureSpec.makeMeasureSpec(orbSize.roundToInt(), MeasureSpec.EXACTLY)
            close.measure(side, side)
        }

        // A new menu is created on each open. Only a size change can move the
        // fan while visible, so keep layout passes free of geometry allocations.
        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            val bounds = viewport.copy(width = width.toFloat(), height = height.toFloat())
            val margin = dp(8f)
            val item = buttons.first().measuredHeight.toFloat()
            val start = bounds.leftInset + margin
            val end = bounds.width - bounds.rightInset - margin
            val widest = buttons.maxOf { it.measuredWidth }
            val reach = (end - start - widest - orbSize).coerceAtLeast(0f)
            // A free-floating orb can be too close to the middle to fit the labels on either side.
            val x = if (edge == OrbEdge.RIGHT) maxOf(orbX, end - orbSize - reach * .24f)
                else minOf(orbX, start + reach * .24f)
            val origin = FloatingOrbGeometry.clampPosition(x, orbY, orbSize, bounds, margin)
            val center = OrbPoint(origin.x + orbSize / 2f, origin.y + orbSize / 2f)
            places.last().set(origin.x.roundToInt(), origin.y.roundToInt())
            val slots = FloatingOrbGeometry.computeRadialSlots(
                center, buttons.size, minOf(dp(146f), maxOf(dp(116f), bounds.width * .36f)),
                item, edge, bounds, margin
            )
            buttons.forEachIndexed { index, button ->
                val pt = slots[index]
                val bx = if (edge == OrbEdge.RIGHT) maxOf(start, pt.x + item - button.measuredWidth)
                    else minOf(end - button.measuredWidth, pt.x)
                places[index].set(bx.roundToInt(), pt.y.roundToInt())
            }
        }

        override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
            for (i in places.indices) {
                val child = getChildAt(i)
                val p = places[i]
                child.layout(p.x, p.y, p.x + child.measuredWidth, p.y + child.measuredHeight)
            }
        }

        private inner class MenuButton(context: Context, private val action: OrbIcon?) : View(context) {
            private val label = context.getString(action?.label ?: R.string.floating_orb_close)
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            private val icon = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = dp(2f)
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textAlign = Paint.Align.CENTER
                textSize = android.util.TypedValue.applyDimension(
                    android.util.TypedValue.COMPLEX_UNIT_SP, 13f, resources.displayMetrics
                )
            }
            val textWidth = text.measureText(label)

            init {
                contentDescription = label
                isFocusable = true
                setOnClickListener {
                    if (menuView === this@OrbRadialMenuView) {
                        if (action == null) closeMenuOnMain() else launch(action.target(history))
                    }
                }
            }

            override fun getAccessibilityClassName() = android.widget.Button::class.java.name

            override fun drawableStateChanged() {
                super.drawableStateChanged()
                invalidate()
            }

            override fun onDraw(canvas: Canvas) {
                val radius = height / 2f
                val iconRight = edge == OrbEdge.RIGHT
                val cx = if (iconRight) width - radius else radius
                val cy = radius
                val selected = isPressed || isFocused
                val fill = when {
                    selected -> palette.accent
                    action == null -> palette.onSurface
                    else -> palette.surface
                } or Color.BLACK
                icon.color = palette.foreground(fill, if (action == null) palette.surface else palette.onSurface)
                paint.color = icon.color.withAlpha(0x36)
                canvas.drawCircle(cx, cy, radius, paint)
                paint.color = fill
                canvas.drawCircle(cx, cy, radius - dp(1f), paint)
                if (action == null) {
                    val half = dp(6f)
                    canvas.drawLine(cx - half, cy - half, cx + half, cy + half, icon)
                    canvas.drawLine(cx - half, cy + half, cx + half, cy - half, icon)
                    return
                }
                drawIcon(canvas, action, cx, cy, dp(20f), icon)
                val pill = width - height - dp(6f)
                if (pill <= dp(12f)) return
                val start = if (iconRight) 0f else width - pill
                val halfHeight = ((text.descent() - text.ascent()) / 2f + dp(6f)).coerceIn(dp(14f), radius)
                paint.color = icon.color.withAlpha(0x36)
                canvas.drawRoundRect(start, cy - halfHeight, start + pill, cy + halfHeight,
                    halfHeight, halfHeight, paint)
                val inset = dp(1f)
                paint.color = fill
                canvas.drawRoundRect(start + inset, cy - halfHeight + inset, start + pill - inset, cy + halfHeight - inset,
                    halfHeight - inset, halfHeight - inset, paint)
                text.color = icon.color
                text.textScaleX = minOf(1f, (pill - dp(12f)) / textWidth.coerceAtLeast(1f))
                canvas.drawText(label, start + pill / 2f, cy - (text.ascent() + text.descent()) / 2f, text)
            }
        }
    }

    private val orbPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private fun drawOrbVisual(canvas: Canvas, left: Float, top: Float, size: Float, scale: Float) {
        val cx = left + size / 2f
        val cy = top + size / 2f
        orbPaint.color = palette.accent.withAlpha(0x66)
        canvas.drawCircle(cx, cy, size * .49f, orbPaint)
        orbPaint.color = palette.onSurface
        canvas.drawCircle(cx, cy, size * .445f * scale, orbPaint)
        drawMark(canvas, cx, cy, size * .4f, palette.foreground(palette.onSurface, palette.surface))
        if (pending) {
            orbPaint.color = palette.surface
            canvas.drawCircle(cx + size * .32f, cy - size * .32f, size * .095f, orbPaint)
            orbPaint.color = palette.error
            canvas.drawCircle(cx + size * .32f, cy - size * .32f, size * .072f, orbPaint)
        }
    }

    private fun drawMark(canvas: Canvas, cx: Float, cy: Float, size: Float, tint: Int) {
        val half = size * .75f
        mark.setTint(tint)
        mark.setBounds((cx - half).roundToInt(), (cy - half).roundToInt(),
            (cx + half).roundToInt(), (cy + half).roundToInt())
        mark.draw(canvas)
    }

    private fun drawIcon(canvas: Canvas, type: OrbIcon, cx: Float, cy: Float, size: Float, paint: Paint) {
        val half = size / 2f
        when (type) {
            OrbIcon.VIDEO -> {
                canvas.drawRoundRect(cx - half, cy - half * .72f, cx + half * .35f, cy + half * .72f, half * .25f, half * .25f, paint)
                val path = Path().apply {
                    moveTo(cx + half * .35f, cy - half * .5f)
                    lineTo(cx + half, cy - half * .85f)
                    lineTo(cx + half, cy + half * .85f)
                    lineTo(cx + half * .35f, cy + half * .5f)
                }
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
                canvas.drawCircle(cx, cy, half * .9f, paint)
                canvas.drawLine(cx, cy - half * .55f, cx, cy, paint)
                canvas.drawLine(cx, cy, cx + half * .4f, cy + half * .25f, paint)
            }
            OrbIcon.CONVERSATION -> drawMark(canvas, cx, cy, size, paint.color)
        }
    }

    private fun dismissCenter() = OrbPoint(viewport.width / 2f, viewport.height - viewport.bottomInset - dp(54f))

    private fun Int.withAlpha(alpha: Int): Int = (alpha.coerceIn(0, 255) shl 24) or (this and 0x00FFFFFF)

    private fun endListener(onEnd: () -> Unit): android.animation.AnimatorListenerAdapter =
        object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) = onEnd()
        }

    companion object {
        private const val IDLE_TUCK_DELAY_MS = 3500L
    }
}
