// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.NotificationFilterConfig
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.desk.*
import io.sunaro.app.core.digest.*
import io.sunaro.app.core.evolution.AdaptiveTuner
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InboxPriorityTest {
    @get:Rule val folder = TemporaryFolder()
    private val now = System.currentTimeMillis()
    private val store by lazy { JsonStore(folder.root) }
    private val buffer by lazy { InfoBuffer(store) }
    private val bus = SignalBus()
    private val tuner by lazy { AdaptiveTuner(store, bus) }
    private val sources = InfoSourceRegistry()
    private var allowed = true
    private var config = NotificationFilterConfig()
    private val filter = NotificationFilter { config }
    private val requests = mutableListOf<String>()
    private var during: suspend () -> Unit = {}
    private val model = object : BrainProvider {
        override val mode = BrainMode.CLOUD
        override fun isReady() = true
        override fun stream(request: BrainRequest) = flow {
            requests.add(request.turns.last().content)
            during()
            emit(BrainChunk.Token("""{"headline":"old remote result"}"""))
            emit(BrainChunk.Done)
        }
    }
    private val engine by lazy {
        DigestEngine(buffer, sources, tuner, BrainRouter(model, MimicBrain()), store, filter::includes) { allowed }
    }
    private fun notification(id: String, age: Long, pkg: String = id) = InfoItem(
        id, InfoSourceKind.NOTIFICATION, pkg, pkg, "消息$id", "提醒$id", now - age
    )

    @Test fun priorityIsLocalReversibleAndMatchesDesktop() = runBlocking {
        val urgent = notification("agenda", 250)
        val noisy = notification("noise", 1)
        val missed = notification("phone", 300).copy(kind = InfoSourceKind.CALL_LOG, title = "未接来电")
        val received = missed.copy(id = "received", title = "已接来电", timestamp = now - 2)
        val memo = notification("memo", 500).copy(kind = InfoSourceKind.TRANSCRIPT)
        val input = listOf(noisy, received, urgent, missed, memo)
        buffer.upsertAll(input)
        sources.register(object : InfoSource {
            override val kind = InfoSourceKind.TRANSCRIPT
            override suspend fun pull(since: Long): List<InfoItem> = error("local correction cannot pull")
        })
        assertTrue(tuner.notifyFeedback("agenda", true))
        assertTrue(tuner.notifyFeedback("noise", false))
        val ranked = input.inPriorityOrder(tuner.state.value.pkgImportance)
        assertEquals(listOf(missed, urgent, received, memo, noisy), ranked)
        assertEquals(noisy, buffer.itemsFlow.value.first())
        val digest = engine.rebuildLocal()
        assertTrue(digest.headline.contains("未接"))
        assertTrue(digest.bullets.first().contains("phone"))
        assertTrue(digest.bullets[1].contains("agenda"))
        assertEquals(5, digest.itemCount)
        val desk = DeskStateHolder(store, emptyList())
        desk.publishCurrent(emptyMap(), Mood.CALM, BrainMode.MIMIC, digest, 0)
        assertEquals(digest.bullets, DeskStateHolder(store, emptyList()).snapshot.value.digestBullets)
        repeat(4) { tuner.notifyFeedback("agenda", true) }
        tuner.notifyFeedback("agenda", false)
        assertEquals(InfoPriority.LESS, urgent.priority(tuner.state.value.pkgImportance))
        tuner.resetNotificationPriority("agenda")
        assertEquals(InfoPriority.NORMAL, urgent.priority(AdaptiveTuner(store, bus).state.value.pkgImportance))
        assertTrue(requests.isEmpty())
    }

    @Test fun searchDoesNotChangeHiddenItemsAndEmptyInboxNeverCallsCloud() = runBlocking {
        val items = listOf(notification("a", 1), notification("b", 2)).map { it.copy(threadKey = "thread") }
        buffer.upsertAll(items)
        assertTrue(buffer.markVisible(setOf("a"), true))
        assertEquals(listOf("b"), InfoBuffer(store).all().filterNot { it.handled }.map { it.id })
        assertTrue(engine.rebuildLocal().bullets.any { it.contains("提醒b") })
        buffer.markAllHandled()
        assertTrue(engine.refresh().headline.contains("均已处理"))
        assertTrue(requests.isEmpty())
        buffer.clearHandled(setOf("a"))
        assertEquals("b", InfoBuffer(store).all().single().id)
        buffer.markHandled("b", false)
        assertEquals(1, engine.rebuildLocal().itemCount)
    }

    @Test fun noStaleCloudResultsAfterHandlingOrRevocation() = runBlocking {
        buffer.add(notification("old", 1))
        during = {
            buffer.markAllHandled()
            engine.rebuildLocal()
        }
        assertTrue(withTimeout(3000) { engine.refresh() }.headline.contains("均已处理"))
        buffer.add(notification("new", 0))
        during = { allowed = false }
        assertEquals("LOCAL", engine.refresh().mode)
        assertEquals(2, requests.size)
        assertFalse(requests.last().contains("提醒old"))
        assertTrue(requests.last().contains("提醒new"))
        assertEquals("LOCAL", store.read("digest", Digest.serializer())?.mode)
    }

    @Test fun mutedAndSensitiveCacheIsExcludedFromSummaryAndNotificationQueries() = runBlocking {
        buffer.upsertAll(listOf(notification("private", 1), notification("code", 2).copy(body = "验证码 123456")))
        config = config.copy(mutedPackages = setOf("private"))
        assertEquals(0, engine.refresh().itemCount)
        val context = LiveContextBuilder(buffer, bus, { true }, filter::includes).buildContext("看看通知")
        assertFalse(context.contains("private"))
        assertFalse(context.contains("123456"))
        assertTrue(requests.isEmpty())
    }

    @Test fun failedStorageDoesNotAcknowledgeOrRerank() {
        buffer.add(notification("work", 1))
        for (key in listOf("info_buffer", "adaptive_tuner")) {
            folder.newFolder("$key.json.tmp").resolve("block").writeText("test")
        }
        assertFalse(buffer.markAllHandled())
        assertFalse(tuner.notifyFeedback("work", true))
        assertFalse(buffer.all().single().handled)
        assertFalse(InfoBuffer(store).all().single().handled)
        assertEquals(0.5, tuner.importance("work"), 0.0)
    }
}
