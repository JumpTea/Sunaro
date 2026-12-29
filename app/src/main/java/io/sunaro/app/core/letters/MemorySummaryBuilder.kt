// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.R
import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import io.sunaro.app.core.profile.*
import io.sunaro.app.uiString

/** Display-only projection. It never accepts a mailbox, working instructions, model output or notes. */
internal data class MemorySummary(
    val profile: List<String>,
    val expression: List<String>,
    val collaboration: List<String>,
    val boundaries: List<String>
) {
    val empty get() = profile.isEmpty() && expression.isEmpty() && collaboration.isEmpty()
}

internal object MemorySummaryBuilder {
    private fun safe(value: String) = value.isNotBlank() && value.length <= 600 &&
        !HomeContinuity.privateContent(value) && OutboundPrivacyGateway.isSafe(value)

    fun build(
        base: UserProfileBase = UserProfileBase(),
        memory: PartnerMemory = PartnerMemory(),
        grant: LetterAccess = LetterAccess(),
        home: HomeExpression = HomeExpression(),
        nim: Boolean = false,
        sharing: Boolean = true
    ): MemorySummary {
        val profile = mutableListOf<String>()
        val style = mutableListOf<String>()
        val policy = base.sharePolicy
        val usable = base.enabled && base.isStructurallyValid() && base.hasContent()
        if (usable && (if (nim) policy.nim else policy.homeDefault)) {
            listOf(base.preferredName, base.roleHint, base.routineNote, base.timeZoneId).filterTo(profile, ::safe)
            language(base.language)?.let { profile += uiString(it) }
            schedule(base.schedulePreset)?.let { profile += uiString(it) }
            expression(base.expressionStyle)?.let { style += uiString(it) }
            if (safe(base.expressionNote)) style += base.expressionNote
        }
        if (!nim && home != HomeExpression()) {
            if (safe(home.instruction)) style += home.instruction
            val levels = home.normalized()
            if (levels.warmth != 3 || levels.detail != 3 || levels.structure != 3)
                style += uiString(R.string.ui_cap_summary_levels, levels.warmth, levels.detail, levels.structure)
        }
        val active = memory.enabled && memory.active(grant)
        val preferences = when {
            !active -> emptyList()
            !nim -> if (sharing && grant.crossLookup) memory.homePreferences(grant) else emptyList()
            else -> memory.saved.filter {
                !it.suggested && (it.source.isEmpty() || MemorySource.fromKey(it.source) in
                    setOf(MemorySource.MANUAL, MemorySource.REVIEWED, MemorySource.EDITED_LEARNED))
            }.map { it.text }
        }.filter(::safe).distinct()

        val recipients = buildList {
            if (!usable) return@buildList
            if (policy.homeDefault) add(uiString(R.string.ui_cap_home_ai))
            if (policy.nim) add(uiString(R.string.ui_cap_nim))
            if (policy.whale) add(uiString(R.string.ui_cap_surface_whale))
            if (policy.nativeExtra && policy.includedNativeIds.isNotEmpty()) add(uiString(R.string.ui_cap_surface_extra))
            if (policy.characterCard && policy.includedCardIds.isNotEmpty()) add(uiString(R.string.ui_cap_surface_card))
        }
        val boundaries = buildList {
            add(uiString(R.string.ui_cap_summary_access, recipients.joinToString(" · ").ifBlank { uiString(R.string.ui_cap_none) }))
            add(uiString(if (active && sharing && grant.crossLookup && memory.shareWithHome) R.string.ui_cap_summary_shared else R.string.ui_cap_summary_private))
            if (active && sharing && grant.crossLookup && (memory.shareHome || memory.links.isNotEmpty()))
                add(uiString(R.string.ui_cap_summary_inbound))
            add(uiString(R.string.ui_cap_summary_nosync))
        }
        return MemorySummary(profile, style, preferences, boundaries)
    }

    private fun language(value: ProfileLanguage) = when (value) {
        ProfileLanguage.UNSPECIFIED -> null
        ProfileLanguage.ZH_CN -> R.string.ui_cap_lang_zh
        ProfileLanguage.ZH_TW -> R.string.ui_cap_lang_tw
        ProfileLanguage.EN -> R.string.ui_cap_lang_en
        ProfileLanguage.JA -> R.string.ui_cap_lang_ja
        ProfileLanguage.BILINGUAL_ZH_EN -> R.string.ui_cap_lang_both
    }

    private fun expression(value: ProfileStyle) = when (value) {
        ProfileStyle.UNSPECIFIED -> null
        ProfileStyle.CONCISE -> R.string.ui_cap_style_concise
        ProfileStyle.BALANCED -> R.string.ui_cap_style_balanced
        ProfileStyle.DETAILED -> R.string.ui_cap_style_detailed
        ProfileStyle.GENTLE -> R.string.ui_cap_style_gentle
    }

    private fun schedule(value: ProfileSchedulePreset) = when (value) {
        ProfileSchedulePreset.UNSPECIFIED -> null
        ProfileSchedulePreset.EARLY_BIRD -> R.string.ui_cap_schedule_early
        ProfileSchedulePreset.STANDARD -> R.string.ui_cap_schedule_standard
        ProfileSchedulePreset.NIGHT_OWL -> R.string.ui_cap_schedule_late
        ProfileSchedulePreset.SHIFT_FLEX -> R.string.ui_cap_schedule_flex
    }
}
