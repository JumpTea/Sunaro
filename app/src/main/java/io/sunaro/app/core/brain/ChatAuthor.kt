// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

// Preserve authorship and context filtering for imported legacy history.
internal val ChatLine.isRefoloVisit get() = tags["visit"] == "refolo"
internal val ChatLine.isRefoloGuest get() = role == ChatRole.ASSISTANT && isRefoloVisit

val ChatLine.authorName: String
    get() {
        if (isRefoloGuest) return "Refolo"
        tags["companion"]?.let { return it.ifBlank { "伙伴" } }
        // Persisted spirit keys predate the four form names. Keep their historical signatures.
        return when (tags["spirit"]) {
            "SOLANO" -> "Solano"
            "REFOLO" -> "Refolo"
            else -> if ("ring" in tags) "Solano" else "助手"
        }
    }

// Legacy chat templates must never send a locally stored nickname back to a model.
val ChatLine.contextText: String
    get() = tags["nameTemplate"]?.replace("【伙伴名】", "AI") ?: text
