// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.surface.live

import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Chronometer
import android.widget.LinearLayout
import io.sunaro.app.R
import io.sunaro.app.core.live.LiveConnection
import io.sunaro.app.core.live.LiveOverlay
import io.sunaro.app.core.live.LiveOverlayState
import io.sunaro.app.withAppLanguage

/** Only the pill bounds are touchable. An outside touch just collapses it. */
internal class LivePill(service: Context, private val startedAt: Long) {
    private val type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    private val windowContext = if (Build.VERSION.SDK_INT >= 30) {
        val display = service.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        display?.let { service.createDisplayContext(it).createWindowContext(type, null) } ?: service
    } else service
    private val context = windowContext.withAppLanguage()
    private val windows = requireNotNull(windowContext.getSystemService(WindowManager::class.java))
    private val root: LinearLayout = object : LinearLayout(context) {
        init { orientation = VERTICAL }
        override fun dispatchTouchEvent(event: MotionEvent): Boolean {
            if (event.actionMasked != MotionEvent.ACTION_OUTSIDE) return super.dispatchTouchEvent(event)
            if (expanded) {
                expanded = false
                show(LiveOverlay.state.value)
            }
            return true
        }
    }
    private var expanded = false
    private var last: Content? = null
    val showing get() = root.isAttachedToWindow
    private data class Content(
        val status: LiveOverlayState,
        val colors: LiveColors,
        val token: String,
        val ticket: String?,
        val expanded: Boolean
    )

    fun show(state: LiveOverlayState): Boolean {
        if (!state.showPill || state.call == null) {
            hide()
            return false
        }
        val content = Content(
            state.copy(call = state.call.copy(caption = "")),
            LiveColors.resolve(context, pill = true),
            LiveOverlay.session.controlToken,
            LiveOverlay.session.captureTicket,
            expanded
        )
        if (content == last && showing) return true
        val width = if (expanded) minOf(context.dp(408), context.resources.displayMetrics.widthPixels - context.dp(24))
            else WindowManager.LayoutParams.WRAP_CONTENT
        val params = WindowManager.LayoutParams(
            width, WindowManager.LayoutParams.WRAP_CONTENT, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or WindowManager.LayoutParams.FLAG_SECURE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = context.dp(if (expanded) 12 else 6)
        }
        return runCatching {
            render(content)
            if (last == null) windows.addView(root, params) else windows.updateViewLayout(root, params)
            last = content
            true
        }.getOrElse {
            hide()
            false
        }
    }

    private fun render(content: Content) = with(context) {
        val colors = content.colors
        val state = content.status
        val summary = callSummary(state)
        val title = getString(R.string.live_overlay_name)
        root.removeAllViews()
        root.background = rounded(colors.surface, 26)
        val padding = dp(if (expanded) 10 else 0)
        root.setPadding(padding, padding, padding, padding)
        val heading = liveRow()
        heading.setPadding(dp(12), dp(3), dp(12), dp(3))
        val name = liveLabel(title, colors.text, if (expanded) 16 else 14, true)
        val glyph = if (state.call?.muted == true) R.drawable.ic_live_mic_off else R.drawable.ic_live_island
        val icon = getDrawable(glyph)?.mutate()?.apply { setTint(colors.highlight) }
        name.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null)
        name.compoundDrawablePadding = dp(6)
        val action = getString(if (expanded) R.string.live_overlay_return else R.string.live_overlay_expand)
        heading.tap("$title, $summary, $action") {
            if (content.token != LiveOverlay.session.controlToken || LiveOverlay.state.value.visible) return@tap
            if (expanded) returnToCall(content.token)
            else {
                expanded = true
                show(LiveOverlay.state.value)
            }
        }
        if (expanded) {
            val labels = liveColumn().apply {
                addView(name)
                addView(liveLabel(summary, colors.muted, 13))
            }
            heading.addView(labels, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            heading.addView(Chronometer(context).apply {
                setTextColor(colors.text)
                textSize = 15f
                base = startedAt
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                start()
            })
            root.addView(heading)
            root.addView(liveControls(state, colors, panel = false),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        } else {
            heading.addView(name)
            val short = when {
                state.sharing -> R.string.live_overlay_sharing
                state.capturePending -> R.string.live_overlay_requested
                state.call?.connection == LiveConnection.RECONNECTING -> R.string.live_call_reconnecting
                state.call?.connection == LiveConnection.CONNECTING -> R.string.live_overlay_connect
                state.call?.connection == LiveConnection.PAUSED -> R.string.live_call_paused
                state.call?.videoPaused == true -> R.string.live_overlay_video_paused
                state.call?.muted == true -> R.string.live_overlay_muted
                else -> null
            }
            if (short != null) {
                heading.addView(liveLabel(getString(short), colors.highlight, 13, true).apply {
                    setPadding(dp(6), 0, 0, 0)
                    maxWidth = dp(120)
                })
            }
            root.addView(heading)
        }
    }

    fun hide() {
        if (last != null || showing) runCatching { windows.removeViewImmediate(root) }
        last = null
        expanded = false
    }
}
