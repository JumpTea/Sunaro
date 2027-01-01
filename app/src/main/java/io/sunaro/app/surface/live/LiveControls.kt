// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.surface.live

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import io.sunaro.app.R
import io.sunaro.app.core.live.LiveCommand
import io.sunaro.app.core.live.LiveOverlay
import io.sunaro.app.core.live.LiveOverlayState
import kotlin.math.roundToInt

internal fun Context.dp(value: Int) = (resources.displayMetrics.density * value).roundToInt()

internal fun Context.rounded(color: Int, radius: Int) = GradientDrawable().apply {
    cornerRadius = dp(radius).toFloat()
    setColor(color)
}

internal fun Context.liveRow() = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = Gravity.CENTER_VERTICAL
}

internal fun Context.liveColumn() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

internal fun Context.liveLabel(label: CharSequence, ink: Int, sp: Int, bold: Boolean = false) =
    TextView(this).apply {
        setTextColor(ink)
        textSize = sp.toFloat()
        if (bold) setTypeface(typeface, Typeface.BOLD)
        text = label
        ellipsize = TextUtils.TruncateAt.END
        maxLines = 2
    }

internal fun View.tap(label: CharSequence, action: () -> Unit) {
    contentDescription = label
    filterTouchesWhenObscured = true
    minimumHeight = context.dp(48)
    minimumWidth = context.dp(48)
    isFocusable = true
    setOnClickListener { action() }
}

internal fun Context.liveButton(
    label: Int, icon: Int, fill: Int, ink: Int, showLabel: Boolean = false,
    action: () -> Unit
): Button = Button(this).apply {
    val words = getString(label)
    val symbol = getDrawable(icon)?.mutate()?.apply { setTint(ink) }
    isAllCaps = false
    minWidth = dp(48)
    minHeight = dp(52)
    tap(words, action)
    setTextColor(ink)
    textSize = 14f
    gravity = Gravity.CENTER
    maxLines = 2
    if (showLabel) {
        text = words
        setPadding(dp(8), dp(5), dp(8), dp(5))
        if (resources.configuration.screenWidthDp >= 360 && resources.configuration.fontScale <= 1.15f) {
            setCompoundDrawablesRelativeWithIntrinsicBounds(symbol, null, null, null)
            compoundDrawablePadding = dp(5)
        }
    } else {
        text = null
        setPadding(0, 0, 0, 0)
        foreground = android.graphics.drawable.InsetDrawable(symbol, dp(15))
    }
    background = RippleDrawable(
        ColorStateList.valueOf(ColorUtils.setAlphaComponent(ink, 42)), rounded(fill, 28), null
    )
    stateListAnimator = null
}

internal fun Context.liveControls(
    state: LiveOverlayState,
    colors: LiveColors,
    panel: Boolean
): LinearLayout {
    val token = LiveOverlay.session.controlToken
    val ticket = LiveOverlay.session.captureTicket
    val muted = state.call?.muted == true
    val hasMiddle = panel || ticket != null
    val row = liveRow()
    fun slot(view: View, fixed: Boolean, margin: Int) {
        row.addView(view, LinearLayout.LayoutParams(
            if (fixed) dp(52) else 0, if (fixed) dp(52) else LinearLayout.LayoutParams.WRAP_CONTENT,
            if (fixed) 0f else 1f
        ).apply { marginStart = dp(margin) })
    }
    val ink = LiveColors.readable(colors.text, colors.secondary)
    val mic = liveButton(
        if (muted) R.string.live_overlay_unmute else R.string.live_overlay_mute,
        if (muted) R.drawable.ic_live_mic_off else R.drawable.ic_live_mic,
        if (muted) colors.text else colors.secondary,
        if (muted) colors.surface else ink,
        showLabel = !hasMiddle
    ) {
        LiveOverlay.control(token, if (muted) LiveCommand.UNMUTE else LiveCommand.MUTE)
    }
    slot(mic, hasMiddle, 0)
    if (hasMiddle) {
        val middle = liveButton(
            when {
                state.sharing -> R.string.live_overlay_stop
                ticket != null -> R.string.live_overlay_stop_capture
                else -> R.string.live_overlay_share
            },
            if (ticket == null) R.drawable.ic_live_screen else R.drawable.ic_live_stop,
            if (ticket == null) colors.text else colors.secondary,
            if (ticket == null) colors.surface else ink, showLabel = true
        ) {
            if (ticket != null) LiveOverlay.session.revoked(ticket)
            else if (LiveOverlay.session.controlToken == token) {
                state.call?.let { LiveOverlay.requestShare(it.sessionId) }
            }
        }
        slot(middle, false, 8)
    }
    val end = liveButton(
        R.string.live_overlay_end, R.drawable.ic_live_end, colors.error, colors.onDanger,
        showLabel = !hasMiddle
    ) {
        LiveOverlay.control(token, LiveCommand.END)
    }
    slot(end, hasMiddle, 8)
    return row
}
