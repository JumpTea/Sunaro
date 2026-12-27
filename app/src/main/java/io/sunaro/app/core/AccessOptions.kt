// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core

import kotlinx.serialization.Serializable

/** No device permission implies permission to send data to a model. */
@Serializable
data class AccessOptions(
    val useMemory: Boolean = true,
    val sharedPages: Set<String> = setOf("MAIN", "WORLD", "NOTEBOOK", "GALLERY"),
    val cloudDream: Boolean = false,
    val cloudDigest: Boolean = false,
    val cloudNotifications: Boolean = false,
    val cloudProposals: Boolean = false,
    val accountDream: Boolean = false,
    val accountVision: Boolean = false
) {
    fun withAccountDream(enabled: Boolean) = copy(
        accountDream = enabled,
        cloudDream = cloudDream && (enabled || !accountDream)
    )

    fun shares(page: String) = useMemory && page != "WHALE" && page != "CARD" && page in sharedPages
}
