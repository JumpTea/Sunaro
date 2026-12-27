// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

/** Preserve room for actions before adding decorative space to an empty conversation. */
internal enum class GreetingLayout(val avatar: Boolean, val fullHint: Boolean) {
    ACTIONS(false, false),
    COMPACT(false, true),
    BALANCED(true, true),
    EXPANDED(true, true);

    companion object {
        // Keep both cards in one row. Reclaim padding before allowing longer captions to wrap.
        fun roomForCardPadding(width: Float, fontScale: Float): Boolean =
            width >= 100f + 160f * fontScale.coerceAtLeast(1f)

        fun haloDp(height: Float, keyboard: Boolean, compact: Boolean): Float {
            val min = if (keyboard) 60f else if (compact) 72f else 112f
            val max = if (keyboard) 96f else if (compact) 142f else 182f
            if (height.isNaN()) return min
            val factor = if (keyboard) .27f else if (compact) .28f else .31f
            return (height * factor).coerceIn(min, max)
        }

        fun forSpace(width: Float, height: Float, fontScale: Float): GreetingLayout {
            if (!width.isFinite() || !height.isFinite() || !fontScale.isFinite()) return ACTIONS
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
