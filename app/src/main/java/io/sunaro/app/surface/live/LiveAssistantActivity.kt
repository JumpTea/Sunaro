// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.surface.live

import android.Manifest
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.SweepGradient
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnAttach
import androidx.lifecycle.lifecycleScope
import io.sunaro.app.R
import io.sunaro.app.appearance.AppearanceHost
import io.sunaro.app.core.live.LiveOverlay
import io.sunaro.app.core.live.LiveOverlayState
import io.sunaro.app.core.live.liveMessage
import io.sunaro.app.core.live.microphoneGranted
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class LiveAssistantActivity : ComponentActivity() {
    private lateinit var edge: EdgeGlow
    private lateinit var panel: LinearLayout
    private var securePanel: ScrollView? = null
    private var attached: String? = null
    private var permissionPending = false
    private var asked = false
    private var last: LiveOverlayState? = null
    private var colors: LiveColors? = null
    private var caption: TextView? = null
    private var notice: TextView? = null

    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        permissionPending = false
        if (!granted) {
            liveMessage(R.string.live_overlay_mic_needed)
            finish()
        } else if (hasWindowFocus()) {
            attach()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!LiveOverlay.checkDevice(allowUnlock = true)) return finish()
        if (savedInstanceState != null && LiveOverlay.state.value.call == null) return finish()
        attached = LiveOverlay.state.value.call?.sessionId
        WindowCompat.setDecorFitsSystemWindows(window, false)
        edge = EdgeGlow(this)
        val content = FrameLayout(this)
        content.addView(edge)
        edge.setOnClickListener { finish() }
        edge.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        panel = liveColumn().apply {
            setPadding(dp(16), dp(10), dp(16), dp(14))
            elevation = dp(8).toFloat()
            isClickable = true
        }
        setContentView(content)
        content.doOnAttach { showSecurePanel(content) }
        title = getString(R.string.live_overlay_assistant_title)
        lifecycleScope.launch {
            val appearance = (application as AppearanceHost).appearance
            combine(LiveOverlay.state, appearance.config) { state, _ -> state }.collect { state ->
                if (state.locked || (attached != null && state.call?.sessionId != attached)) {
                    finish()
                } else {
                    state.call?.let { attached = it.sessionId }
                    render(state)
                }
            }
        }
    }

    // Only the panel contains private text. Marking the entire transparent activity secure
    // would also black out the page underneath during an approved full-display projection.
    private fun showSecurePanel(content: View) {
        if (isFinishing || securePanel != null) return
        val scroller = ScrollView(this).apply { addView(panel) }
        val params = WindowManager.LayoutParams(
            minOf(resources.displayMetrics.widthPixels - dp(28), dp(536)),
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.TYPE_APPLICATION_PANEL,
            WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply {
            token = content.windowToken
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(12)
        }
        runCatching { windowManager.addView(scroller, params) }.onFailure {
            liveMessage(R.string.live_overlay_action_failed)
            finish()
            return
        }
        securePanel = scroller
        if (hasWindowFocus()) attach()
        ViewCompat.setOnApplyWindowInsetsListener(content) { _, insets ->
            val safe = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val width = if (content.width > 0) content.width else resources.displayMetrics.widthPixels
            params.width = minOf(width - safe.left - safe.right - dp(28), dp(536)).coerceAtLeast(dp(120))
            if (securePanel === scroller && scroller.isAttachedToWindow) {
                windowManager.updateViewLayout(scroller, params)
            }
            insets
        }
    }

    override fun onDestroy() {
        securePanel?.let { runCatching { windowManager.removeViewImmediate(it) } }
        securePanel = null
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) attach()
    }

    private fun attach() {
        if (isFinishing || permissionPending || asked || attached != null || securePanel == null) return
        if (!LiveOverlay.checkDevice() || !LiveOverlay.state.value.visible) return finish()
        LiveOverlay.state.value.call?.let {
            attached = it.sessionId
            return
        }
        if (!microphoneGranted()) {
            permissionPending = true
            permission.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        asked = true
        if (!LiveOverlay.assist()) return finish()
        lifecycleScope.launch {
            delay(6_000)
            if (attached == null && !isFinishing) {
                liveMessage(R.string.live_overlay_start_failed)
                finish()
            }
        }
    }

    private fun render(state: LiveOverlayState) {
        val palette = LiveColors.resolve(this)
        val controls = state.copy(call = state.call?.copy(caption = ""))
        if (controls != last || colors != palette) {
            last = controls
            colors = palette
            edge.palette = palette
            panel.removeAllViews()
            panel.background = rounded(palette.surface, 28)
            val header = liveRow()
            val name = liveLabel(getString(R.string.live_overlay_name), palette.text, 16, true)
            val token = LiveOverlay.session.controlToken
            if (state.ready) name.tap(getString(R.string.live_overlay_return)) {
                if (returnToCall(token)) finish()
            }
            header.addView(name, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            header.addView(liveLabel(callSummary(state), palette.muted, 12).apply { maxWidth = dp(124) })
            header.addView(liveButton(R.string.live_overlay_collapse, R.drawable.ic_live_collapse,
                palette.surface, palette.text) { finish() }, dp(52), dp(52))
            panel.addView(header)
            caption = liveLabel("", palette.text, 17).apply { maxLines = 3 }
            panel.addView(caption)
            notice = liveLabel("", palette.muted, 13).apply {
                setPadding(0, dp(4), 0, dp(12))
            }
            panel.addView(notice)
            if (state.ready) panel.addView(liveControls(state, palette, panel = true))
        }
        val text = state.call?.caption.orEmpty()
        caption?.text = text
        caption?.visibility = if (text.isBlank()) View.GONE else View.VISIBLE
        notice?.setText(when {
            state.sharing -> R.string.live_overlay_share_notice
            state.capturePending -> R.string.live_overlay_requested
            state.controlsUnavailable -> R.string.live_overlay_unavailable
            else -> R.string.live_overlay_idle_notice
        })
    }
}

private class EdgeGlow(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bounds = RectF()
    var palette: LiveColors? = null
        set(value) {
            field = value
            refreshGradient()
        }

    private fun refreshGradient() {
        val theme = palette ?: return
        paint.shader = SweepGradient(width / 2f, height / 2f, intArrayOf(
            theme.edgeA, theme.accent, theme.edgeB, theme.edgeA
        ), null)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val inset = context.dp(2).toFloat()
        bounds.set(inset, inset, w - inset, h - inset)
        refreshGradient()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val radius = context.dp(26).toFloat()
        for (i in 4 downTo 1) {
            paint.strokeWidth = context.dp(if (i == 1) 3 else i * 5).toFloat()
            paint.alpha = if (i == 1) 205 else 14
            canvas.drawRoundRect(bounds, radius, radius, paint)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (ValueAnimator.areAnimatorsEnabled()) {
            alpha = 0f
            animate().alpha(1f).setDuration(260L).start()
        }
    }
}
