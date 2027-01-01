// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.core.evolution.LongTermFact
import io.sunaro.app.core.profile.ProfileSurface
import io.sunaro.app.core.profile.UserProfileBase

internal data class ProfileBaseAuditView(
    val enabled: Boolean,
    val activeForNim: Boolean,
    val fields: List<Pair<String, String>>,
    val activeSurfaceLabels: List<String>
)

internal data class MemoryAuditItem(
    val id: String,
    val text: String,
    val origin: String,
    val taskScope: String,
    val shared: Boolean,
    val pendingReview: Boolean = false,
    val activeInContext: Boolean = false,
    val shareLink: MemoryLink? = null
)

internal data class MemoryAudit(
    val active: Boolean,
    val enabled: Boolean,
    val learning: Boolean,
    val sharingAllowed: Boolean,
    val shareHome: Boolean,
    val guidanceText: String?,
    val guidanceDraftOnly: Boolean,
    val items: List<MemoryAuditItem>,
    val pendingSuggestions: List<MemoryAuditItem>,
    val boundaryNote: String,
    val profileBase: ProfileBaseAuditView? = null
)

internal object NimMemoryAudit {
    val BOUNDARY_NOTE get() = io.sunaro.app.uiString(io.sunaro.app.R.string.ui_cap_cross_boundary)

    fun factOriginLabel(fact: LongTermFact): String = when (fact.sourceScope) {
        "USER" -> "来自主页共享 · 个人设定"
        "MAIN" -> "来自主页共享 · 对话偏好"
        else -> "来自主页共享"
    }

    fun inspect(
        memory: PartnerMemory,
        grant: LetterAccess,
        facts: List<LongTermFact>,
        sharingAllowed: Boolean,
        workGuidance: WorkGuidance = WorkGuidance(),
        context: String = "",
        profileBase: UserProfileBase = UserProfileBase()
    ): MemoryAudit {
        val profileView = if (profileBase.enabled && profileBase.isStructurallyValid() && profileBase.hasContent()) {
            val activeForNim = grant.enabled && grant.cloudSince > 0 && grant.destination.isNotBlank() &&
                profileBase.renderFor(ProfileSurface.NIM).isNotBlank()
            ProfileBaseAuditView(
                enabled = true,
                activeForNim = activeForNim,
                fields = if (activeForNim) profileBase.populatedFields() else emptyList(),
                activeSurfaceLabels = if (activeForNim) profileBase.activeSurfaceLabels() else emptyList()
            )
        } else null
        val eligibleFacts = if (sharingAllowed) facts.filter(PartnerMemory::eligible) else emptyList()
        if (!memory.active(grant)) {
            val draftText = workGuidance.text.takeIf { it.isNotBlank() && workGuidance.draft }
            return MemoryAudit(
                active = false,
                enabled = false,
                learning = false,
                sharingAllowed = sharingAllowed,
                shareHome = false,
                guidanceText = draftText,
                guidanceDraftOnly = draftText != null,
                items = emptyList(),
                pendingSuggestions = emptyList(),
                boundaryNote = BOUNDARY_NOTE,
                profileBase = profileView
            )
        }
        val selected = if (context.isNotBlank()) memory.select(context, eligibleFacts).toSet() else emptySet()
        val ownItems = memory.saved
            .filter { it.text.isNotBlank() && !LetterPolicy.sensitive(it.text) }
            .map { entry ->
                MemoryAuditItem(
                    id = entry.id,
                    text = entry.text,
                    origin = entry.resolvedSource().label,
                    taskScope = entry.resolvedScope().label,
                    shared = false,
                    activeInContext = entry.text in selected
                )
            }
        val sharedPairs = if (memory.shareHome) {
            eligibleFacts.map { MemoryLink.of(it) to it }
        } else {
            memory.linked(eligibleFacts)
        }
        val sharedItems = sharedPairs.map { (link, fact) ->
            MemoryAuditItem(
                id = fact.id,
                text = fact.summary,
                origin = factOriginLabel(fact),
                taskScope = MemoryTaskScope.infer(fact.summary).label,
                shared = true,
                activeInContext = fact.summary in selected,
                shareLink = link
            )
        }
        val pending = memory.suggestions
            .filter { it.text.isNotBlank() && !LetterPolicy.sensitive(it.text) }
            .map { entry ->
                MemoryAuditItem(
                    id = entry.id,
                    text = entry.text,
                    origin = entry.resolvedSource().label,
                    taskScope = entry.resolvedScope().label,
                    shared = false,
                    pendingReview = true
                )
            }
        val approvedGuidance = workGuidance.text.takeIf { workGuidance.approved(grant) }
        return MemoryAudit(
            active = true,
            enabled = memory.enabled,
            learning = memory.learning,
            sharingAllowed = sharingAllowed,
            shareHome = memory.shareHome && sharingAllowed,
            guidanceText = approvedGuidance,
            guidanceDraftOnly = false,
            items = ownItems + sharedItems,
            pendingSuggestions = pending,
            boundaryNote = BOUNDARY_NOTE,
            profileBase = profileView
        )
    }

    // The management panel can inspect authorized links. An unqualified memory question stays in Nim.
    fun formatExplanation(source: MemoryAudit): String {
        val audit = source.copy(items = source.items.filterNot { it.shared })
        val basePrefix = audit.profileBase?.takeIf { it.enabled }?.let { view ->
            buildString {
                append("全局用户画像底座（仅个人基础设定 · 仅由你手动维护，不含对话或任务记忆）")
                if (!view.activeForNim) {
                    append("\n• 当前未向 Nim 共享")
                } else {
                    view.fields.forEach { (label, value) ->
                        append("\n• $label：$value")
                    }
                    if (view.activeSurfaceLabels.isNotEmpty()) {
                        append("\n共享范围：${view.activeSurfaceLabels.joinToString("、")}")
                    }
                }
                append("\n\nNim 专属隔离记忆\n")
            }
        }.orEmpty()
        if (!audit.active) {
            return basePrefix + buildString {
                append("Nim 专属长期记忆尚未启用（需在设置中授权模型）。")
                if (audit.guidanceDraftOnly && audit.guidanceText != null) {
                    append("\n• 本地草稿指令：${audit.guidanceText}（尚未授权发送）")
                }
                append("\n${audit.boundaryNote}\n你可以说「管理记忆」查看设置。")
            }
        }
        if (!audit.enabled) {
            return basePrefix + "Nim 长期记忆已暂停使用（已存 ${audit.items.size} 条，当前不参与回复）。\n" +
                "${audit.boundaryNote}\n你可以说「管理记忆」重新开启、修改或忘记。"
        }
        if (audit.items.isEmpty() && audit.guidanceText == null && audit.pendingSuggestions.isEmpty()) {
            return basePrefix + "Nim 当前还没有保存长期记忆。\n${audit.boundaryNote}\n" +
                "你可以说「管理记忆」手动添加，或开启自动学习偏好。"
        }
        val sharingTag = when {
            audit.shareHome -> " · 已开启主页偏好共享"
            else -> ""
        }
        return basePrefix + buildString {
            append("Nim 当前记住的内容（共 ${audit.items.size} 条$sharingTag）")
            if (audit.guidanceText != null) {
                append("\n• 工作指令：${audit.guidanceText}")
                append("\n  来源：来自手动确认 · 用于：全部 Nim 任务")
            }
            audit.items.take(16).forEach { item ->
                append("\n• ${item.text}")
                append("\n  来源：${item.origin} · 用于：${item.taskScope}")
            }
            if (audit.pendingSuggestions.isNotEmpty()) {
                append("\n另有 ${audit.pendingSuggestions.size} 条待确认学习建议，可在「管理记忆」核对或忽略。")
            }
            append("\n${audit.boundaryNote}")
            append("\n你可以说「管理记忆」修改或忘记，或说「撤销记忆共享」停止主页与 Nim 互调上下文。")
        }
    }
}

internal enum class NimMemoryCommand {
    EXPLAIN,
    MANAGE,
    REVOKE_SHARING;

    companion object {
        private val reject = Regex("别|不要|不用|不想|如何|怎么|为什么|密码|账号|token", RegexOption.IGNORE_CASE)
        private val revokeSet = setOf(
            "撤销记忆共享", "撤销全部记忆共享", "停止共享记忆", "停止记忆共享",
            "取消记忆共享", "撤销主页记忆共享", "不再共享主页记忆"
        )
        private val explainSet = setOf(
            "你记住了什么", "你记得什么", "你记住了哪些", "你记住了哪些偏好",
            "你记住了哪些记忆", "查看记忆", "查看Nim记忆", "查看nim记忆",
            "我的记忆", "记忆来自哪里", "这些记忆来自哪里", "记忆用在哪里",
            "这些记忆用在哪里", "记忆说明"
        )
        private val manageSet = setOf(
            "管理记忆", "打开记忆", "修改记忆", "忘记记忆",
            "管理Nim记忆", "管理nim记忆", "编辑记忆"
        )

        fun parse(raw: String): NimMemoryCommand? {
            val cleaned = raw.trim()
                .trimEnd('？', '?', '。', '！', '!')
                .removePrefix("请").trim()
                .removePrefix("帮我").trim()
            if (cleaned.isEmpty()) return null
            if (raw.length <= 100 && !raw.any(Char::isISOControl)) {
                when (cleaned.lowercase().removePrefix("please ").removeSuffix(".")) {
                    "what do you remember", "what do you remember about me", "show memories", "my memories" -> return EXPLAIN
                    "manage memory", "manage memories", "open memory" -> return MANAGE
                    "revoke memory sharing", "stop sharing memory", "stop sharing memories" ->
                        return REVOKE_SHARING.takeUnless { '?' in raw || '？' in raw }
                }
            }
            if (cleaned in revokeSet) return REVOKE_SHARING
            if (reject.containsMatchIn(cleaned)) return null
            return when (cleaned) {
                in explainSet -> EXPLAIN
                in manageSet -> MANAGE
                else -> null
            }
        }
    }
}
