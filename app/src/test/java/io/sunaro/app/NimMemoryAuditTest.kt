// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.brain.BrainConfig
import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.BrainProvider
import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.MimicBrain
import io.sunaro.app.core.evolution.LongTermFact
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.letters.LetterAccess
import io.sunaro.app.core.letters.LetterBox
import io.sunaro.app.core.letters.LetterTarget
import io.sunaro.app.core.letters.MailDelivery
import io.sunaro.app.core.letters.MemoryLink
import io.sunaro.app.core.letters.MemorySource
import io.sunaro.app.core.letters.MemoryTaskScope
import io.sunaro.app.core.letters.NimMemory
import io.sunaro.app.core.letters.NimMemoryAudit
import io.sunaro.app.core.letters.NimMemoryCommand
import io.sunaro.app.core.letters.PartnerMemory
import io.sunaro.app.core.letters.WorkGuidance
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class NimMemoryAuditTest {

    private val grant = LetterAccess(since = 10L, destination = "svc", cloudSince = 20L, independentChat = true)
    private val baseBook = PartnerMemory(since = 20L, destination = "svc", learning = true, enabled = true)

    @Test
    fun provenanceAndTaskScopeTrackLifecycleAndLegacyJson() {
        val m1 = requireNotNull(baseBook.store("邮件回复先给结论", 21L))
        val manual = m1.saved.single()
        assertEquals(MemorySource.MANUAL, manual.resolvedSource())
        assertEquals(MemoryTaskScope.MAIL, manual.resolvedScope())

        val m2 = m1.learn("我偏好日程提醒提前十五分钟", 22L)
        val learned = m2.saved.first()
        assertEquals(MemorySource.LEARNED, learned.resolvedSource())
        assertEquals(MemoryTaskScope.AGENDA, learned.resolvedScope())

        val editedLearned = requireNotNull(
            m2.store("请提前十五分钟提醒会议", 23L, original = learned, taskScope = MemoryTaskScope.RESEARCH.key)
        )
        assertEquals(MemorySource.EDITED_LEARNED, editedLearned.saved.first().resolvedSource())
        assertEquals(MemoryTaskScope.RESEARCH, editedLearned.saved.first().resolvedScope())

        val editedManual = requireNotNull(
            editedLearned.store("邮件回复简短清晰", 24L, original = manual, taskScope = MemoryTaskScope.GENERAL.key)
        )
        assertEquals(MemorySource.MANUAL, editedManual.saved.first().resolvedSource())
        assertEquals(MemoryTaskScope.GENERAL, editedManual.saved.first().resolvedScope())

        val conflictBook = requireNotNull(baseBook.store("我喜欢骑车", 21L))
            .learn("我不喜欢骑车", 22L)
        val pending = conflictBook.suggestions.single()
        val replaced = conflictBook.conflicts(pending.text, pending)
        val reviewed = requireNotNull(conflictBook.store(pending.text, 23L, original = pending, replace = replaced))
        assertEquals(MemorySource.REVIEWED, reviewed.saved.single().resolvedSource())

        // Legacy JSON without source/taskScope must decode cleanly.
        val legacyManual = CoreJson.decodeFromString(
            NimMemory.serializer(),
            """{"text":"研究项目先列来源","savedAt":10,"id":"old-1","suggested":false}"""
        )
        assertEquals(MemorySource.MANUAL, legacyManual.resolvedSource())
        assertEquals(MemoryTaskScope.RESEARCH, legacyManual.resolvedScope())

        val legacyLearned = CoreJson.decodeFromString(
            NimMemory.serializer(),
            """{"text":"我喜欢简短回复","savedAt":11,"id":"old-2","suggested":true}"""
        )
        assertEquals(MemorySource.LEARNED, legacyLearned.resolvedSource())
        assertEquals(MemoryTaskScope.GENERAL, legacyLearned.resolvedScope())
    }

    @Test
    fun auditExplainsOriginScopeAndStrictlyIsolatesNonNimPersonas() {
        val mem = requireNotNull(baseBook.store("邮件回复先给结论", 21L, taskScope = MemoryTaskScope.MAIL.key))
            .learn("我偏好日程提醒提前十五分钟", 22L)
            .copy(shareHome = true)
        val guidance = requireNotNull(WorkGuidance().edit("工作日早晨先列重点", grant, authorize = true))
        val facts = listOf(
            LongTermFact("f-user", "preference", "周末上午不排会", sourceScope = "USER", updatedAt = 100L),
            LongTermFact("f-main", "偏好", "回复语气保持克制", sourceScope = "MAIN", updatedAt = 101L),
            LongTermFact("f-native", "preference", "独立AI私密偏好", sourceScope = "NATIVE", updatedAt = 102L),
            LongTermFact("f-card", "preference", "角色卡私密偏好", sourceScope = "CARD", updatedAt = 103L),
            LongTermFact("f-whale", "preference", "大肥鱼私密偏好", sourceScope = "WHALE", updatedAt = 104L),
            LongTermFact("f-note", "preference", "笔记本私密内容", sourceScope = "NOTEBOOK", updatedAt = 105L),
            LongTermFact("f-temp", "preference", "临时会话内容", sourceScope = "TEMPORARY", updatedAt = 106L),
            LongTermFact("f-cross", "preference", "跨页混合摘要", sourceScope = "CROSS_SCOPE", updatedAt = 107L)
        )

        val audit = NimMemoryAudit.inspect(mem, grant, facts, sharingAllowed = true, workGuidance = guidance)
        assertTrue(audit.active && audit.enabled && audit.shareHome)
        val text = NimMemoryAudit.formatExplanation(audit)
        assertTrue(text.contains("邮件回复先给结论"))
        assertTrue(text.contains("来自手动添加"))
        assertTrue(text.contains("邮件与拟稿"))
        assertTrue(text.contains("我偏好日程提醒提前十五分钟"))
        assertTrue(text.contains("来自对话学习"))
        assertTrue(text.contains("日程与待办"))
        assertFalse(text.contains("周末上午不排会"))
        assertFalse(text.contains("回复语气保持克制"))
        assertEquals(setOf("周末上午不排会", "回复语气保持克制"),
            audit.items.filter { it.shared }.map { it.text }.toSet())
        assertTrue(text.contains("工作日早晨先列重点"))
        assertTrue(text.contains(NimMemoryAudit.BOUNDARY_NOTE))

        for (isolated in listOf("独立AI私密偏好", "角色卡私密偏好", "大肥鱼私密偏好", "笔记本私密内容", "临时会话内容", "跨页混合摘要")) {
            assertFalse("Must never leak $isolated", text.contains(isolated))
        }

        // Sharing revoked at settings level hides shared facts even if shareHome is still true.
        val blocked = NimMemoryAudit.inspect(mem, grant, facts, sharingAllowed = false)
        assertFalse(NimMemoryAudit.formatExplanation(blocked).contains("周末上午不排会"))

        // Inactive grant and disabled memory report truthfully.
        val inactive = NimMemoryAudit.inspect(PartnerMemory(), grant, facts, sharingAllowed = true, WorkGuidance("本地草稿"))
        val inactiveText = NimMemoryAudit.formatExplanation(inactive)
        assertTrue(inactiveText.contains("尚未启用") && inactiveText.contains("本地草稿"))

        val disabled = NimMemoryAudit.inspect(mem.copy(enabled = false), grant, facts, sharingAllowed = true)
        assertTrue(NimMemoryAudit.formatExplanation(disabled).contains("已暂停使用"))
    }

    @Test
    fun revokeAllSharingClearsShareHomeAndLinksAndSupportsUndo() = runBlocking {
        val dir = Files.createTempDirectory("nim_mem_audit_test").toFile()
        try {
            val store = JsonStore(dir)
            val settings = CoreSettingsRepository(store)
            val memory = MemoryStore(store) { settings.current().access }
            val sessions = SessionRepository(store)
            val cfg = BrainConfig("https://fixture.invalid/v1", "demo")
            val targetId = requireNotNull(LetterTarget.api(cfg)).id
            val now = 1_800_000_000_000L
            val activeGrant = LetterAccess(since = now, cloudSince = now, destination = targetId, independentChat = true)
            settings.update { it.copy(brain = cfg) }
            settings.update { it.copy(letters = activeGrant) }
            assertTrue(memory.editFact(null, "周末上午不排会"))
            val fact = memory.profile.value.facts.single()

            val cloud = object : BrainProvider {
                override val mode = BrainMode.CLOUD
                override fun isReady() = true
                override fun stream(request: BrainRequest) = emptyFlow<io.sunaro.app.core.brain.BrainChunk>()
            }
            val delivery = object : MailDelivery {
                override fun schedule(time: Long) = Unit
                override fun dismiss() = Unit
                override fun notifyUser() = Unit
            }
            val router = BrainRouter(cloud, MimicBrain()).apply { refreshMode() }
            val box = LetterBox(delivery, { "fixture" }, { arrayOf("fixture") }, settings, store,
                router, sessions, this, memory.profile) { now }

            assertTrue(box.updateMemory(box.state.value.memory, activeGrant) {
                requireNotNull(it.store("邮件回复先给结论", now + 1))
                    .copy(shareHome = true, links = listOf(MemoryLink.of(fact)))
            })
            val before = box.state.value.memory
            assertTrue(before.shareHome && before.links.isNotEmpty())

            assertTrue(box.updateMemory(before, activeGrant) { it.revokeAllSharing() })
            val after = box.state.value.memory
            assertFalse(after.shareHome)
            assertTrue(after.links.isEmpty())
            assertEquals(1, after.saved.size)

            // Undo restores exact prior state.
            assertTrue(box.updateMemory(after, activeGrant) { before })
            assertEquals(before, box.state.value.memory)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun parseMemoryCommandsAndRejectUnsafeOrUnrelatedInputs() {
        assertEquals(NimMemoryCommand.EXPLAIN, NimMemoryCommand.parse("你记住了什么？"))
        assertEquals(NimMemoryCommand.EXPLAIN, NimMemoryCommand.parse("请查看记忆。"))
        assertEquals(NimMemoryCommand.EXPLAIN, NimMemoryCommand.parse("记忆来自哪里"))
        assertEquals(NimMemoryCommand.EXPLAIN, NimMemoryCommand.parse("这些记忆用在哪里？"))
        assertEquals(NimMemoryCommand.MANAGE, NimMemoryCommand.parse("管理记忆"))
        assertEquals(NimMemoryCommand.MANAGE, NimMemoryCommand.parse("帮我打开记忆"))
        assertEquals(NimMemoryCommand.REVOKE_SHARING, NimMemoryCommand.parse("撤销记忆共享"))
        assertEquals(NimMemoryCommand.REVOKE_SHARING, NimMemoryCommand.parse("停止共享记忆！"))

        assertNull(NimMemoryCommand.parse("不要查看记忆"))
        assertNull(NimMemoryCommand.parse("密码记住了吗"))
        assertNull(NimMemoryCommand.parse("帮我查今天邮件"))
        assertNull(NimMemoryCommand.parse("   "))
    }
}
