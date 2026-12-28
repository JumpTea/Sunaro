// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

/** Release threshold for the drawer. No drag selects a tab. */
internal object InboxSwipe {
    fun opens(distance: Float, velocityDp: Float): Boolean {
        if (!distance.isFinite() || !velocityDp.isFinite() || velocityDp < -550f) return false
        return distance >= .24f || (distance >= .08f && velocityDp >= 850f)
    }
}
