// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.brain.BrainChunk
import io.sunaro.app.core.brain.BrainConfig
import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.BrainProvider
import io.sunaro.app.core.brain.BrainRequest
import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.MimicBrain
import io.sunaro.app.core.letters.Initiative
import io.sunaro.app.core.letters.Letter
import io.sunaro.app.core.letters.LetterAccess
import io.sunaro.app.core.letters.LetterBox
import io.sunaro.app.core.letters.LetterPolicy
import io.sunaro.app.core.letters.LetterTarget
import io.sunaro.app.core.letters.MailDelivery
import io.sunaro.app.core.letters.Mailbox
import io.sunaro.app.core.letters.PendingLetters
import io.sunaro.app.core.letters.Reflection
import io.sunaro.app.core.letters.Thought
import io.sunaro.app.core.mail.MailAccount
import io.sunaro.app.core.mail.MailChange
import io.sunaro.app.core.mail.MailCheck
import io.sunaro.app.core.mail.MailCredential
import io.sunaro.app.core.mail.MailDraft
import io.sunaro.app.core.mail.MailProvider
import io.sunaro.app.core.mail.MailSubmission
import io.sunaro.app.core.mail.MailVault
import io.sunaro.app.core.mail.MailAccounts
import io.sunaro.app.core.mail.RemoteDraft
import io.sunaro.app.core.mail.VaultSnapshot
import io.sunaro.app.core.resetAccountUses
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.session.SessionScope
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.withIntelligence
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId

class NimSafetyPrivacyFixTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun unknownRemoteDraftBlocksEditingClearingAndReuploadAfterRestart() = runBlocking {
        val vault = object : MailVault {
            val data = mutableMapOf<String, MailCredential>()
            override fun load() = VaultSnapshot(data.values.toList())
            override fun write(id: String, value: MailCredential?): Boolean {
                if (value == null) data.remove(id) else data[id] = value
                return true
            }
        }
        var uploads = 0
        val provider = object : MailProvider {
            override suspend fun check(channel: io.sunaro.app.core.mail.MailChannel, address: String, code: String) = MailCheck.OK
            override suspend fun upload(account: MailAccount, message: MailSubmission, code: String): RemoteDraft {
                uploads++
                throw IOException("remote outcome unknown")
            }
        }
        val manager = MailAccounts(vault, provider)
        assertEquals(MailChange.SAVED, manager.connect("owner@qq.com", "sample-only").change)
        val account = manager.list().single()
        val draft = MailDraft("team@example.org", "Plan", "Original body")
        assertEquals(MailChange.SAVED, manager.editDraft(account, requireNotNull(manager.draft(account)), draft))
        assertEquals(RemoteDraft.UNKNOWN, manager.uploadConfirmed(account, requireNotNull(manager.draft(account))))
        val unknown = requireNotNull(manager.draft(account))
        assertEquals(RemoteDraft.UNKNOWN, unknown.remote)
        assertEquals(MailChange.STALE, manager.editDraft(account, unknown, draft.copy(subject = "Edited")))
        assertEquals(MailChange.STALE, manager.editDraft(account, unknown, null))
        assertNull(manager.uploadConfirmed(account, unknown))
        val reopened = MailAccounts(vault, provider)
        val persisted = requireNotNull(reopened.draft(account))
        assertEquals(RemoteDraft.UNKNOWN, persisted.remote)
        assertEquals(MailChange.STALE, reopened.editDraft(account, persisted, draft))
        assertNull(reopened.uploadConfirmed(account, persisted))
        assertEquals(1, uploads)
    }

    @Test fun demotingInitiativeClearsReflectionAndBlocksInitiativeEngine() = runBlocking {
        val start = LocalDateTime.of(2026, 12, 10, 10, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val max = LetterAccess(since = start, destination = "target", cloudSince = start,
            reflectSince = start, notify = true, uncapped = true, independentChat = true,
            initiativeLevel = 2, useConnectedModel = true)
        assertTrue(max.reflects)
        assertEquals(start, max.withInitiative(2).reflectSince)
        for (level in listOf(0, 1)) {
            val demoted = max.withInitiative(level)
            assertEquals(level, demoted.initiativeLevel ?: -1)
            assertEquals(0L, demoted.reflectSince)
            assertFalse(demoted.reflects)
            assertFalse(demoted.uncapped)
            assertFalse(demoted.checksMail)
        }

        var box = Mailbox()
        val ready = Reflection.wake(
            Reflection.add(box, "我打算练琴", "home", start, max).also { box = it }, start
        )
        val requests = mutableListOf<BrainRequest>()
        val delivery = object : MailDelivery {
            override fun schedule(time: Long) = Unit
            override fun dismiss() = Unit
            override fun notifyUser() = Unit
        }
        val blocked = Initiative(Mutex(), { box }, { box = it; true }, delivery, { ready },
            { max.copy(initiativeLevel = 1) }, { true }, { "offline" }) { request, _ ->
            requests += request
            "IDEA\n不该发出"
        }
        blocked.evaluate()
        assertTrue(requests.isEmpty())
        assertTrue(box.thoughts.isEmpty())
    }

    private class DemotionFixture(val store: JsonStore, val scope: CoroutineScope) : BrainProvider, MailDelivery {
        val config = BrainConfig("https://offline.invalid", "fixture")
        val start = LocalDateTime.of(2026, 12, 10, 10, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val settings = CoreSettingsRepository(store)
        val sessions = SessionRepository(store)
        val sessionId = sessions.createSession(SessionScope.MAIN).id
        val targetId = LetterTarget.api(config)!!.id
        val access = LetterAccess(since = start, destination = targetId, cloudSince = start, notify = true,
            uncapped = true, reflectSince = start, independentChat = true, initiativeLevel = 2,
            useConnectedModel = true)
        val requests = mutableListOf<BrainRequest>()
        val scheduleCalls = mutableListOf<Long>()
        var now = start
        override val mode = BrainMode.CLOUD
        override fun isReady() = true
        override fun stream(request: BrainRequest) = flow {
            requests += request
            emit(BrainChunk.Token("IDEA\n不该发出"))
            emit(BrainChunk.Done)
        }
        override fun schedule(time: Long) { scheduleCalls += time }
        override fun dismiss() = Unit
        override fun notifyUser() = Unit
        init {
            check(settings.update { it.copy(brain = config) })
            check(settings.update { it.copy(letters = access) })
        }
        fun box() = LetterBox(this, { "本机" }, { arrayOf("fixture") }, settings, store,
            BrainRouter(this, MimicBrain()), sessions, scope) { now }
    }

    @Test fun demotionInLetterBoxClearsThoughtsPendingAndResetsBackgroundSchedule() = runBlocking {
        for (level in listOf(1, 0)) {
            val folder = temp.newFolder("level$level")
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            try {
                with(DemotionFixture(JsonStore(folder), scope)) {
                    val thought = Thought(sessionId, "我打算练琴", start, start + LetterPolicy.MINUTE)
                    val pending = PendingLetters(
                        id = "delivery-1", due = start + LetterPolicy.MINUTE, started = start,
                        remaining = listOf("第二条"), proactive = false, grant = access
                    )
                    val initial = Mailbox(
                        messages = listOf(Letter("第一条", start, dispatch = "delivery-1")),
                        thoughts = listOf(thought), reduced = setOf(2), pending = pending
                    )
                    check(store.write("letters", Mailbox.serializer(), initial))
                    val box = box()
                    assertTrue(access.reflects)
                    box.chooseIntelligence(level)
                    withTimeout(5_000) {
                        while (settings.current().letters.initiativeLevel != level) delay(5)
                    }
                    withTimeout(5_000) {
                        box.state.first {
                            it.messages.map { message -> message.text } == listOf("第一条") &&
                                it.thoughts.isEmpty() && it.pending == null
                        }
                    }
                    val grant = settings.current().letters
                    assertEquals(level, grant.initiativeLevel ?: -1)
                    assertEquals(0L, grant.reflectSince)
                    assertFalse(grant.reflects)
                    assertFalse(grant.uncapped)
                    assertTrue(0L in scheduleCalls)
                    assertEquals(listOf("第一条"), box.state.value.messages.map { it.text })
                    assertTrue(box.state.value.reduced.isEmpty())
                    box.deliver()
                    assertTrue(requests.isEmpty())
                }
            } finally {
                scope.coroutineContext.job.cancelAndJoin()
            }
        }
    }

    @Test fun switchingModelOrAccountClearsConnectedModelAndPreventsSilentReconnect() {
        val store = JsonStore(temp.root)
        val settings = CoreSettingsRepository(store)
        val first = BrainConfig("https://first.invalid/v1", "one")
        val second = BrainConfig("https://second.invalid/v1", "two")
        val firstId = LetterTarget.api(first)!!.id
        val secondId = LetterTarget.api(second)!!.id
        assertTrue(settings.update { it.copy(brain = first) })
        val connected = LetterAccess(since = 0, destination = firstId, cloudSince = 1000, notify = true,
            uncapped = true, reflectSince = 1000, independentChat = true, initiativeLevel = 2,
            useConnectedModel = true)
        assertTrue(settings.update { it.copy(letters = connected) })
        assertTrue(settings.current().letters.reflects)
        assertTrue(settings.update { it.copy(brain = second) })
        val switched = settings.current().letters
        assertFalse(switched.useConnectedModel)
        assertEquals("", switched.destination)
        assertEquals(0L, switched.reflectSince)
        assertFalse(switched.reflects)
        assertFalse(switched.enabled)
        assertSame(switched, switched.connectedTo(firstId, 2000))
        assertSame(switched, switched.connectedTo(secondId, 2000))

        assertTrue(settings.update { it.copy(letters = switched.allowModel(secondId, 3000)) })
        assertTrue(settings.current().letters.useConnectedModel)
        assertTrue(settings.update { it.copy(hapticsEnabled = false) })
        assertTrue(settings.current().letters.useConnectedModel)

        val used = CoreSettings(letters = connected, voice = CoreSettings().voice.copy(accountVoice = true),
            access = CoreSettings().access.copy(accountVision = true))
        val reset = used.resetAccountUses()
        assertFalse(reset.letters.useConnectedModel)
        assertEquals("", reset.letters.destination)
        assertEquals(0L, reset.letters.reflectSince)
        assertFalse(reset.letters.reflects)
        assertFalse(reset.letters.enabled)
        assertFalse(reset.voice.accountVoice)
        assertFalse(reset.access.accountVision)
        assertSame(reset.letters, reset.letters.connectedTo(firstId, 2000))
        assertSame(reset.letters, reset.letters.connectedTo(secondId, 2000))

        val tierThree = CoreSettings().withIntelligence(2)
        assertFalse(tierThree.resetAccountUses().letters.useConnectedModel)
    }
}
