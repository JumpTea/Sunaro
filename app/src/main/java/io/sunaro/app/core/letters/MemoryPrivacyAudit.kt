// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.core.evolution.LongTermFact
import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import io.sunaro.app.core.profile.UserProfileBase

internal data class PrivacyAuditFinding(
    val location: String,
    val detail: String
)

internal data class MemoryPrivacyReport(
    val healthy: Boolean,
    val totalMemories: Int,
    val manualCount: Int,
    val learnedCount: Int,
    val sharedCount: Int,
    val scopeCounts: Map<MemoryTaskScope, Int>,
    val profileEnabled: Boolean,
    val findings: List<PrivacyAuditFinding>,
    val boundaryNote: String
)

internal object MemoryPrivacyAudit {
    fun diagnose(
        memory: PartnerMemory,
        grant: LetterAccess,
        facts: List<LongTermFact>,
        sharingAllowed: Boolean,
        guidance: WorkGuidance = WorkGuidance(),
        profileBase: UserProfileBase = UserProfileBase()
    ): MemoryPrivacyReport {
        val findings = mutableListOf<PrivacyAuditFinding>()
        memory.saved.forEachIndexed { idx, entry ->
            val hits = OutboundPrivacyGateway.inspect(entry.text)
            if (hits.isNotEmpty()) {
                findings += PrivacyAuditFinding(
                    "已保存记忆 #${idx + 1}",
                    "检测到潜在敏感内容（${hits.joinToString("、") { it.label }}），建议修改或忘记。"
                )
            }
        }
        memory.suggestions.forEachIndexed { idx, entry ->
            val hits = OutboundPrivacyGateway.inspect(entry.text)
            if (hits.isNotEmpty()) {
                findings += PrivacyAuditFinding(
                    "待确认建议 #${idx + 1}",
                    "检测到潜在敏感内容（${hits.joinToString("、") { it.label }}），建议忽略。"
                )
            }
        }
        if (guidance.text.isNotBlank()) {
            val hits = OutboundPrivacyGateway.inspect(guidance.text)
            if (hits.isNotEmpty()) {
                findings += PrivacyAuditFinding(
                    "工作指令",
                    "检测到潜在敏感内容（${hits.joinToString("、") { it.label }}），建议清理。"
                )
            }
        }
        if (profileBase.enabled && profileBase.hasContent()) {
            profileBase.populatedFields().forEach { (label, value) ->
                val hits = OutboundPrivacyGateway.inspect(value)
                if (hits.isNotEmpty()) {
                    findings += PrivacyAuditFinding(
                        "全局画像 · $label",
                        "检测到潜在敏感内容（${hits.joinToString("、") { it.label }}），建议核对。"
                    )
                }
            }
        }

        val manualCount = memory.saved.count { it.resolvedSource() == MemorySource.MANUAL }
        val learnedCount = memory.saved.size - manualCount
        val eligibleFacts = if (sharingAllowed) facts.filter(PartnerMemory::eligible) else emptyList()
        val sharedCount = when {
            !memory.active(grant) -> 0
            memory.shareHome -> eligibleFacts.size
            else -> memory.linked(eligibleFacts).size
        }
        val scopeCounts = MemoryTaskScope.entries.associateWith { scope ->
            memory.saved.count { it.resolvedScope() == scope }
        }
        return MemoryPrivacyReport(
            healthy = findings.isEmpty(),
            totalMemories = memory.saved.size + sharedCount,
            manualCount = manualCount,
            learnedCount = learnedCount,
            sharedCount = sharedCount,
            scopeCounts = scopeCounts,
            profileEnabled = profileBase.enabled && profileBase.hasContent(),
            findings = findings,
            boundaryNote = NimMemoryAudit.BOUNDARY_NOTE
        )
    }

    fun exportMarkdown(report: MemoryPrivacyReport, audit: MemoryAudit): String = buildString {
        appendLine("# Nim 记忆与画像隐私体检报告")
        appendLine()
        appendLine("- 体检结论：${if (report.healthy) "健康（未发现敏感信息）" else "发现 ${report.findings.size} 项待核查"}")
        appendLine("- 记忆总数：${report.totalMemories} 条（手动 ${report.manualCount} · 学习/确认 ${report.learnedCount} · 主页共享 ${report.sharedCount}）")
        appendLine("- 全局画像底座：${if (report.profileEnabled) "已启用" else "未启用"}")
        appendLine("- 隔离边界：${report.boundaryNote}")
        appendLine()
        appendLine("## 按任务分类统计")
        MemoryTaskScope.entries.forEach { scope ->
            appendLine("- ${scope.label}：${report.scopeCounts[scope] ?: 0} 条")
        }
        if (report.findings.isNotEmpty()) {
            appendLine()
            appendLine("## 待核查项目")
            report.findings.forEach { finding ->
                appendLine("- **${finding.location}**：${finding.detail}")
            }
        }
        if (audit.items.isNotEmpty()) {
            appendLine()
            appendLine("## 当前生效记忆清单（已脱敏）")
            audit.items.forEach { item ->
                val safeText = OutboundPrivacyGateway.redact(item.text).text
                appendLine("- $safeText（${item.origin} · ${item.taskScope}）")
            }
        }
    }.trimEnd()
}
