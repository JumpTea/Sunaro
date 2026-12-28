// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.security.MessageDigest

@Serializable
internal data class SkillPackEntry(
    val id: String,
    val name: String,
    val description: String,
    val promptTemplate: String
)

@Serializable
internal data class LocalCardPack(
    val schemaVersion: Int = CURRENT_VERSION,
    val packName: String,
    val cards: List<CharacterCard> = emptyList(),
    val skills: List<SkillPackEntry> = emptyList(),
    val checksum: String = ""
) {
    fun drafts() = cards.map { CardDraft(it.name, it.character, it.greeting) }

    companion object {
        const val CURRENT_VERSION = 1
    }
}

/**
 * Local-first portable archive for character cards and declarative skill packs.
 * Verifies schema version and SHA-256 checksum on import, re-validates every card via
 * [CardImport.validate], and scrubs sensitive text so imported packs can never leak secrets
 * or grant tool permissions.
 */
internal object LocalCardPackArchive {
    const val MAX_BYTES = 1_048_576
    private val json = Json {
        ignoreUnknownKeys = false
        encodeDefaults = true
        isLenient = false
    }

    private fun computeChecksum(pack: LocalCardPack): String {
        val canonical = pack.copy(checksum = "")
        val bytes = json.encodeToString(LocalCardPack.serializer(), canonical).toByteArray(Charsets.UTF_8)
        return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }

    // JSON decoders may silently retain only the last value of a duplicate key. Count the
    // field delimiters in the already decoded, bounded document, ignoring colons in strings.
    private fun checkSchema(raw: String) {
        val root = json.parseToJsonElement(raw).jsonObject
        require(root["schemaVersion"] == JsonPrimitive(LocalCardPack.CURRENT_VERSION))
        val fields = root.size + listOf("cards", "skills").sumOf { key ->
            root[key]?.jsonArray?.sumOf { it.jsonObject.size } ?: 0
        }
        var quoted = false
        var escaped = false
        var count = 0
        for (ch in raw) when {
            escaped -> escaped = false
            quoted && ch == '\\' -> escaped = true
            ch == '"' -> quoted = !quoted
            !quoted && ch == ':' -> count++
        }
        require(count == fields)
    }

    // The wire IDs are scoped to this file. Never transfer local identity, portraits or preferences.
    private fun descriptive(pack: LocalCardPack): LocalCardPack {
        require(pack.cards.size <= 32 && pack.skills.size <= 32 && (pack.cards.isNotEmpty() || pack.skills.isNotEmpty()))
        fun clean(text: String) = OutboundPrivacyGateway.redact(text).text
        fun label(text: String) = clean(text).trim().also {
            require(it.length in 1..60 && it.none(Char::isISOControl))
        }
        val cards = pack.cards.mapIndexed { index, card ->
            val draft = CardDraft(clean(card.name), clean(card.character), clean(card.greeting))
            CardImport.validate(draft)
            CharacterCard("card-$index", draft.name, draft.character, draft.greeting)
        }
        val skills = pack.skills.mapIndexed { index, skill ->
            require(skill.id.isNotBlank() && skill.description.length <= 240 && skill.promptTemplate.length <= 2000)
            SkillPackEntry("skill-$index", label(skill.name), clean(skill.description), clean(skill.promptTemplate))
                .also { require(it.promptTemplate.isNotBlank() && it.description.length <= 240 && it.promptTemplate.length <= 2000) }
        }
        require(cards.distinctBy { normalizedLabel(it.name) }.size == cards.size)
        require(skills.distinctBy { normalizedLabel(it.name) }.size == skills.size)
        return pack.copy(packName = label(pack.packName), cards = cards, skills = skills)
    }

    fun export(packName: String, cards: List<CharacterCard>, skills: List<SkillPackEntry> = emptyList()): String {
        val unsigned = descriptive(LocalCardPack(packName = packName.ifBlank { "Sunaro 本地卡包" }, cards = cards, skills = skills))
        return json.encodeToString(LocalCardPack.serializer(), unsigned.copy(checksum = computeChecksum(unsigned)))
            .also { require(it.toByteArray().size <= MAX_BYTES) }
    }

    fun import(rawJson: String): Result<LocalCardPack> = runCatching {
        require(rawJson.length in 2..MAX_BYTES && rawJson.encodeToByteArray(throwOnInvalidSequence = true).size <= MAX_BYTES)
        val decoded = json.decodeFromString(LocalCardPack.serializer(), rawJson)
        require(decoded.schemaVersion == LocalCardPack.CURRENT_VERSION) { "不支持的卡包版本" }
        require(decoded.cards.size <= 32 && decoded.skills.size <= 32)
        checkSchema(rawJson)
        val expected = computeChecksum(decoded)
        require(
            decoded.checksum.length == 64 && MessageDigest.isEqual(
                expected.toByteArray(Charsets.UTF_8),
                decoded.checksum.lowercase().toByteArray(Charsets.UTF_8)
            )
        ) { "卡包校验和不匹配，可能已被篡改" }
        require(decoded.cards.all { it.id.isNotBlank() })
        decoded.drafts().forEach(CardImport::validate)
        descriptive(decoded)
    }
}
