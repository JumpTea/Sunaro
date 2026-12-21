// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.world

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.InputStream
import java.nio.charset.CharacterCodingException

@Serializable
data class HomeTemplate(val version: Int, val title: String, val operation: LampOperation) {
    init {
        require(version == 1 && title.length in 1..24 && title.isNotBlank())
        var offset = 0
        while (offset < title.length) {
            val code = title.codePointAt(offset)
            val type = Character.getType(code)
            require(!Character.isISOControl(code) && type != Character.FORMAT.toInt() &&
                type != Character.SURROGATE.toInt() && type != Character.LINE_SEPARATOR.toInt() &&
                type != Character.PARAGRAPH_SEPARATOR.toInt())
            offset += Character.charCount(code)
        }
    }

    fun export() = Json.encodeToString(serializer(), this)

    companion object {
        fun read(input: InputStream): HomeTemplate? {
            val bytes = ByteArray(2049)
            var size = 0
            while (size < bytes.size) {
                val count = input.read(bytes, size, bytes.size - size)
                if (count < 0) return try {
                    parse(bytes.decodeToString(0, size, throwOnInvalidSequence = true))
                } catch (_: CharacterCodingException) {
                    null
                }
                if (count == 0) return null
                size += count
            }
            return null
        }

        fun parse(raw: String): HomeTemplate? {
            if (raw.length > 512 || !hasThreeFields(raw)) return null
            return runCatching {
                val fields = Json.parseToJsonElement(raw).jsonObject
                require(fields.size == 3 && fields["version"] == JsonPrimitive(1))
                require(fields.getValue("title").jsonPrimitive.isString)
                require(fields.getValue("operation").jsonPrimitive.isString)
                Json.decodeFromJsonElement(serializer(), fields)
            }.getOrNull()
        }

        // JsonObject collapses repeated keys. A v1 template has exactly three scalar fields.
        private fun hasThreeFields(raw: String): Boolean {
            var quoted = false
            var escaped = false
            var separators = 0
            for (char in raw) {
                when {
                    escaped -> escaped = false
                    quoted && char == '\\' -> escaped = true
                    char == '"' -> quoted = !quoted
                    !quoted && char == ':' -> separators++
                    !quoted && char in "[]" -> return false
                }
            }
            return !quoted && separators == 3
        }
    }
}

/** A confirmed action is valid once, only for the exact template and lamp shown together. */
internal class LampSelection(val template: HomeTemplate, val lamp: PhysicalNode) {
    private var pending = true

    @Synchronized
    fun cancel() {
        pending = false
    }

    @Synchronized
    fun consume(current: HomeTemplate?, nodes: List<PhysicalNode>, refreshing: Boolean): Pair<PhysicalNode, String>? {
        if (!pending) return null
        pending = false
        if (refreshing || current != template || !lamp.isAvailableLamp() || lamp.id.isBlank()) return null
        val live = nodes.singleOrNull { it.adapterId == lamp.adapterId && it.id == lamp.id }
        return if (live == lamp) lamp to template.operation.verb else null
    }
}
