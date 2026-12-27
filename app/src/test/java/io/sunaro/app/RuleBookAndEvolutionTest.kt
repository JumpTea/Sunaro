// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.actuator.ActionCommand
import io.sunaro.app.core.evolution.PatchOp
import io.sunaro.app.core.evolution.ProposalStatus
import io.sunaro.app.core.evolution.RuleBook
import io.sunaro.app.core.evolution.RulePatch
import io.sunaro.app.core.evolution.RuleProposal
import io.sunaro.app.core.reflex.CompareOp
import io.sunaro.app.core.reflex.ReflexRule
import io.sunaro.app.core.reflex.RuleCondition
import io.sunaro.app.core.reflex.RuleState
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.letters.*
import org.junit.Assert.assertNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class RuleBookAndEvolutionTest {

    private fun sampleRule(id: String = "r1"): ReflexRule = ReflexRule(
        id = id,
        title = "Low Battery",
        topic = "fixture.level",
        condition = RuleCondition(key = "level", op = CompareOp.LT, threshold = 20.0),
        actions = listOf(ActionCommand(target = "l1.notice", verb = "say", args = mapOf("say" to "Low battery")))
    )

    @Test fun nimCorrectionApprovalAndRuleRollbackRemainIndependentAcrossRestart() {
        val dir = Files.createTempDirectory("nim_rules").toFile()
        try {
            val store = JsonStore(dir)
            val rule = sampleRule()
            val book = RuleBook(store)
            book.seedIfEmpty(listOf(rule))
            val before = book.state.value.version
            val change = RuleProposal(id = "pause", title = "pause", rationale = "fixture",
                patches = listOf(RulePatch(op = PatchOp.DORMANT, ruleId = rule.id)))
            book.propose(change).getOrThrow()
            val kind = ChoiceKind.DEPTH
            var flow = ToolWorkflow(learning = true)
            fun observe(value: Int) { flow = flow.preference(kind, DefaultAction.OBSERVE, value)!! }
            listOf(3, 3, 5).forEach(::observe)
            assertNull(flow.preference(kind, DefaultAction.ACCEPT, 3))
            repeat(3) { observe(4) }
            observe(2)
            assertNull(flow.preference(kind, DefaultAction.ACCEPT, 4))
            repeat(2) { observe(2) }
            flow = flow.preference(kind, DefaultAction.ACCEPT, 2)!!
            assertEquals(listOf(rule), RuleBook(store).activeRules())
            assertTrue(book.approve(change.id))
            assertTrue(RuleBook(store).activeRules().isEmpty())
            repeat(3) { observe(6) }
            flow = flow.preference(kind, DefaultAction.REJECT)!!
            assertNull(flow.preference(kind, DefaultAction.ACCEPT, 6))
            repeat(3) { observe(5) }
            flow = flow.preference(kind, DefaultAction.ACCEPT, 5)!!
            flow = flow.preference(kind, DefaultAction.ROLLBACK)!!
            assertEquals(2, flow.defaults[kind]?.selected)
            assertTrue(RuleBook(store).activeRules().isEmpty())
            assertTrue(RuleBook(store).rollbackTo(before))
            assertEquals(listOf(rule), RuleBook(store).activeRules())
            assertEquals(ToolWorkflow(learning = true), flow.copy(defaults = emptyMap()))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun rejectedOrUnsavedChangesNeverBecomeActiveAfterRestart() {
        val dir = Files.createTempDirectory("rule_commit").toFile()
        try {
            val store = JsonStore(dir)
            val book = RuleBook(store)
            val initial = sampleRule()
            book.seedIfEmpty(listOf(initial))
            val change = RuleProposal(id = "sleep", title = "sleep", rationale = "test",
                patches = listOf(RulePatch(op = PatchOp.DORMANT, ruleId = initial.id)))
            book.propose(change).getOrThrow()
            assertTrue(book.reject(change.id))
            assertFalse(RuleBook(store).approve(change.id))
            assertEquals(listOf(initial), RuleBook(store).activeRules())

            val pending = change.copy(id = "later")
            book.propose(pending).getOrThrow()
            val before = book.state.value
            val blocked = dir.resolve("rulebook.json.tmp")
            assertTrue(blocked.mkdir())
            blocked.resolve("occupied").writeText("test")
            assertFalse(book.approve(pending.id))
            assertFalse(book.reject(pending.id))
            assertFalse(book.setRuleState(initial.id, RuleState.DORMANT))
            assertFalse(book.rollbackTo(1))
            assertTrue(book.propose(change.copy(id = "new")).isFailure)
            assertEquals(before, book.state.value)
            assertEquals(before, RuleBook(store).state.value)
            assertTrue(blocked.deleteRecursively())

            assertTrue(book.approve(pending.id))
            val reopened = RuleBook(store)
            assertTrue(reopened.activeRules().isEmpty())
            io.sunaro.app.core.evolution.MemoryStore(store).clearAllMemory()
            assertTrue(RuleBook(store).activeRules().isEmpty())
            assertTrue(reopened.rollbackTo(before.version))
            assertEquals(listOf(initial), RuleBook(store).activeRules())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun ruleBook_enforcesApprovalGateAndRollback() {
        val dir = Files.createTempDirectory("sunaro_rulebook_test").toFile()
        try {
            val book = RuleBook(JsonStore(dir))
            book.seedIfEmpty(listOf(sampleRule("factory_1")))
            book.seedIfEmpty(listOf(sampleRule("factory_2"))) // idempotent
            assertEquals(1, book.activeRules().size)
            assertEquals("factory_1", book.activeRules().first().id)

            // Reject empty proposal
            assertTrue(book.propose(RuleProposal(id = "bad", title = "Empty", rationale = "x", patches = emptyList())).isFailure)

            // Propose valid rule -> must stay PENDING until approved
            val prop = RuleProposal(
                id = "prop_1",
                title = "Add r2",
                rationale = "Test",
                patches = listOf(RulePatch(op = PatchOp.ADD, ruleId = "r2", rule = sampleRule("r2"))),
                status = ProposalStatus.APPROVED // should be forced to PENDING
            )
            val proposed = book.propose(prop).getOrThrow()
            assertEquals(ProposalStatus.PENDING, proposed.status)
            assertEquals(1, book.activeRules().size)

            assertTrue(book.approve("prop_1"))
            assertEquals(2, book.activeRules().size)

            // Rollback to v1
            assertTrue(book.rollbackTo(1))
            assertEquals(1, book.activeRules().size)

            // Toggle dormant/active
            assertTrue(book.setRuleState("factory_1", RuleState.DORMANT))
            assertEquals(0, book.activeRules().size)
            assertFalse(book.reject("prop_1")) // already approved
        } finally {
            dir.deleteRecursively()
        }
    }
}
