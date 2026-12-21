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
}.toString().let(::escapeLoneSurrogates)

private fun textBlock(text: String) = buildJsonObject {
    put("type", "text")
    put("text", text)
}

/** Replaces unpaired UTF-16 surrogates so the tree stays valid UTF-8 on the wire. */
private fun sanitizeText(value: String): String {
    var needsFix = false
    var i = 0
    while (i < value.length) {
        val c = value[i]
        if (c.isHighSurrogate()) {
            if (i + 1 < value.length && value[i + 1].isLowSurrogate()) {
                i += 2
                continue
            }
            needsFix = true
            break
        }
        if (c.isLowSurrogate()) {
            needsFix = true
            break
        }
        i++
    }
    if (!needsFix) return value
    val sb = StringBuilder(value.length)
    var j = 0
    while (j < value.length) {
        val c = value[j]
        if (c.isHighSurrogate()) {
            if (j + 1 < value.length && value[j + 1].isLowSurrogate()) {
                sb.append(c).append(value[j + 1])
                j += 2
                continue
            }
            sb.append('\uFFFD')
        } else if (c.isLowSurrogate()) {
            sb.append('\uFFFD')
        } else {
            sb.append(c)
        }
        j++
    }
    return sb.toString()
}

/** Escapes unpaired surrogates as JSON \uXXXX so UTF-8 wire encoding is lossless. */
private fun escapeLoneSurrogates(json: String): String {
    var needsFix = false
    var i = 0
    while (i < json.length) {
        val c = json[i]
        if (c.isHighSurrogate()) {
            if (i + 1 < json.length && json[i + 1].isLowSurrogate()) {
                i += 2
                continue
            }
            needsFix = true
            break
        }
        if (c.isLowSurrogate()) {
            needsFix = true
            break
        }
        i++
    }
    if (!needsFix) return json
    val sb = StringBuilder(json.length + 16)
    var j = 0
    while (j < json.length) {
        val c = json[j]
        if (c.isHighSurrogate()) {
            if (j + 1 < json.length && json[j + 1].isLowSurrogate()) {
                sb.append(c).append(json[j + 1])
                j += 2
                continue
            }
            appendUnicodeEscape(sb, c.code)
        } else if (c.isLowSurrogate()) {
            appendUnicodeEscape(sb, c.code)
        } else {
            sb.append(c)
        }
        j++
    }
    return sb.toString()
}

private fun appendUnicodeEscape(sb: StringBuilder, code: Int) {
    sb.append("\\u").append(code.toString(16).padStart(4, '0'))
}

internal fun anthropicImageContent(turn: ChatTurn) = buildJsonArray {
    for (image in turn.images) add(buildJsonObject {
        put("type", "image")
        put("source", buildJsonObject {
            put("type", "base64")
            put("media_type", sanitizeText(image.mimeType))
            put("data", sanitizeText(image.base64Data))
        })
    })
    add(textBlock(sanitizeText(turn.content)))
}
