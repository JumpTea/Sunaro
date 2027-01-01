// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.actuator.*
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.connectors.NimHome
import io.sunaro.app.core.evolution.*
import io.sunaro.app.core.reflex.*
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.world.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RetiredControlMigrationTest {
    @get:Rule val temp = TemporaryFolder()
    private val store by lazy { JsonStore(temp.root) }
    private val obsolete = ActionCommand("l1.comfort", "warm")
    private val retained = ActionCommand("l1.dnd", "priority")
    private val rule = ReflexRule("mixed", "Evening", "routine",
        RuleCondition("hour", CompareOp.GE, 21.0), listOf(obsolete, retained))
    private val oldOnly = rule.copy(id = "retired", actions = listOf(obsolete))
    private val clean = rule.copy(actions = listOf(retained))

    @Test fun oldBackupCannotReenableRemovedSettingOrChangeExistingOverlayOptIns() {
        temp.newFile("core_settings.json.bak").writeText(
            """{"globalComfortOverlay":true,"dynamicIslandEnabled":false,"globalFloatingOrbEnabled":true,"floatingOrbEdgeSnap":false,"floatingOrbIdleOpacity":0.55}"""
        )
        val prefs = CoreSettingsRepository(store)
        assertTrue(prefs.current().globalFloatingOrbEnabled)
        assertFalse(prefs.current().dynamicIslandEnabled)
        assertFalse(prefs.current().floatingOrbEdgeSnap)
        assertEquals(.55f, prefs.current().floatingOrbIdleOpacity, 0f)
        assertTrue(prefs.update { it.copy(hapticsEnabled = false) })
        assertFalse(store.fileFor("core_settings").readText().contains("globalComfortOverlay"))
        assertEquals(prefs.current(), CoreSettingsRepository(store).current())
    }

    @Test fun rollbackAndApprovalRetainOnlyTheOtherActionsAndCannotWakeAnEmptyRule() {
        val change = RuleProposal("edit", "Edit", "", listOf(RulePatch(PatchOp.MODIFY, rule.id, rule)))
        val expired = RuleProposal("obsolete", "Old", "", listOf(RulePatch(PatchOp.ADD, oldOnly.id, oldOnly)))
        val wake = RuleProposal("wake", "Wake", "", listOf(RulePatch(PatchOp.WAKE, oldOnly.id)))
        val partial = RuleProposal("partial", "Bundle", "", wake.patches + change.patches)
        val saved = RuleBookState(7, true, listOf(rule, oldOnly), listOf(change, expired, wake, partial),
            listOf(RuleSnapshot(3, listOf(oldOnly, rule), "fixture")))
        temp.newFile("rulebook.json.bak").writeText(CoreJson.encodeToString(RuleBookState.serializer(), saved))
        val book = RuleBook(store)
        assertEquals(listOf(clean), book.activeRules())
        assertFalse(book.setRuleState(oldOnly.id, RuleState.ACTIVE))
        assertFalse(book.approve(expired.id))
        assertEquals(listOf(change.id), book.state.value.proposals.map { it.id })
        assertFalse(book.approve(wake.id))
        assertTrue(book.approve(change.id))
        assertTrue(book.rollbackTo(3))
        assertEquals(listOf(clean), RuleBook(store).activeRules())
        assertFalse(store.fileFor("rulebook").readText().contains(obsolete.target))
        assertTrue(book.propose(expired.copy(id = "another")).isFailure)
        assertTrue(book.propose(change.copy(id = "new")).isFailure)
    }

    @Test fun factoryRulesAndTheRegistryCannotReintroduceRetiredActions() = runBlocking {
        val book = RuleBook(store)
        book.seedIfEmpty(listOf(rule, oldOnly))
        assertEquals(listOf(clean), book.activeRules())
        assertEquals(listOf(clean), book.state.value.snapshots.single().rules)
        val retired = object : Actuator {
            override val id = obsolete.target
            override val tier = CapabilityTier.L1_STANDARD
            override val title = "Legacy"
            override fun available() = true
            override suspend fun execute(command: ActionCommand) = ActuatorResult.Done("unexpected")
        }
        val hub = ActuatorHub(SignalBus(), WorldHub(), DisabledL2Bridge, { false }, listOf(retired))
        hub.register(retired)
        assertNull(hub.get(retired.id))
        assertTrue(hub.dispatch(obsolete) is ActuatorResult.Unavailable)
    }

    @Test fun migrationIsSafeEvenWhenTheUpgradeCannotBePersisted() {
        assertTrue(store.write("rulebook", RuleBookState.serializer(),
            RuleBookState(rules = listOf(rule, oldOnly))))
        temp.newFolder("rulebook.json.tmp").resolve("blocked").writeText("fixture")
        val book = RuleBook(store)
        assertEquals(listOf(clean), book.activeRules())
        assertFalse(book.setRuleState(oldOnly.id, RuleState.ACTIVE))
    }

    @Test fun nfcLabelsAndOtherBindingsSurviveWithoutAssigningAReplacementAction() {
        temp.newFile("world_config.json.bak").writeText(
            """{"nfc":{"lastScannedTag":"1","bindings":[
              {"tagId":"1","label":"Desk","target":"l1.comfort","verb":"dim"},
              {"tagId":"2","label":"Focus","target":"l1.dnd","verb":"priority"},
              {"tagId":"3","label":"Legacy default"},
              {"tagId":"4","label":"Unassigned","target":" ","verb":"custom"}]}}"""
        )
        val repo = WorldConfigRepository(store)
        val nfc = repo.current().nfc
        assertEquals("1", nfc.lastScannedTag)
        assertEquals(listOf("Desk", "Focus", "Legacy default", "Unassigned"), nfc.bindings.map { it.label })
        assertEquals(listOf("", "l1.dnd", "", " "), nfc.bindings.map { it.target })
        assertEquals(listOf("", "priority", "", "custom"), nfc.bindings.map { it.verb })
        assertTrue(repo.update { it.copy(nfc = it.nfc.copy(enabled = false)) })
        assertEquals(nfc.bindings, WorldConfigRepository(store).current().nfc.bindings)
        assertFalse(store.fileFor("world_config").readText().contains(obsolete.target))
    }

    @Test fun habitsAndOverridesDoNotFeedRetiredActionsBackIntoLearning() {
        val bus = SignalBus()
        val old = HabitEntry(HabitKind.MANUAL_CONTROL, obsolete.target, "Old", "night", 22)
        val kept = old.copy(topic = retained.target, summary = "Keep")
        assertTrue(store.write("habit_log", HabitLogState.serializer(), HabitLogState(listOf(old, kept), 2)))
        val log = HabitLogStore(store, bus)
        assertEquals(listOf(kept), log.state.value.entries)
        assertEquals(1, log.state.value.eventsSinceLastAutoSynthesize)
        val reversal = OverrideEvent("rule", obsolete.target, userAction = "user_disabled")
        assertTrue(store.write("adaptive_tuner", TunerState.serializer(),
            TunerState(overrides = listOf(reversal, reversal.copy(target = retained.target)))))
        assertEquals(listOf(retained.target), AdaptiveTuner(store, bus).state.value.overrides.map { it.target })
        log.record(HabitKind.USER_OVERRIDE, "override", "反向覆盖:l1.comfort(user_disabled)")
        assertEquals(listOf(kept), log.state.value.entries)
        val quiet = Trait("Quiet", .5, 1)
        val manual = LongTermFact("user", "preference", "书桌灯用暖光", sourceScope = "USER")
        assertTrue(store.write("memory_profile", MemoryProfile.serializer(), MemoryProfile(
            traits = mapOf("preference.soft_light" to quiet, "preference.quiet" to quiet), facts = listOf(manual))))
        val memory = MemoryStore(store)
        assertEquals(mapOf("preference.quiet" to quiet), memory.profile.value.traits)
        assertEquals(listOf(manual), memory.profile.value.facts)
        assertEquals(memory.profile.value, store.read("memory_profile", MemoryProfile.serializer()))
        memory.observe("暖色灯泡", "ok", "calm")
        assertFalse("preference.soft_light" in memory.profile.value.traits)
    }

    @Test fun legacyModelTagsCannotOfferAnotherDevice() = runBlocking {
        val bus = SignalBus()
        val world = WorldHub()
        val dispatcher = UnifiedControlDispatcher(world, ActuatorHub(bus, world, DisabledL2Bridge, { false }),
            AdaptiveTuner(store, bus), HabitLogStore(store, bus))
        assertFalse(dispatcher.hasLocalPlan("请帮我开启护眼"))
        assertNull(dispatcher.tryLocal("请帮我开启护眼"))
        val tag = """<world_action>{"kind":"dnd","verb":"off"}</world_action>"""
        assertNull(dispatcher.processReply("恢复亮度", tag).suggestion)
        assertNull(dispatcher.processModelReply("请开启护眼", tag).suggestion)
        assertNull(dispatcher.processModelReply("你好", """<world_action>{"kind":"comfort","verb":"on"}</world_action>""").suggestion)
    }

    @Test fun retiredCommandsCannotAccidentallySelectRealHomeDevices() {
        val lamp = PhysicalNode("light.desk", "ha", WorldProtocol.HOME_ASSISTANT, NodeKind.LIGHT,
            "护眼", mapOf("state" to "off"))
        val nodes = listOf(lamp, lamp.copy(id = "switch.night", kind = NodeKind.SWITCH, name = "护眼模式"))
        for (text in listOf("请帮我开启护眼", "关闭护眼模式", "开暖光", "恢复亮度",
            "打开一下护眼", "把护眼模式关闭", "请把 护眼模式 关闭", "开启 护眼", "启动护眼模式",
            "turn on eye comfort", "enable eye comfort", "Please disable eye comfort!")) {
            assertNull(text, NimHome.parse(text, nodes))
            assertNull(text, planLights(text, nodes))
            assertNull(text, localDevicePlan(text, nodes))
        }
        for (name in listOf("书桌暖光灯", "护眼灯")) {
            val warmLamp = lamp.copy(name = name)
            assertEquals(listOf(warmLamp), planLights("打开$name", listOf(warmLamp))?.options)
        }
    }
}
