// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.gallery

import android.content.Context
import io.sunaro.app.R

internal fun Context.localGalleryReply(summary: GallerySummary): String {
    val result = summary.result
    return when (result.action) {
        GalleryAction.SEARCH -> getString(R.string.gallery_search_result, result.checked, summary.count)
        GalleryAction.DUPLICATES -> {
            val checked = getString(R.string.gallery_scan_result, result.checked, result.groups, summary.count)
            if (result.skipped > 0) checked + getString(R.string.gallery_scan_skipped, result.skipped) else checked
        }
        else -> getString(R.string.gallery_help)
    }
}
