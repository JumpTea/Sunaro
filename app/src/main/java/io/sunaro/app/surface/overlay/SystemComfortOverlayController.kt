// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.surface.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import io.sunaro.app.appearance.ColorMath
import io.sunaro.app.core.actuator.ComfortState
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Opt-in system-wide pass-through eye-comfort overlay managed via public [WindowManager]
 * [WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY].
 *
 * Strictly obeys Android 12+ untrusted-touch opacity limits (`maximumObscuringOpacityForTouch`)
 * so touches always pass seamlessly to underlying apps, and detaches the window completely
 * whenever disabled or at zero intensity.
 */
class SystemComfortOverlayController(context: Context) {

    private val appContext = context.applicationContext
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var overlayView: ComfortTintView? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    fun canDrawOverlays(): Boolean = Settings.canDrawOverlays(appContext)

    fun sync(
        globalEnabled: Boolean,
        comfort: ComfortState,
        comfortTintHex: String,
        @Suppress("UNUSED_PARAMETER") backgroundHex: String
    ) {
        mainHandler.post {
            val safeDim = if (comfort.dim.isFinite()) comfort.dim.coerceIn(0f, 1f) else 0f
            val safeWarmth = if (comfort.warmth.isFinite()) comfort.warmth.coerceIn(0f, 1f) else 0f
            val active = globalEnabled &&
                canDrawOverlays() &&
                (safeDim > 0.005f || safeWarmth > 0.005f)

            if (!active) {
                detachOnMain()
                return@post
            }

            val maxSafeOpacity = resolveMaxPassThroughOpacity()
            val requestedWindowAlpha = max(safeDim, safeWarmth)
                .coerceIn(0.02f, maxSafeOpacity)

            val tintArgb = ColorMath.parseHex(comfortTintHex, 0xFFFF9E4FL).toInt()
            val dimArgb = 0xFF000000.toInt()

            val view = overlayView ?: ComfortTintView(appContext).also { created ->
                val params = createOverlayLayoutParams(requestedWindowAlpha)
                val added = runCatching {
                    windowManager.addView(created, params)
                    true
                }.getOrDefault(false)
                if (!added) return@post
                overlayView = created
                layoutParams = params
            }

            view.updateColors(
                dimArgb = dimArgb,
                dimWeight = safeDim.coerceIn(0f, 0.7f),
                warmArgb = tintArgb,
                warmWeight = safeWarmth.coerceIn(0f, 0.6f)
            )

            layoutParams?.let { params ->
                if (kotlin.math.abs(params.alpha - requestedWindowAlpha) > 0.01f) {
                    val previousAlpha = params.alpha
                    params.alpha = requestedWindowAlpha
                    val updated = runCatching {
                        windowManager.updateViewLayout(view, params)
                        true
                    }.getOrDefault(false)
                    if (!updated) params.alpha = previousAlpha
                }
            }
        }
    }

    fun release() {
        mainHandler.post { detachOnMain() }
    }

    private fun detachOnMain() {
        val view = overlayView ?: return
        val removed = runCatching {
            windowManager.removeViewImmediate(view)
            true
        }.getOrDefault(false)
        if (removed) {
            overlayView = null
            layoutParams = null
        }
    }

    private fun resolveMaxPassThroughOpacity(): Float {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val im = appContext.getSystemService(Context.INPUT_SERVICE) as? InputManager
            val rawMax = im?.maximumObscuringOpacityForTouch ?: 0.8f
            val systemMax = if (rawMax.isFinite()) rawMax.coerceIn(0f, 1f) else 0.8f
            (systemMax * 0.92f).coerceIn(0.15f, 0.75f)
        } else {
            0.72f
        }
    }

    private fun createOverlayLayoutParams(windowAlpha: Float): WindowManager.LayoutParams {
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            alpha = windowAlpha
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }
}

private class ComfortTintView(context: Context) : View(context) {
    private val dimPaint = Paint()
    private val warmPaint = Paint()
    private var drawDim = false
    private var drawWarm = false

    fun updateColors(dimArgb: Int, dimWeight: Float, warmArgb: Int, warmWeight: Float) {
        val safeDimWeight = if (dimWeight.isFinite()) dimWeight.coerceAtLeast(0f) else 0f
        val safeWarmWeight = if (warmWeight.isFinite()) warmWeight.coerceAtLeast(0f) else 0f
        val total = (safeDimWeight + safeWarmWeight).coerceAtLeast(0.01f)
        val normalizedDim = (safeDimWeight / total).coerceIn(0f, 1f)
        val normalizedWarm = (safeWarmWeight / total).coerceIn(0f, 1f)

        drawDim = safeDimWeight > 0.005f
        drawWarm = safeWarmWeight > 0.005f

        dimPaint.color = withAlpha(dimArgb, (normalizedDim * 220f).roundToInt())
        warmPaint.color = withAlpha(warmArgb, (normalizedWarm * 200f).roundToInt())
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (drawDim) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), dimPaint)
        }
        if (drawWarm) {
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), warmPaint)
        }
    }

    private fun withAlpha(rgb: Int, alpha: Int): Int {
        return (alpha.coerceIn(0, 255) shl 24) or (rgb and 0x00FFFFFF)
    }
}
