// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.actuator.*
import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.evolution.*
import io.sunaro.app.core.reflex.*
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.world.WorldHub
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RuleCorrectionTest {
    @get:Rule val temp = TemporaryFolder()
    private val store by lazy { JsonStore(temp.root) }
    private val bus = SignalBus()
    private val book by lazy { RuleBook(store) }
    private var now = 0L
    private val tuner by lazy {
        AdaptiveTuner(store, bus) { now }.apply {
            declare("lux", 12.0, 2.0, 40.0, 2.0, TunePolarity.LOWER_IS_STRICTER)
        }
    }
    private val comfort = "l1.comfort"
    private val dim = ActionCommand(comfort, "dim", mapOf("level" to "0.15"))
    private val rule = ReflexRule("read", "fixture", "fixture",
        RuleCondition("lux", CompareOp.LT, 12.0, "lux"), listOf(dim), cooldownMs = 1000)
    private val commands = mutableListOf<ActionCommand>()
    private var afterAction: () -> Unit = {}
    private var accept = true

    private fun replay(rules: List<ReflexRule>, test: suspend (ReflexEngine) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val fake = object : Actuator {
            override val id = comfort
            override val tier = CapabilityTier.L1_STANDARD
            override val title = "fixture"
            override fun available() = true
            override suspend fun execute(command: ActionCommand): ActuatorResult {
                commands += command
                afterAction()
                return if (accept) ActuatorResult.Done("ok") else ActuatorResult.Failed("offline")
            }
        }
        book.seedIfEmpty(rules)
        val hub = ActuatorHub(bus, WorldHub(), DisabledL2Bridge, { false }, listOf(fake))
        val engine = ReflexEngine(bus, book, tuner, hub)
        engine.start(scope)
        try { test(engine) } finally { engine.stop(); scope.cancel() }
    }

    private suspend fun emit(value: Int, topic: String = "fixture") =
        bus.emit(Signal(topic = topic, values = mapOf("lux" to value.toDouble()), at = now))

    @Test fun manualWindowBlocksOtherRulesEvenWithAutomaticAdjustmentOff() =
        replay(listOf(rule, rule.copy(id = "second", topic = "other"))) { engine ->
            emit(4)
            assertEquals(1, engine.fireCount.value)
            assertTrue(tuner.setAutomaticAdjustment(false))
            assertNull(tuner.observeUserManualAction(comfort, "ui_comfort_reset"))
            assertTrue(tuner.feedback("lux", Feedback.REJECT_TOO_LATE))
            now += 60_000
            emit(1, "other")
            assertEquals(1, commands.size)
            now++
            emit(1, "other")
            assertEquals(1, commands.size)
            emit(100, "other")
            emit(1, "other")
            assertEquals(2, commands.size)
            val opened = AdaptiveTuner(store, bus)
            assertFalse(opened.state.value.automaticAdjustment)
            assertEquals(14.0, opened.value("lux", -1.0), 0.0)
            assertTrue(tuner.setAutomaticAdjustment(true))
            assertNull(tuner.observeUserManualAction(comfort, "ui_dim_zero"))
        }

    @Test fun noAdjustmentAfterUnrelatedSliderOrSameDirectionChoice() = replay(listOf(rule)) {
        emit(1)
        assertNull(tuner.observeUserManualAction(comfort, "ui_warm_zero"))
        now += 60_001
        emit(100)
        emit(1)
        assertNull(tuner.observeUserManualAction(comfort, "chat_comfort_on"))
        assertNull(tuner.observeUserManualAction(comfort, "ui_comfort_reset"))
        assertEquals(0, tuner.state.value.overrides.size)
        now += 60_001
        emit(100)
        emit(1)
        assertNull(tuner.observeUserManualAction(comfort, "ui_comfort_adjust"))
        assertNotNull(tuner.observeUserManualAction(comfort, "ui_dim_zero"))
        assertEquals(10.0, tuner.value("lux", -1.0), 0.0)
    }

    @Test fun automaticResetOrRejectedActionDoesNotTeachAReversal() =
        replay(listOf(rule.copy(actions = listOf(dim.copy(verb = "reset"))))) { engine ->
            accept = false
            emit(1)
            assertEquals(0, engine.fireCount.value)
            assertNull(tuner.observeUserManualAction(comfort, "ui_comfort_reset"))
            accept = true
            now += 60_001
            emit(100)
            emit(1)
            assertEquals(1, engine.fireCount.value)
            assertNull(tuner.observeUserManualAction(comfort, "ui_comfort_reset"))
            assertEquals(12.0, tuner.value("lux", -1.0), 0.0)
        }

    @Test fun pausingRuleDuringDispatchStopsLaterActionsAndInvalidatesCorrection() =
        replay(listOf(rule.copy(actions = listOf(dim, dim.copy(verb = "warm"))))) {
            afterAction = { assertTrue(book.setRuleState(rule.id, RuleState.DORMANT)) }
            emit(1)
            assertEquals(1, commands.size)
            assertTrue(book.rollbackTo(1))
            assertNull(tuner.observeUserManualAction(comfort, "ui_dim_zero"))
            assertEquals(listOf(1, 2), book.state.value.snapshots.map { it.version })
            assertTrue(RuleBook(store).rollbackTo(2))
            assertTrue(RuleBook(store).activeRules().isEmpty())
        }

    @Test fun approvalNeverOverwritesExistingOrNewlyPausedRuleOrRevivesRejectedId() {
        book.seedIfEmpty(listOf(rule))
        fun edit(op: PatchOp, next: ReflexRule) = RuleProposal("test", "test", "fixture",
            listOf(RulePatch(op, rule.id, next)))
        assertTrue(book.propose(edit(PatchOp.ADD, rule)).isFailure)
        assertTrue(book.propose(edit(PatchOp.MODIFY, rule.copy(id = "other"))).isFailure)
        val proposal = edit(PatchOp.MODIFY, rule.copy(actions = listOf(dim.copy(verb = "warm"))))
        assertTrue(book.propose(proposal).isSuccess)
        assertTrue(book.setRuleState(rule.id, RuleState.DORMANT))
        assertFalse(book.approve(proposal.id))
        assertTrue(book.reject(proposal.id))
        assertTrue(book.rollbackTo(1))
        assertTrue(book.propose(proposal).isFailure)
        assertEquals(listOf(rule), RuleBook(store).activeRules())
    }

    @Test fun failedAutomaticAdjustmentToggleKeepsConfirmedSetting() {
        assertTrue(tuner.setAutomaticAdjustment(false))
        temp.newFolder("adaptive_tuner.json.tmp").resolve("fixture").writeText("test")
        assertFalse(tuner.setAutomaticAdjustment(true))
        assertFalse(tuner.state.value.automaticAdjustment)
        assertFalse(AdaptiveTuner(store, bus).state.value.automaticAdjustment)
    }
}
