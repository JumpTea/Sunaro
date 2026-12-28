// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import io.sunaro.app.core.brain.CharacterCards
import io.sunaro.app.core.brain.LocalCardPack
import io.sunaro.app.core.brain.LocalCardPackArchive
import io.sunaro.app.core.brain.SkillPackEntry
import io.sunaro.app.core.brain.normalizedLabel
import io.sunaro.app.core.store.JsonStore
import kotlinx.serialization.builtins.serializer
import java.util.Base64

/** The pack panel and local skill picker share this encrypted library. No automatic registration. */
internal class LocalPackLibrary(private val cards: CharacterCards, private val store: JsonStore) {
    private val file = "local-skill-descriptions"

    fun readSkills(): List<SkillPackEntry> {
        if (!store.exists(file)) return emptyList()
        val encoded = requireNotNull(store.read(file, String.serializer()))
        val bytes = requireNotNull(store.historyCipher).open(file, Base64.getDecoder().decode(encoded))
        return LocalCardPackArchive.import(bytes.decodeToString(throwOnInvalidSequence = true)).getOrThrow().skills
    }

    private fun saveSkills(skills: List<SkillPackEntry>): Boolean {
        val json = LocalCardPackArchive.export("本机技能描述", emptyList(), skills)
        val sealed = requireNotNull(store.historyCipher).seal(file, json.toByteArray())
        return store.write(file, String.serializer(), Base64.getEncoder().encodeToString(sealed))
    }

    /** Recheck against the live library. Never overwrite a name, reuse an ID or activate a card. */
    fun addReviewed(pack: LocalCardPack): Boolean = synchronized(cards) {
        val existing = cards.entries.value
        val skills = if (pack.skills.isEmpty()) emptyList() else readSkills()
        val combined = skills + pack.skills
        val names = (existing + pack.cards).map { normalizedLabel(it.name) }
        if (names.size > 32 || names.distinct().size != names.size || combined.size > 32 ||
            combined.distinctBy { normalizedLabel(it.name) }.size != combined.size) return false
        // Each repository add is independently durable. A retry skips any completed entries.
        for (draft in pack.drafts()) if (cards.add(draft) == null) return false
        pack.skills.isEmpty() || saveSkills(combined)
    }
}
