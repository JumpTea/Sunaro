// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import kotlinx.serialization.Serializable

sealed interface Avatar {
    val displayName: String
    val introduction: String
}

@Serializable
enum class Ring(override val displayName: String) : Avatar {
    CORONA("日冕"), TIDE("潮汐");

    override val introduction get() = "当前为「$displayName」光环形态。"
}

@Serializable
enum class WindSpirit(override val displayName: String, val tone: String) : Avatar {
    REFOLO("流萤", "轻快好奇，善于发现细节和提供新角度"),
    SOLANO("晨雾", "温暖沉稳，先倾听，再给出清晰的建议");

    override val introduction: String
        get() = "当前为「$displayName」风灵形态。你的表达风格是$tone。"
}

val ChatLine.authorName: String
    get() {
        if (isRefoloGuest) return "Refolo"
        tags["companion"]?.let { return it.ifBlank { "伙伴" } }
        // Persisted spirit keys predate the four form names. Keep their historical signatures.
        return when (tags["spirit"]) {
            "SOLANO" -> "Solano"
            "REFOLO" -> "Refolo"
            else -> Ring.entries.firstOrNull { it.name == tags["ring"] }?.displayName ?: "助手"
        }
    }
