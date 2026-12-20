// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HubSafetyTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun failureToPersistRevocationDoesNotRestoreOldGrantsOnRestart() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.INBOX, Scene.CONTENT, Scene.READING)
            assertTrue(hub.cloud(target))
            check(folder.root.resolve("mobile_hub_v1.json.tmp").mkdir())
            assertFalse(hub.configure(Scene.INBOX, false))
            assertTrue(state.writeFailed)
            assertNull(state.config.cloud)
            hub = newHub()
            hub.load()
            assertTrue(state.config.grants.isEmpty())
            assertNull(state.config.cloud)
            assertTrue(state.writeFailed)
            assertTrue(hub.retrySave())
            assertFalse(state.writeFailed)
        }
    }

    @Test fun independentGenerationsSurviveRestartAndRejectStaleApprovals() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.READING, Scene.LEARNING)
            val values = listOf(3, 5, 6, 8, 10, 11, 1, 7, 9, 18, 4, 6, 8, 14)
            values.forEach { value ->
                tick(61_000)
                sense(value.toDouble())
                assertTrue(hub.feedback(state.light!!, value < 6))
            }
            val study = state.config.reading
            assertEquals(12, study.current.threshold)
            assertEquals(Policy(6, Search.FULL_RANGE), study.review()?.proposed)
            hub = newHub()
            hub.load()
            assertTrue(hub.review(Decision.READING, study.round, Review.APPROVE))
            assertFalse(hub.review(Decision.READING, study.round, Review.APPROVE))
            assertEquals(6, state.config.reading.current.threshold)
            assertEquals(setOf(Scene.READING, Scene.LEARNING), state.config.grants)
            hub = newHub()
            hub.load()
            val approved = state.config.reading
            assertEquals(Search.FULL_RANGE, approved.current.search)
            assertTrue(hub.review(Decision.READING, approved.round, Review.ROLLBACK))
            assertEquals(Policy(12), state.config.reading.current)
            assertNull(state.config.reading.previous)
        }
    }

    @Test fun persistenceErrorsDoNotApplyProposalsOrCreateLabels() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.READING, Scene.LEARNING)
            sense(12.0)
            check(folder.root.resolve("mobile_hub_v1.json.tmp").mkdir())
            assertFalse(hub.feedback(state.light!!, true))
            assertTrue(state.config.reading.labels.isEmpty())
            assertTrue(hub.feedback(state.light!!, true))
            assertEquals(1, state.config.reading.labels.size)
            hub.configure(Scene.LEARNING, false)
            assertTrue(state.config.reading.labels.isEmpty())
            assertNull(state.light)
        }
    }

    @Test fun repeatedAndUpdatedNotificationsMakeOneBillableRequest() = runTest {
        with(HubHarness(this, folder.root)) {
            prepare(Scene.INBOX, Scene.CONTENT, Scene.PRIORITY)
            hub.cloud(target)
            repeat(10) { notice("今天 10:00 讨论", key = "t") }
            notice("推迟到明天 11:30 讨论", key = "t")
            tick(HubQueue.MERGE_MS + 1)
            assertEquals("推迟到明天 11:30 讨论", batches.single().single().body)
            repeat(5) { notice("推迟到明天 11:30 讨论", key = "t") }
            tick(HubQueue.MERGE_MS)
            assertEquals(1, state.used)
            assertEquals(1, state.brief.total)
        }
    }

    @Test fun malformedProfileAndUnapprovedInputsFailClosed() = runTest {
        val store = JsonStore(folder.root)
        check(store.write("mobile_hub_v1", HubConfig.serializer(), HubConfig(
            grants = setOf(Scene.INBOX, Scene.CONTENT), since = 2, contentSince = 1
        )))
        with(HubHarness(this, folder.root)) {
            hub.load()
            assertTrue(state.writeFailed)
            assertFalse(state.config.running)
            assertFalse(hub.configure(Scene.PRIORITY, true))
            assertFalse(hub.cloud(target))
            hub.signal(io.sunaro.app.core.bus.Signal(Topics.INFO_NOTIFICATION, tags = mapOf("verb" to "mute")))
            tick(1)
            assertTrue(device.applied.isEmpty())
        }
    }

    @Test fun allMethodsMustImproveOnBothFixedCriteriaAcrossSeededReplays() {
        val random = kotlin.random.Random(930)
        var passed = 0
        var changed = 0
        for (i in 0 until 2000) {
            val type = Decision.entries[i % Decision.entries.size]
            val cutoff = (type.range step type.step).toList().random(random)
            val labels = List(Study.TOTAL) {
                val value = random.nextInt(type.featureMax + 1)
                Label(value, type.predict(value, cutoff) xor (random.nextInt(20) == 0))
            }
            val study = Study(type, labels = labels)
            val audit = study.review()!!
            if (audit.passed) {
                passed++
                assertTrue(audit.after.beats(audit.before))
                if (audit.proposed.search != study.current.search) {
                    changed++
                    assertTrue(audit.after.beats(audit.incumbentProposal))
                }
                assertTrue(type.accepts(audit.proposed))
            } else assertNull(study.decide(study.round, true))
        }
        assertTrue(passed > changed)
        assertTrue(changed > 0)
        println("Synthetic rounds=2000 passed=$passed changed_search=$changed")
    }
}
