// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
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
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = false
    }

    private fun computeChecksum(pack: LocalCardPack): String {
        val canonical = pack.copy(checksum = "")
        val bytes = json.encodeToString(LocalCardPack.serializer(), canonical).toByteArray(Charsets.UTF_8)
        return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }

    fun export(packName: String, cards: List<CharacterCard>, skills: List<SkillPackEntry> = emptyList()): String {
        val cleanName = packName.trim().take(60).ifBlank { "Sunaro 本地卡包" }
        val sanitizedCards = cards.map { card ->
            card.copy(
                name = OutboundPrivacyGateway.redact(card.name).text,
                character = OutboundPrivacyGateway.redact(card.character).text,
                greeting = OutboundPrivacyGateway.redact(card.greeting).text,
                note = ""
            )
        }
        val sanitizedSkills = skills.map { skill ->
            skill.copy(
                name = OutboundPrivacyGateway.redact(skill.name).text.take(60),
                description = OutboundPrivacyGateway.redact(skill.description).text.take(240),
                promptTemplate = OutboundPrivacyGateway.redact(skill.promptTemplate).text.take(2000)
            )
        }
        val unsigned = LocalCardPack(
            schemaVersion = LocalCardPack.CURRENT_VERSION,
            packName = cleanName,
            cards = sanitizedCards,
            skills = sanitizedSkills,
            checksum = ""
        )
        return json.encodeToString(LocalCardPack.serializer(), unsigned.copy(checksum = computeChecksum(unsigned)))
    }

    fun import(rawJson: String): Result<LocalCardPack> = runCatching {
        require(rawJson.length in 2..1_048_576) { "卡包大小超出限制" }
        val decoded = json.decodeFromString(LocalCardPack.serializer(), rawJson)
        require(decoded.schemaVersion == LocalCardPack.CURRENT_VERSION) {
            "不支持的卡包版本：${decoded.schemaVersion}"
        }
        val expected = computeChecksum(decoded)
        require(
            decoded.checksum.length == 64 && MessageDigest.isEqual(
                expected.toByteArray(Charsets.UTF_8),
                decoded.checksum.lowercase().toByteArray(Charsets.UTF_8)
            )
        ) { "卡包校验和不匹配，可能已被篡改" }
        require(decoded.cards.size <= 32 && decoded.skills.size <= 32) { "卡包条目数量超出限制" }
        decoded.cards.forEach { card ->
            CardImport.validate(CardDraft(card.name, card.character, card.greeting))
        }
        decoded.skills.forEach { skill ->
            require(skill.id.isNotBlank() && skill.name.isNotBlank() && skill.promptTemplate.isNotBlank()) {
                "技能包条目不完整"
            }
        }
        // Strip local notes so imported packs remain strictly descriptive and permission-free.
        decoded.copy(cards = decoded.cards.map { it.copy(note = "") })
    }
}
