// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.NotificationFilterConfig
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.desk.*
import io.sunaro.app.core.digest.*
import io.sunaro.app.core.evolution.AdaptiveTuner
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.voice.VoiceConfig
import io.sunaro.app.core.voice.VoiceVendor
import io.sunaro.app.plugins.infotap.transcriptEndpoint
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class DeskSyncTest {
    @get:Rule val temp = TemporaryFolder()
    private val store by lazy { JsonStore(temp.root) }
    private val first = InboxAccess.folderId("content://fixture/one")
    private val second = InboxAccess.folderId("content://fixture/two")
    private var grants = InboxAccess(true, true, first)
    private val buffer by lazy { InfoBuffer(store) { grants } }
    private val sources = InfoSourceRegistry()
    private var cloud = false
    private var requests = 0
    private var during: () -> Unit = {}
    private val engine by lazy {
        val provider = object : BrainProvider {
            override val mode = BrainMode.CLOUD
            override fun isReady() = true
            override fun stream(request: BrainRequest) = flow {
                requests++
                during()
                emit(BrainChunk.Token("""{"headline":"late fixture"}"""))
                emit(BrainChunk.Done)
            }
        }
        DigestEngine(buffer, sources, AdaptiveTuner(store, SignalBus()), BrainRouter(provider, MimicBrain()), store) { cloud }
    }

    private fun row(id: String, kind: InfoSourceKind = InfoSourceKind.NOTIFICATION) =
        InfoItem(id, kind, "fixture", "fixture", if (kind == InfoSourceKind.CALL_LOG) "未接来电" else "sample", id)

    @Test fun restartAndRevocationHideCacheWithoutChangingHiddenHandledState() = runBlocking {
        val raw = InfoBuffer(store)
        raw.upsertAll(listOf(
            row("old"), row("missed", InfoSourceKind.CALL_LOG),
            row("transcript:$first:file", InfoSourceKind.TRANSCRIPT),
            row("transcript:$second:file", InfoSourceKind.TRANSCRIPT),
            row("transcript:legacy", InfoSourceKind.TRANSCRIPT)
        ))
        store.write("digest", Digest.serializer(), Digest("stale", listOf("stale"), 5))
        assertTrue(buffer.all().isEmpty())
        assertEquals(0, engine.digest.value.itemCount)
        assertEquals(3, engine.reconcile().itemCount)
        assertEquals(3, buffer.count.value)
        grants = InboxAccess(calls = true)
        assertEquals(1, engine.reconcile().itemCount)
        assertEquals("missed", buffer.all().single().id)
        buffer.markAllHandled()
        buffer.clearHandled()
        grants = InboxAccess(folder = second, notifications = true, filter = NotificationFilterConfig(mutedPackages = setOf("fixture")))
        assertEquals(1, engine.reconcile().itemCount)
        assertEquals("transcript:$second:file", buffer.all().single().id)
        grants = InboxAccess()
        assertEquals(0, engine.reconcile().itemCount)
        assertEquals(0, buffer.count.value)
        assertTrue(buffer.since(0).isEmpty())
        grants = InboxAccess(notifications = true)
        assertEquals(1, engine.reconcile().itemCount)
        assertFalse(buffer.all().single().handled)
        assertEquals(0, requests)
    }

    @Test fun sourceOrCloudReplyAfterRevocationCannotRepopulateDigest() = runBlocking {
        sources.register(object : InfoSource {
            override val kind = InfoSourceKind.CALL_LOG
            override suspend fun pull(since: Long): List<InfoItem> {
                grants = grants.copy(calls = false)
                return listOf(row("late-call", kind))
            }
        })
        buffer.add(row("notice"))
        cloud = true
        during = { grants = InboxAccess() }
        assertEquals(0, engine.refresh().itemCount)
        assertEquals(1, requests)
        assertTrue(buffer.all().isEmpty())
        assertEquals("LOCAL", store.read("digest", Digest.serializer())?.mode)
        assertEquals(listOf("notice"), InfoBuffer(store).all().map { it.id })
    }

    @Test fun clearedItemsStayRemovedAfterSourceResyncButNewArrivalsRemainVisible() {
        val old = row("fixture-old-key", InfoSourceKind.CALL_LOG)
        val fresh = old.copy(id = "fixture-new-key")
        val first = InfoBuffer(store)
        first.add(old)
        first.markHandled(old.id)
        assertTrue(first.clearHandled(setOf(old.id)))
        assertFalse(store.fileFor("info_buffer").readText().contains(old.id))
        val restarted = InfoBuffer(store)
        restarted.upsertAll(listOf(old, fresh))
        assertEquals(listOf(fresh), restarted.all())
        assertEquals(1, restarted.count.value)
    }

    @Test fun passiveArrivalsAndMarksRebuildWithoutPullOrCloud() = runBlocking {
        val job = engine.observeInbox(this)
        try {
            cloud = true
            buffer.add(row("local"))
            withTimeout(3000) { engine.digest.first { it.itemCount == 1 } }
            buffer.markHandled("local")
            withTimeout(3000) { engine.digest.first { it.headline.contains("均已处理") } }
            assertEquals(0, requests)
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test fun queuedWorkerDoesNotOverwriteNewDigestAndCorrectionsSkipBatteryDebounce() = runTest {
        val events = mutableListOf<DeskSnapshot>()
        val desk = DeskStateHolder(store, listOf(object : SurfacePublisher {
            override suspend fun publish(snapshot: DeskSnapshot) { events.add(snapshot) }
        }))
        val old = LocalDigestComposer.compose(listOf(row("old")))
        val live = MutableStateFlow(old)
        val mode = MutableStateFlow(BrainMode.MIMIC)
        desk.start(backgroundScope, MutableStateFlow(emptyMap()), MutableStateFlow(Mood.CALM), mode, live, MutableStateFlow(0))
        runCurrent()
        assertEquals(old.bullets, events.single().digestBullets)
        mode.value = BrainMode.CLOUD
        runCurrent()
        assertEquals(1, events.size)
        live.value = LocalDigestComposer.compose(emptyList())
        runCurrent()
        assertEquals(live.value.bullets, events.last().digestBullets)
        desk.publishCurrent(emptyMap(), Mood.CALM, mode.value, old, 0)
        advanceTimeBy(2000)
        assertTrue(events.drop(1).all { it.digestBullets == live.value.bullets })
        assertEquals(live.value.headline, DeskStateHolder(store, emptyList()).snapshot.value.digestHeadline)
        desk.stop()
    }

    @Test fun folderTranscriptionOnlyReusesSameSecureOrigin() {
        val main = BrainConfig("https://one.invalid/v1/chat/completions")
        fun route(raw: String, separate: Boolean = false) = transcriptEndpoint(
            CoreSettings(brain = main, voice = VoiceConfig(VoiceVendor.OPENAI_COMPAT, raw)), separate)
        assertEquals("https://one.invalid/v1/audio/transcriptions", route("https://one.invalid/v1"))
        assertNull(route("https://two.invalid/api"))
        assertNull(route("https://one.invalid:8888/v1"))
        assertNull(route("http://two.invalid/api", true))
        assertNull(route("https://two.invalid/api?q=x", true))
        assertEquals("https://two.invalid/api/audio/transcriptions", route("https://two.invalid/api", true))
    }
}
