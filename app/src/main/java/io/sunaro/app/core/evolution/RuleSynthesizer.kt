// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.evolution

import io.sunaro.app.core.actuator.ActuatorHub
import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.BrainPurpose
import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.ChatTurn
import io.sunaro.app.core.brain.Persona
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.reflex.RuleOrigin
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.JsonExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
private data class SynthesizedProposalDraft(
    val title: String = "",
    val rationale: String = "",
    val patches: List<RulePatch> = emptyList()
)

/**
 * Generates declarative JSON rule patch proposals via [BrainRouter] (or offline mimic demo)
 * and submits them to [RuleBook.propose] where user confirmation is mandatory before activation.
 */
class RuleSynthesizer(
    private val bus: SignalBus,
    private val habitLog: HabitLogStore,
    private val actuators: ActuatorHub,
    private val tuner: AdaptiveTuner,
    private val ruleBook: RuleBook,
    private val router: BrainRouter,
    private val allowCloud: () -> Boolean = { false }
) {
    suspend fun synthesize(): Result<RuleProposal> {
        if (!allowCloud()) return Result.failure(IllegalStateException("请先在记忆与规则中允许云端规则提案"))

        val prompt = buildString {
            appendLine("可用信号 Topic 与核心指标：")
            appendLine("- ${Topics.HW_BATTERY}: level (0..100), tempC (°C), charging (0|1)")
            appendLine("- ${Topics.HW_SENSOR}: lux (环境光), near (0|1), faceDown (0|1)")
            appendLine("- ${Topics.HW_AUDIO_ROUTE}: connected (0|1) [requireTag: kind=bt_audio]")
            appendLine("- ${Topics.WORLD_NFC_TAG}: tags.tagId (NFC 标签ID)")
            appendLine()
            appendLine("可用 L1 公开执行器（禁止引用未列出的执行器）：")
            actuators.list(includeL2 = false).forEach { info ->
                appendLine("- ${info.id} (${info.title}, ready=${info.available})")
            }
            appendLine("常用动作示例：l1.comfort (warm/dim/reset), l1.dnd (priority/alarms/off), l1.volume (mute/restore/set), l1.media (play_pause/pause), l1.haptics (tick), l1.notice (say)")
            appendLine()

            val habitText = habitLog.formatForPrompt(35)
            appendLine("近期脱敏行为日志：")
            if (habitText.isNotEmpty()) {
                appendLine(habitText)
            } else {
                appendLine("暂无可分享的行为摘要。")
            }

            val freqSummary = habitLog.slotFrequencySummary()
            if (freqSummary.isNotEmpty()) {
                appendLine()
                appendLine("高频时段模式统计：")
                appendLine(freqSummary)
            }

            appendLine()
            appendLine("当前已有规则（含实时自适应阈值）：")
            val existingRules = ruleBook.state.value.rules.joinToString("\n") { r ->
                val live = tuner.value(r.condition.tunedParam, r.condition.threshold)
                "${r.id} [${r.state}] topic=${r.topic} ${r.condition.key} ${r.condition.op} $live (base=${r.condition.threshold})"
            }.ifBlank { "(无已有规则)" }
            appendLine(existingRules)
        }

        val request = BrainRequest(
            turns = listOf(
                ChatTurn(ChatRole.SYSTEM, Persona.RULE_SYNTHESIS_SYSTEM_PROMPT),
                ChatTurn(ChatRole.USER, prompt)
            ),
            purpose = BrainPurpose.RULE_SYNTHESIS
        )

        val raw: String = try {
            router.complete(request).getOrElse { return Result.failure(it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (err: Throwable) {
            return Result.failure(err)
        }
        val jsonBlock = JsonExtractor.extractFirstObject(raw)
            ?: return Result.failure(IllegalStateException("未能从响应中解析出 JSON 提案块"))

        val draft = runCatching {
            CoreJson.decodeFromString(SynthesizedProposalDraft.serializer(), jsonBlock)
        }.getOrElse { err ->
            if (err is CancellationException) throw err
            return Result.failure(IllegalStateException("提案 JSON 解析失败: ${err.message}"))
        }

        if (!allowCloud()) return Result.failure(IllegalStateException("已撤回云端提案授权"))
        // Re-read the L1 allow-list after the suspend point so actuator changes during the
        // cloud call cannot leave a stale whitelist in effect.
        val allowedL1Targets = actuators.list(includeL2 = false).map { it.id }.toSet()
        val normalizedPatches = mutableListOf<RulePatch>()
        for (patch in draft.patches) {
            when (patch.op) {
                PatchOp.ADD, PatchOp.MODIFY -> {
                    val rule = patch.rule
                        ?: return Result.failure(IllegalStateException("生成的规则提案包含无效的规则补丁"))
                    val validActions = rule.actions.filter { act ->
                        act.target in allowedL1Targets && !act.target.startsWith("world:")
                    }
                    if (validActions.isEmpty()) {
                        return Result.failure(IllegalStateException("生成的规则提案不包含有效的 L1 可执行补丁"))
                    }
                    normalizedPatches += patch.copy(
                        rule = rule.copy(actions = validActions, origin = RuleOrigin.EMERGED)
                    )
                }
                PatchOp.DORMANT, PatchOp.WAKE -> {
                    if (patch.ruleId.isBlank()) {
                        return Result.failure(IllegalStateException("生成的规则提案包含无效的规则补丁"))
                    }
                    normalizedPatches += patch
                }
            }
        }
        if (normalizedPatches.isEmpty()) {
            return Result.failure(IllegalStateException("生成的规则提案不包含有效的 L1 可执行补丁"))
        }

        val proposal = RuleProposal(
            id = "prop_${UUID.randomUUID()}",
            title = draft.title.safeSingleLine(MAX_TITLE_LENGTH).ifBlank { "自涌现规则提案" },
            rationale = draft.rationale.safeSingleLine(MAX_RATIONALE_LENGTH)
                .ifBlank { "基于近期设备与交互行为生成的自适应建议" },
            patches = normalizedPatches,
            origin = RuleOrigin.EMERGED,
            status = ProposalStatus.PENDING
        )
        return ruleBook.propose(proposal)
    }

    suspend fun synthesizeIfEligible(): Result<RuleProposal>? {
        if (!allowCloud() || router.mode.value != BrainMode.CLOUD) return null
        val pendingCount = ruleBook.state.value.proposals.count { it.status == ProposalStatus.PENDING }
        if (!habitLog.shouldAutoSynthesize(pendingCount)) return null
        val result = synthesize()
        if (result.isSuccess) {
            habitLog.markAutoSynthesized()
        }
        return result
    }

    private companion object {
        const val MAX_TITLE_LENGTH = 160
        const val MAX_RATIONALE_LENGTH = 1000
    }
}
