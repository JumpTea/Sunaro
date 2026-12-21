// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.agent.AgentTaskKind
import kotlinx.serialization.Serializable

@Serializable
enum class Mood(val key: String, val label: String) {
    CALM("calm", "平静"),
    WARM("warm", "温暖"),
    CURIOUS("curious", "好奇"),
    CONCERNED("concerned", "关切"),
    PLAYFUL("playful", "轻快"),
    FOCUSED("focused", "专注");

    companion object {
        fun fromKey(raw: String?): Mood? {
            val normalized = raw?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.key == normalized }
        }
    }
}

@Serializable
enum class ChatRole {
    SYSTEM,
    USER,
    ASSISTANT
}

@Serializable
data class ImageAttachment(
    val mimeType: String = "image/jpeg",
    val base64Data: String
)

@Serializable
data class ChatTurn(
    val role: ChatRole,
    val content: String,
    val images: List<ImageAttachment> = emptyList()
)

enum class BrainPurpose {
    CHAT,
    DIGEST,
    RULE_SYNTHESIS,
    SESSION_TITLE,
    MEMORY_DREAM,
    WORLD_CONTROL,
    NOTEBOOK_ASSIST,
    GALLERY_AGENT,
    GALLERY_INDEX,
    LIVE_VISION
}

data class BrainRequest(
    val turns: List<ChatTurn>,
    val purpose: BrainPurpose = BrainPurpose.CHAT,
    val avatar: Avatar = Ring.CORONA,
    val homeText: Boolean = false,
    val accountDream: Boolean = false,
    val approvedVision: VisionTarget? = null,
    val compareFrames: Boolean = false,
    val letterDestination: String = "",
    val deepSeekOnly: Boolean = false
) {
    val isVision get() = purpose == BrainPurpose.GALLERY_AGENT ||
        purpose == BrainPurpose.GALLERY_INDEX || purpose == BrainPurpose.LIVE_VISION
    val wantsAccount get() = homeText || accountDream || approvedVision?.isAccount == true

    fun validVisionTurn(): Boolean {
        if (!isVision || approvedVision == null || homeText || accountDream) return false
        val last = turns.lastOrNull() ?: return false
        if (compareFrames && (purpose != BrainPurpose.LIVE_VISION || last.images.size != 2)) return false
        val limit = when {
            compareFrames -> 2
            purpose == BrainPurpose.GALLERY_AGENT -> 4
            else -> 1
        }
        return last.role == ChatRole.USER && last.images.size in 1..limit &&
            last.images.all { it.mimeType == "image/jpeg" && it.base64Data.isNotBlank() } &&
            turns.dropLast(1).all { it.role == ChatRole.SYSTEM && it.images.isEmpty() }
    }

    fun eligibleForAccount(): Boolean {
        if (approvedVision != null) return approvedVision.isAccount && validVisionTurn()
        if (turns.lastOrNull()?.role != ChatRole.USER) return false
        return turns.none { it.images.isNotEmpty() } &&
            ((homeText && !accountDream && purpose == BrainPurpose.CHAT) ||
                (accountDream && !homeText && purpose == BrainPurpose.MEMORY_DREAM))
    }
}

sealed interface BrainChunk {
    data class Token(val text: String) : BrainChunk
    data class MoodShift(val mood: Mood) : BrainChunk
    data class Handoff(val kind: AgentTaskKind) : BrainChunk
    data object Done : BrainChunk
    data class Error(val message: String) : BrainChunk
}

@Serializable
enum class ReasoningEffort(val key: String, val label: String) {
    DEFAULT("default", "默认"),
    OFF("none", "关闭"),
    LOW("low", "轻度"),
    MEDIUM("medium", "均衡"),
    HIGH("high", "深度")
}

@Serializable
data class BrainConfig(
    val endpoint: String = "",
    val model: String = "",
    val reasoningEffort: ReasoningEffort = ReasoningEffort.DEFAULT
)

enum class BrainMode {
    CLOUD,
    MIMIC
}

data class BrainTestResult(
    val ok: Boolean,
    val latencyMs: Long,
    val httpCode: Int? = null,
    val message: String
)
