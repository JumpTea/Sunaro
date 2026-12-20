// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

/** Preserve room for actions before adding decorative space to an empty conversation. */
internal enum class GreetingLayout(val avatar: Boolean, val fullHint: Boolean) {
    ACTIONS(false, false),
    COMPACT(false, true),
    BALANCED(true, true),
    EXPANDED(true, true);

    companion object {
        // Fit two five-character captions with padding. At large scales a stack avoids clipped text.
        fun sideBySide(width: Float, fontScale: Float): Boolean =
            width >= 100f + 160f * fontScale.coerceAtLeast(1f)

        fun haloDp(height: Float, keyboard: Boolean, compact: Boolean): Float = when {
            keyboard -> (height * .27f).coerceIn(60f, 96f)
            compact -> (height * .28f).coerceIn(72f, 142f)
            else -> (height * .31f).coerceIn(112f, 182f)
        }

        fun forSpace(width: Float, height: Float, fontScale: Float): GreetingLayout {
            val scale = fontScale.coerceAtLeast(1f)
            return when {
                height < 106f + 100f * scale -> ACTIONS
                height < 162f + 136f * scale -> COMPACT
                width < 270f * scale || height < 280f + 150f * scale -> BALANCED
                else -> EXPANDED
            }
        }
    }
}
