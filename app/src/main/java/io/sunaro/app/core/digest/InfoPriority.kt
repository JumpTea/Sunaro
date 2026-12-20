// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.digest

/** The same pending order drives the inbox and the local digest. No message text is scored. */
enum class InfoPriority { MISSED, IMPORTANT, NORMAL, LESS }

fun InfoItem.isMissedCall() = kind == InfoSourceKind.CALL_LOG && title == "未接来电"

fun InfoItem.priority(weights: Map<String, Double>): InfoPriority {
    if (isMissedCall()) return InfoPriority.MISSED
    if (kind != InfoSourceKind.NOTIFICATION || sourcePkg.isBlank()) return InfoPriority.NORMAL
    val score = weights[sourcePkg] ?: return InfoPriority.NORMAL
    return when {
        score > 0.5 -> InfoPriority.IMPORTANT
        score < 0.5 -> InfoPriority.LESS
        else -> InfoPriority.NORMAL
    }
}

fun List<InfoItem>.inPriorityOrder(weights: Map<String, Double>) =
    sortedWith(compareBy<InfoItem> { it.handled }
        .thenBy { it.priority(weights) }
        .thenByDescending { if (it.kind == InfoSourceKind.NOTIFICATION) weights[it.sourcePkg] ?: 0.5 else 0.5 }
        .thenByDescending { it.timestamp })
