// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import kotlinx.serialization.json.*

/** Images stay inline. No public URLs, upload sessions, names, locations or provider discovery. */
internal fun openAiPayload(request: BrainRequest, cfg: BrainConfig) = buildJsonObject {
    put("model", cfg.model.trim())
    put("stream", true)
    val live = request.purpose == BrainPurpose.LIVE_VISION
    val flash = request.approvedVision?.isDeepSeek == true
    if (live) put("max_tokens", 256)
    if (flash) {
        put("thinking", buildJsonObject { put("type", "disabled") })
    } else if (request.purpose in setOf(BrainPurpose.CHAT, BrainPurpose.NOTEBOOK_ASSIST, BrainPurpose.GALLERY_AGENT)
        && cfg.reasoningEffort != ReasoningEffort.DEFAULT
    ) {
        put("reasoning_effort", cfg.reasoningEffort.key)
    }
    put("messages", buildJsonArray {
        for (turn in request.turns) add(buildJsonObject {
            put("role", turn.role.name.lowercase())
            if (turn.images.isEmpty()) put("content", turn.content)
            else put("content", buildJsonArray {
                add(textBlock(turn.content))
                turn.images.forEach { image ->
                    add(buildJsonObject {
                        put("type", "image_url")
                        put("image_url", buildJsonObject {
                            put("url", "data:${image.mimeType};base64,${image.base64Data}")
                            if (flash && live) put("detail", "low")
                        })
                    })
                }
            })
        })
    })
}.toString()

private fun textBlock(text: String) = buildJsonObject {
    put("type", "text")
    put("text", text)
}

internal fun anthropicImageContent(turn: ChatTurn) = buildJsonArray {
    for (image in turn.images) add(buildJsonObject {
        put("type", "image")
        put("source", buildJsonObject {
            put("type", "base64")
            put("media_type", image.mimeType)
            put("data", image.base64Data)
        })
    })
    add(textBlock(turn.content))
}
