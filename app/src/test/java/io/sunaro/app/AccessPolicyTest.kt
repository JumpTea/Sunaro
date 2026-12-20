// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.AccessOptions
import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.resetAccountUses
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.evolution.*
import io.sunaro.app.core.session.*
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.voice.SpokenPrefix
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class AccessPolicyTest {
    private fun isolated(test: (JsonStore) -> Unit) {
        val dir = Files.createTempDirectory("sunaro-consent").toFile()
        try { test(JsonStore(dir)) } finally { dir.deleteRecursively() }
    }

    @Test fun disablingAccountDreamDoesNotRedirectBackgroundBilling() {
        val local = AccessOptions().withAccountDream(true)
        assertFalse(local.cloudDream)
        val enabled = local.copy(cloudDream = true)
        assertFalse(enabled.withAccountDream(false).cloudDream)
        assertTrue(AccessOptions(cloudDream = true).withAccountDream(false).cloudDream)
    }

    @Test fun onlyOneTimelyReversalChangesTheComfortThreshold() = isolated { store ->
        var time = 100L
        val tuner = AdaptiveTuner(store, SignalBus()) { time }
        tuner.declare("lux", 20.0, 5.0, 40.0, 5.0, TunePolarity.LOWER_IS_STRICTER)
        fun fire() = tuner.recordReflexFire("reading", listOf("l1.comfort"), "lux")
        fun reset() = tuner.observeUserManualAction("l1.comfort", "ui_comfort_reset")
        fire()
        assertNull(tuner.observeUserManualAction("l1.comfort", "ui_comfort_increase"))
        assertNull(tuner.observeUserManualAction("l1.dnd", "ui_dnd_off"))
        assertNull(tuner.observeUserManualAction("l1.comfort", "ui_dnd_off"))
        time += 60_001
        assertNull(reset())
        assertEquals(20.0, tuner.value("lux", 0.0), 0.0)
        fire()
        time += 60_000
        assertNotNull(reset())
        assertNull(reset())
        assertEquals(15.0, tuner.value("lux", 0.0), 0.0)
        val reopened = AdaptiveTuner(store, SignalBus())
        assertEquals(15.0, reopened.value("lux", 0.0), 0.0)
        reopened.resetParam("lux")
        assertEquals(20.0, reopened.value("lux", 0.0), 0.0)
    }

    @Test fun failedDeletionKeepsDisplayedAndStoredMemoryConsistent() = isolated { store ->
        val memory = MemoryStore(store)
        memory.observe("我喜欢暖光", "好的", "calm")
        assertTrue(memory.editFact(null, "手动事实"))
        memory.applyDreamResult(emptyList(), emptySet(), DreamRecord(mode = "LOCAL", summary = "test"),
            listOf(Routine("阅读", "夜间", 0.8)))
        val previous = memory.profile.value
        val id = previous.facts.single().id
        val blocker = store.fileFor("memory_profile").resolveSibling("memory_profile.json.tmp")
        assertTrue(blocker.mkdir())
        blocker.resolve("occupied").writeText("test")
        assertFalse(memory.removeFact(id))
        assertFalse(memory.removeTrait("preference.soft_light"))
        assertFalse(memory.removeRoutine("阅读"))
        assertFalse(memory.clearAllMemory())
        assertEquals(previous, memory.profile.value)
        assertEquals(previous, MemoryStore(store).profile.value)
        assertEquals(1, memory.recentWorkingTurns().size)
        assertTrue(blocker.deleteRecursively())
        assertTrue(memory.clearAllMemory())
        assertTrue(memory.recentWorkingTurns().isEmpty())
        assertTrue(MemoryStore(store).profile.value.facts.isEmpty())
    }

    @Test fun newInstallDoesNotStartBackgroundCloudWork() {
        val s = CoreSettings()
        assertFalse(s.dreamingEnabled || s.backgroundDigestEnabled)
        assertFalse(s.access.cloudDigest || s.access.cloudDream || s.access.cloudNotifications || s.access.cloudProposals)
        assertTrue(s.access.shares("NOTEBOOK"))
    }

    @Test fun revokingASourceAlsoRemovesItFromOtherPages() = isolated { store ->
        var policy = AccessOptions()
        val memory = MemoryStore(store) { policy }
        val fact = io.sunaro.app.core.evolution.LongTermFact("test", "偏好", "喜欢胶片色调", sourceScope = "NOTEBOOK")
        memory.applyDreamResult(listOf(fact, fact.copy(id = "other", sourceScope = "CROSS_SCOPE", summary = "混合偏好")),
            emptySet(), DreamRecord(mode = "LOCAL", summary = "test"))
        assertEquals(listOf(fact.summary), memory.galleryPreferences("照片"))
        assertTrue(memory.livePreferences("胶片").isNotEmpty())
        memory.observe("主页内容", "答复", "calm", "MAIN")
        memory.observe("笔记内容", "答复", "calm", "NOTEBOOK")
        assertEquals(2, memory.recentWorkingTurns().size)
        policy = policy.copy(sharedPages = policy.sharedPages - "NOTEBOOK")
        assertTrue(memory.galleryPreferences("照片")!!.isEmpty())
        assertTrue(memory.livePreferences("胶片").isEmpty())
        assertEquals("", memory.promptContext("WORLD"))
        assertEquals("", memory.promptContext("MAIN"))
        assertEquals(listOf("主页内容"), memory.recentWorkingTurns().map { it.userText })
        assertEquals(2, memory.profile.value.facts.size)
        policy = policy.copy(useMemory = false)
        assertTrue(memory.recentWorkingTurns().isEmpty())
        assertNull(memory.galleryPreferences("照片"))
        policy = AccessOptions()
        assertEquals(2, memory.recentWorkingTurns().size)
        assertTrue(memory.promptContext().contains("混合偏好"))
    }

    @Test fun pageChangeDuringPreferenceSelectionCannotExposeAnotherPagesFacts() = isolated { store ->
        var reads = 0
        val memory = MemoryStore(store) {
            if (reads++ == 0) AccessOptions() else AccessOptions(sharedPages = setOf("NOTEBOOK"))
        }
        val note = LongTermFact("n", "偏好", "喜欢胶片色调", sourceScope = "NOTEBOOK")
        memory.applyDreamResult(listOf(note), emptySet(), DreamRecord(mode = "LOCAL", summary = "test"))
        reads = 0
        assertTrue(memory.livePreferences("胶片").isEmpty())
        reads = 0
        assertNull(memory.galleryPreferences("照片"))
        reads = 0
        assertEquals("", memory.promptContext())
    }

    @Test fun editAndRevokeProtectAgainstLateResults() = isolated { store ->
        var policy = AccessOptions()
        val memory = MemoryStore(store) { policy }
        assertTrue(memory.editFact(null, "偏好简洁"))
        val saved = memory.profile.value.facts.single()
        assertTrue(memory.promptContext("NOTEBOOK").contains("简洁"))
        policy = policy.copy(sharedPages = setOf("MAIN"))
        assertEquals("", memory.promptContext("NOTEBOOK"))
        memory.observe("喜欢护眼","ok","calm","NOTEBOOK")
        assertEquals(0, memory.profile.value.pendingTurnsCount)
        memory.applyDreamResult(emptyList(),setOf(saved.id),DreamRecord(mode="LOCAL",summary="test"))
        assertTrue(memory.editFact(saved.id, "偏好详细"))
        assertTrue(memory.promptContext().contains("详细"))
        val version = memory.profile.value.version
        memory.clearAllMemory()
        memory.applyDreamResult(listOf(saved),emptySet(),DreamRecord(mode="LOCAL",summary="test"),expectedVersion=version)
        assertTrue(memory.promptContext().isEmpty())
        assertTrue(MemoryStore(store).profile.value.forgetBefore > 0)
    }

    @Test fun oldHomeExcerptsStayOutOfSharedMemory() = isolated { store ->
        val sessions = SessionRepository(store)
        val page = sessions.ensureActiveSession(SessionScope.MAIN, "hello")
        sessions.saveLines(page.id, SessionScope.MAIN, listOf(
            ChatLine(role = ChatRole.USER, text = "摘录分析：明天交卷")
        ))
        assertTrue(sessions.recentSnippetsAcrossScopes().isEmpty())
    }

    @Test fun snippetsRespectPageSelectionAndCutoff() = isolated { store ->
        val sessions = SessionRepository(store)
        for (scope in listOf(SessionScope.MAIN, SessionScope.GALLERY)) {
            val m = sessions.ensureActiveSession(scope, "hello")
            sessions.saveLines(m.id, scope, listOf(ChatLine(role=ChatRole.USER,text="test",createdAt=100L)))
        }
        assertEquals(SessionScope.MAIN,sessions.recentSnippetsAcrossScopes(allowed=setOf("MAIN")).single().scope)
        assertTrue(sessions.recentSnippetsAcrossScopes(after=100L).isEmpty())
    }

    @Test fun sameTargetIsNotProofOfReversal() = isolated { store ->
        val tuner = AdaptiveTuner(store,SignalBus())
        tuner.declare("key",5.0,1.0,10.0,1.0)
        tuner.recordReflexFire("rule", listOf("l1.volume"),"key")
        assertNull(tuner.observeUserManualAction("l1.volume","chat_volume_mute"))
        assertEquals(5.0,tuner.value("key",0.0),0.01)
    }

    @Test fun smartDuplexIsForNewInstallsAndPreservesOldManualChoices() {
        assertTrue(CoreSettings().voice.smartDuplex)
        for (manual in listOf(true, false)) {
            val legacy = io.sunaro.app.core.store.CoreJson.decodeFromString(
                CoreSettings.serializer(), """{"voice":{"fullDuplex":$manual}}"""
            )
            assertFalse(legacy.voice.smartDuplex)
            assertEquals(manual, legacy.voice.fullDuplex)
        }
    }

    @Test fun accountUsesAreOptInAndResetOnAccountChange() {
        val defaults = CoreSettings()
        assertFalse(defaults.voice.accountVoice || defaults.access.accountDream)
        val enabled = defaults.copy(voice = defaults.voice.copy(accountVoice = true),
            access = defaults.access.copy(accountDream = true, cloudDream = true))
        assertEquals(defaults, enabled.resetAccountUses())
        val separate = defaults.copy(access = defaults.access.copy(cloudDream = true))
        assertEquals(separate, separate.resetAccountUses())
    }

    @Test fun keyReuseRequiresSameHttpsOrigin() {
        val brain = "https://api.deepseek.com/v1"
        fun matches(url: String) = io.sunaro.app.core.store.CoreHttp.sameSecureOrigin(brain, url)
        assertTrue(matches("https://api.deepseek.com/v1/tools/asr"))
        assertFalse(matches("https://api.deepseek.com.invalid/v1"))
        assertFalse(matches("https://api.deepseek.com:8080/v1"))
        assertFalse(matches("http://api.deepseek.com/v1"))
    }

    @Test fun manualMemoriesSurviveCapacityAndCloudPruning() = isolated { store ->
        val memory = MemoryStore(store)
        repeat(40) { assertTrue(memory.editFact(null, "手动$it")) }
        val original = memory.profile.value.facts
        assertFalse(memory.editFact(null, "溢出"))
        memory.applyDreamResult(listOf(LongTermFact("new", "goal", "自动", 1.0)),
            original.map { it.id }.toSet(), DreamRecord(mode="CLOUD", summary="test"))
        assertEquals(original.toSet(),memory.profile.value.facts.toSet())
    }

    @Test fun firstChinesePhraseCanStartBeforeSentenceEnds() {
        val prefix = SpokenPrefix()
        val phrase = "今天阳光很好我们一起出去走走"
        assertEquals("", prefix.append(phrase.take(8),false))
        assertEquals(phrase.take(8), prefix.append(phrase.take(9), false))
        assertEquals("", prefix.append(phrase.take(10), false))
        assertEquals(phrase.drop(8), prefix.append(phrase, true))
        assertEquals(phrase, prefix.text)
        assertEquals("", SpokenPrefix().append("abcdefghi", false))
        assertEquals("", SpokenPrefix().append("一共需要12345", false))
    }

    @Test fun captionsWaitForPlaybackAndDoNotRepeatText() {
        val prefix = SpokenPrefix()
        assertEquals("",prefix.append("晚上",false))
        assertEquals("晚上好，",prefix.append("晚上好，今天",false))
        assertEquals("",prefix.caption(0,null))
        assertEquals("今天开心吗？",prefix.append("晚上好，今天开心吗？",true))
        assertEquals(prefix.text,prefix.caption(24000,24000))
    }
}
