// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.evolution

import io.sunaro.app.core.actuator.ActionCommand
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.reflex.CompareOp
import io.sunaro.app.core.reflex.ReflexRule
import io.sunaro.app.core.reflex.RuleCondition
import io.sunaro.app.core.store.JsonStore
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RetiredTriggerTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun oldSnapshotsAndPendingProposalsCannotReactivateHardwareCollection() {
        val store = JsonStore(files.newFolder())
        val allowed = ReflexRule("test", "保留的规则", "digest.updated", RuleCondition("count", CompareOp.GT, 0.0),
            listOf(ActionCommand("l1.haptics", "tick")))
        val sensor = allowed.copy(id = "sensor", topic = "hw.lux")
        val battery = allowed.copy(id = "battery", topic = "hw.battery")
        val old = RuleBookState(4, true, listOf(sensor, allowed), listOf(
            RuleProposal("wake", "恢复", "", listOf(RulePatch(PatchOp.WAKE, battery.id))),
            RuleProposal("add", "添加", "", listOf(RulePatch(PatchOp.ADD, battery.id, battery))),
            RuleProposal("keep", "保留", "", listOf(RulePatch(PatchOp.DORMANT, allowed.id)))
        ), listOf(RuleSnapshot(2, listOf(sensor), "old"),
            RuleSnapshot(3, listOf(battery, allowed), "mixed")))
        assertTrue(store.write("rulebook", RuleBookState.serializer(), old))
        val rules = RuleBook(store)
        assertEquals(listOf(allowed), rules.activeRules())
        assertEquals(listOf("keep"), rules.state.value.proposals.map { it.id })
        assertEquals(rules.state.value, store.read("rulebook", RuleBookState.serializer()))
        assertFalse(rules.rollbackTo(2))
        assertTrue(rules.rollbackTo(3))
        assertEquals(listOf(allowed), RuleBook(store).activeRules())
        assertTrue(rules.propose(old.proposals[1]).isFailure)
    }

    @Test fun retainedHistoryOmitsRetiredReadingsOnDiskAndOnRestart() {
        val store = JsonStore(files.newFolder())
        val manual = HabitEntry(HabitKind.MANUAL_CONTROL, "control", "手动", "am", 9)
        val old = HabitLogState(
            listOf(manual, manual.copy(kind = HabitKind.SENSOR_MILESTONE), manual.copy(kind = HabitKind.AUDIO_ROUTE),
                manual.copy(topic = "hw.battery")), 4
        )
        assertTrue(store.write("habit_log", HabitLogState.serializer(), old))
        val clean = HabitLogState(listOf(manual), 1)
        assertEquals(clean, HabitLogStore(store, SignalBus()).state.value)
        assertEquals(clean, store.read("habit_log", HabitLogState.serializer()))
        assertEquals(clean, HabitLogStore(store, SignalBus()).state.value)
    }
}
