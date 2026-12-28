// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.brain.BrainConfig
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.notebook.NoteRepository
import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.withIntelligence
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.UUID
import javax.crypto.KeyGenerator

class RoutineSafetyRegressionTest {
    @get:Rule val temp = TemporaryFolder()

    private class Fixture(
        private val directory: File,
        private val cipher: HistoryCipher,
        var now: Long = LocalDateTime.of(2026, 12, 14, 10, 0)
            .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli(),
        queue: RoutineWorkQueue? = null
    ) : MailDelivery {
        private val store = JsonStore(directory, cipher)
        val settings = CoreSettingsRepository(store)
        val notes = NoteRepository(store)
        private val scheduler = queue?.let { RoutineScheduler(store = store, queue = it, clock = { now }) }
        val tools = NimTools(
            lock = Mutex(), load = { box }, save = ::save,
            delivery = this, notify = { false }, clock = { now }, access = { settings.current().letters },
            authority = settings.routineAuthority, scheduler = scheduler, notes = notes
        )
        val box get() = checkNotNull(store.read("letters", Mailbox.serializer()))
        val routine get() = box.routines.single()
        val noteIds get() = notes.index.value.notes.map { it.id }.toSet()

        fun reopen() = Fixture(directory, cipher, now)

        fun persist(mailbox: Mailbox) {
            check(store.write("letters", Mailbox.serializer(), mailbox))
        }

        private fun save(updated: Mailbox): Boolean {
            val previous = box
            if (!store.write("letters", Mailbox.serializer(), updated)) return false
            scheduler?.reconcile(previous, updated, settings.current().letters)
            return true
        }

        suspend fun create() {
            scheduler?.let { settings.bindRoutineScheduler(it) }
            check(settings.update {
                it.copy(letters = it.letters.allowModel(LetterTarget.ACCOUNT, now)).withIntelligence(2)
            })
            persist(Mailbox())
            check(tools.saveRoutine(NimRoutine(
                title = "工作清单", createdAt = now, schedule = RoutineSchedule.DAILY_MORNING,
                steps = listOf(
                    RoutineStep(RoutineStepKind.READ_PENDING_TASKS), RoutineStep(RoutineStepKind.READ_MONITORS),
                    RoutineStep(RoutineStepKind.CREATE_NOTE_DRAFT)
                )
            )))
        }

        // Capture exactly the first review's selection and token, like a still-open confirmation sheet.
        suspend fun review(): suspend () -> Boolean {
            val id = routine.id
            val selected = setOf(RoutineStepKind.CREATE_NOTE_DRAFT)
            val first = checkNotNull(tools.beginRoutineTrust(id, selected, disclaimerAccepted = true))
            return {
                now += 1_000
                tools.grantRoutineTrust(id, selected, first.firstConfirmedAt, disclaimerAccepted = true,
                    grantEpoch = first.grantEpoch)
            }
        }

        suspend fun approve() {
            val confirm = review()
            assertTrue(confirm())
            assertTrue(settings.routineAuthority.isCurrent(routine))
        }

        suspend fun assertNoWrite() {
            val before = noteIds
            now += 1_000
            // A read-only summary may still run while the write requires confirmation.
            tools.executeRoutine(routine.id)
            assertEquals(before, noteIds)
            assertEquals(before, reopen().noteIds)
            assertTrue(routine.history.all { run ->
                run.trustedAutoSteps == 0 && run.receipts.none {
                    it.stepKind == RoutineStepKind.CREATE_NOTE_DRAFT && it.autoExecuted
                }
            })
        }

        suspend fun writeNote(workId: UUID? = null): RoutineActionReceipt {
            val before = noteIds
            if (workId == null) now += 1_000
            assertTrue(tools.executeRoutine(routine.id, workId))
            val run = routine.history.first()
            assertEquals(RoutineRunMode.EXECUTE, run.mode)
            assertEquals(1, run.trustedAutoSteps)
            val receipt = run.receipts.single { it.stepKind == RoutineStepKind.CREATE_NOTE_DRAFT }
            assertTrue(receipt.autoExecuted)
            assertEquals(RoutineRollbackState.PENDING, receipt.rollbackState)
            assertFalse(receipt.targetId in before)
            assertEquals(before + receipt.targetId, noteIds)
            return receipt
        }

        override fun schedule(time: Long) = Unit
        override fun dismiss() = Unit
        override fun notifyUser() { error("Unexpected notification") }
    }

    private suspend fun fixture(queue: RoutineWorkQueue? = null): Fixture {
        val key = KeyGenerator.getInstance("AES").generateKey()
        return Fixture(temp.newFolder(), HistoryCipher { key }, queue = queue).apply { create() }
    }

    @Test fun restoringTierBeforeAnyObserverRunsStillRequiresFreshTrustAfterRestart() = runBlocking {
        val env = fixture()
        env.approve()
        val previous = env.routine
        val access = env.settings.current().letters
        assertTrue(env.settings.update { it.withIntelligence(0) })
        assertTrue(env.settings.update { it.withIntelligence(2) })
        assertEquals(access, env.settings.current().letters)

        with(env.reopen()) {
            assertEquals(previous, routine)
            assertFalse(settings.routineAuthority.isCurrent(routine))
            assertNoWrite()
            approve()
            assertNotEquals(previous.trustGrant!!.grantEpoch, routine.trustGrant!!.grantEpoch)
            writeNote()
            assertEquals(noteIds, reopen().noteIds)
        }
    }

    @Test fun switchingDestinationAndBackBetweenConfirmationsInvalidatesTheOpenReview() = runBlocking {
        with(fixture()) {
            val confirm = review()
            val original = settings.current().letters
            val other = checkNotNull(LetterTarget.api(BrainConfig("https://fixture.invalid/v1", "other")))
            assertTrue(settings.update { it.copy(letters = original.copy(destination = other.id)) })
            assertTrue(settings.update { it.copy(letters = original) })
            assertFalse(confirm())
            assertNull(routine.trustGrant)
            approve()
            val restoredReview = reopen()
            assertTrue(restoredReview.settings.routineAuthority.isCurrent(restoredReview.routine))
        }
    }

    @Test fun reorderingOnlyTheReadStepsRequiresASecondReviewOfTheActualPlan() = runBlocking {
        with(fixture()) {
            val confirm = review()
            val (tasks, monitors, note) = routine.steps
            val changed = routine.copy(steps = listOf(monitors, tasks, note))
            assertTrue(changed.valid())
            persist(box.copy(routines = listOf(changed)))
            assertFalse(confirm())
            assertNull(routine.trustGrant)
            approve()
            assertEquals(changed.steps, routine.steps)
            val receipt = writeNote()
            assertNotNull(notes.previewNote(receipt.targetId))
        }
    }

    @Test fun revokedMailboxCannotRunUnderANewApprovalForTheSameRoutine() = runBlocking {
        val env = fixture()
        env.approve()
        val old = env.box
        assertTrue(env.tools.revokeRoutineTrust(env.routine.id))
        env.approve()
        val current = env.box
        env.persist(old)
        env.reopen().assertNoWrite()
        env.persist(current)
        val restored = env.reopen()
        val receipt = restored.writeNote()
        assertNotNull(restored.notes.previewNote(receipt.targetId))
    }

    @Test fun offlineKeepsLocalReadsButReconnectNeedsFreshWriteConsent() = runBlocking {
        val pending = mutableMapOf<String, Pair<UUID, Long>>()
        val queue = object : RoutineWorkQueue {
            override fun schedule(routineId: String, workId: UUID, due: Long) {
                pending[routineId] = workId to due
            }
            override fun cancel(routineId: String) { pending.remove(routineId) }
        }
        with(fixture(queue)) {
            approve()
            val id = routine.id
            val old = pending.getValue(id)
            val before = noteIds
            assertTrue(settings.update { it.copy(letters = it.letters.offline()) })
            val (work, due) = pending.getValue(id)
            assertEquals(old.second, due)
            assertNotEquals(old.first, work)
            now = due
            assertFalse(tools.executeRoutine(id, old.first))
            assertTrue(tools.canAutoExecuteStepInBackground(id, RoutineStepKind.READ_PENDING_TASKS))
            assertFalse(tools.canAutoExecuteStepInBackground(id, RoutineStepKind.CREATE_NOTE_DRAFT))
            assertTrue(tools.executeRoutine(id, work))
            assertFalse(tools.executeRoutine(id, work))
            assertEquals(2, routine.history.single().autoSteps)
            assertTrue(routine.history.single().receipts.isEmpty())
            assertTrue(pending.getValue(id).second > due)
            assertEquals(before, noteIds)
            assertTrue(settings.update { it.copy(letters = it.letters.allowModel(LetterTarget.ACCOUNT, now)) })
            assertNoWrite()
            assertTrue(settings.update { it.withIntelligence(0) })
            assertTrue(pending.isEmpty())
            assertFalse(tools.executeRoutine(id))
            assertTrue(settings.update { it.withIntelligence(2) })
            assertNoWrite()
            approve()
            writeNote()
            Unit
        }
    }

    @Test fun pausedPreviewCannotPersistOrDeleteOrClaimUndo() = runBlocking {
        with(fixture()) {
            approve()
            val receipt = writeNote()
            val run = routine.history.single()
            val id = routine.id
            val snapshot = box.copy(paused = true, pauseRevision = 1)
            persist(snapshot)
            val preview = RoutineRunRecord(now + 10, RoutineRunMode.DRY_RUN, "试跑", 0, 0)
            assertFalse(tools.recordRoutineRun(id, preview))
            assertFalse(tools.setRoutinePaused(id, true))
            assertFalse(tools.removeRoutine(id))
            assertFalse(tools.undoRoutineReceipt(id, run.at, receipt.id))
            assertEquals(snapshot.copy(pauseRevision = box.pauseRevision), box)
            persist(snapshot.copy(paused = false))
            assertFalse(tools.recordRoutineRun(id, preview, revision = box.pauseRevision + 1))
            assertTrue(tools.undoRoutineReceipt(id, run.at, receipt.id))
        }
    }

    @Test fun delayedWorkerFromBeforePauseCannotClaimTheRescheduledSlot() = runBlocking {
        val pending = mutableMapOf<String, Pair<UUID, Long>>()
        val queue = object : RoutineWorkQueue {
            override fun schedule(routineId: String, workId: UUID, due: Long) {
                pending[routineId] = workId to due
            }
            override fun cancel(routineId: String) { pending.remove(routineId) }
        }
        with(fixture(queue)) {
            approve()
            val id = routine.id
            val (oldWork, due) = pending.getValue(id)
            assertTrue(tools.setRoutinePaused(id, true))
            assertFalse(id in pending)
            assertTrue(tools.setRoutinePaused(id, false))
            val (newWork, newDue) = pending.getValue(id)
            assertNotEquals(oldWork, newWork)
            assertEquals(due, newDue)

            now = due
            val before = noteIds
            assertFalse(tools.executeRoutine(id, oldWork))
            assertEquals(before, noteIds)
            val receipt = writeNote(newWork)
            assertFalse(tools.executeRoutine(id, newWork))
            assertEquals(before + receipt.targetId, reopen().noteIds)
        }
    }

    @Test fun undoCannotBeRedirectedToASeparateIdenticalNoteOnReload() = runBlocking {
        val env = fixture()
        env.approve()
        val receipt = env.writeNote()
        val original = checkNotNull(env.notes.previewNote(receipt.targetId))
        val other = env.notes.createNote(original.title, original.content)
        assertNotEquals(original.id, other.id)
        assertEquals(receipt.expectedContentHash, env.notes.contentHash(other.title, other.content))
        val redirected = receipt.copy(targetId = other.id, expectedUpdatedAt = other.updatedAt)
        val run = env.routine.history.single()
        val changed = run.copy(receipts = run.receipts.map { if (it.id == receipt.id) redirected else it })
        env.persist(env.box.copy(routines = listOf(env.routine.copy(history = listOf(changed)))))

        with(env.reopen()) {
            assertTrue(settings.routineAuthority.canUndo(routine.id, run.at, receipt))
            assertFalse(settings.routineAuthority.canUndo(routine.id, run.at, redirected))
            assertFalse(tools.undoRoutineReceipt(routine.id, run.at, receipt.id))
            assertEquals(original, notes.previewNote(original.id))
            assertEquals(other, notes.previewNote(other.id))
        }
    }

    @Test fun editAndUndoInTheEditorStillProtectsTheDraftAfterRestart() = runBlocking {
        val env = fixture()
        env.approve()
        val receipt = env.writeNote()
        val original = checkNotNull(env.notes.selectNote(receipt.targetId))
        assertEquals(original.updatedAt, receipt.expectedUpdatedAt)
        env.notes.updateNote(original.title, original.content + "\n补充清单")
        assertTrue(env.notes.undo())

        with(env.reopen()) {
            val restored = checkNotNull(notes.previewNote(original.id))
            assertEquals(original.copy(updatedAt = restored.updatedAt), restored)
            assertTrue(restored.updatedAt > original.updatedAt)
            val at = routine.history.single().at
            assertFalse(tools.undoRoutineReceipt(routine.id, at, receipt.id))
            val saved = routine.history.single().receipts.single { it.id == receipt.id }
            assertEquals(RoutineRollbackState.SKIPPED_MODIFIED, saved.rollbackState)
            assertEquals(restored, reopen().notes.previewNote(original.id))

            val untouched = writeNote()
            assertTrue(tools.undoRoutineReceipt(routine.id, routine.history.first().at, untouched.id))
            val after = reopen()
            assertNull(after.notes.previewNote(untouched.targetId))
            assertEquals(restored, after.notes.previewNote(original.id))
        }
    }

    @Test fun editingRoutineUnconditionallyInvalidatesExistingTrustGrant() = runBlocking {
        val env = fixture()
        env.approve()
        val before = env.routine
        assertNotNull(before.trustGrant)
        assertTrue(env.settings.routineAuthority.isCurrent(before))

        val updated = env.tools.updateRoutine(
            routineId = before.id,
            title = "工作日早晨汇总（已改）",
            schedule = RoutineSchedule.WEEKDAY_MORNING,
            steps = before.steps + RoutineStep(RoutineStepKind.READ_SMART_HOME),
            customMinute = 9 * 60 + 15
        )
        assertTrue(updated)
        val after = env.routine
        assertNull(after.trustGrant)
        assertEquals("工作日早晨汇总（已改）", after.title)
        assertEquals(9 * 60 + 15, after.customMinute)
        assertEquals("工作日 09:15", after.scheduleDisplayLabel())
        assertFalse(env.settings.routineAuthority.isCurrent(before))
        assertFalse(env.settings.routineAuthority.isCurrent(after))
        env.assertNoWrite()
    }

    @Test fun customMinuteEnforcesDaytimeBoundsAndWeekdayScheduling() {
        val base = NimRoutine(
            title = "晨间检查",
            schedule = RoutineSchedule.WEEKDAY_MORNING,
            steps = listOf(RoutineStep(RoutineStepKind.READ_SMART_HOME))
        )
        assertTrue(base.copy(customMinute = 8 * 60).valid())
        assertTrue(base.copy(customMinute = 21 * 60 + 59).valid())
        assertFalse(base.copy(customMinute = 7 * 60 + 59).valid())
        assertFalse(base.copy(customMinute = 22 * 60).valid())

        val zone = ZoneId.of("UTC")
        // Saturday 2026-12-19 10:00 UTC -> next weekday slot must land on Monday 2026-12-21 09:15 UTC.
        val sat = LocalDateTime.of(2026, 12, 19, 10, 0).atZone(zone).toInstant().toEpochMilli()
        val expectedMon = LocalDateTime.of(2026, 12, 21, 9, 15).atZone(zone).toInstant().toEpochMilli()
        assertEquals(expectedMon, RoutineScheduler.nextDue(RoutineSchedule.WEEKDAY_MORNING, sat, zone, customMinute = 9 * 60 + 15))
    }

    @Test fun readSmartHomeIsReadOnlyAndNeverTrustsControlDevice() = runBlocking {
        assertTrue(RoutineStepKind.READ_SMART_HOME.autoRunnable)
        assertFalse(RoutineStepKind.READ_SMART_HOME.canTrust)
        assertEquals(RoutineStepRisk.READ_ONLY, RoutineStepKind.READ_SMART_HOME.risk)
        assertFalse(RoutineStepKind.CONTROL_HOME_DEVICE.autoRunnable)
        assertFalse(RoutineStepKind.CONTROL_HOME_DEVICE.canTrust)

        val parsed = NimRoutines.parse("保存例行任务：每天晚上查看智能家居状态") as? RoutineCommand.SaveRule
        assertNotNull(parsed)
        assertTrue(parsed!!.steps.any { it.kind == RoutineStepKind.READ_SMART_HOME })
        assertTrue(parsed.steps.none { it.kind == RoutineStepKind.CONTROL_HOME_DEVICE })

        val dir = temp.newFolder()
        val cipher = HistoryCipher { KeyGenerator.getInstance("AES").generateKey() }
        val store = JsonStore(dir, cipher)
        val settings = CoreSettingsRepository(store)
        val now = LocalDateTime.of(2026, 12, 14, 10, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val nodes = listOf(
            io.sunaro.app.core.world.PhysicalNode(
                id = "n1", adapterId = "ha",
                protocol = io.sunaro.app.core.world.WorldProtocol.HOME_ASSISTANT,
                kind = io.sunaro.app.core.world.NodeKind.LIGHT, name = "客厅灯",
                state = mapOf("state" to "on")
            ),
            io.sunaro.app.core.world.PhysicalNode(
                id = "n2", adapterId = "ha",
                protocol = io.sunaro.app.core.world.WorldProtocol.HOME_ASSISTANT,
                kind = io.sunaro.app.core.world.NodeKind.LIGHT, name = "阳台灯",
                state = mapOf("state" to "unavailable")
            )
        )
        val delivery = object : MailDelivery {
            override fun schedule(time: Long) {}
            override fun part(time: Long) {}
            override fun task(id: String, at: Long, cloud: Boolean, replace: Boolean) {}
            override fun monitor(enabled: Boolean) {}
            override fun dismiss() {}
            override fun dismissMail() {}
            override fun notifyUser() {}
        }
        store.write("letters", Mailbox.serializer(), Mailbox())
        val tools = NimTools(
            lock = Mutex(),
            load = { store.read("letters", Mailbox.serializer()) ?: Mailbox() },
            save = { store.write("letters", Mailbox.serializer(), it) },
            delivery = delivery,
            notify = { false },
            clock = { now },
            access = { settings.current().letters },
            authority = settings.routineAuthority,
            worldNodes = { nodes }
        )
        check(settings.update { it.copy(letters = LetterAccess(initiativeLevel = 1)) })
        assertTrue(tools.saveRoutine(NimRoutine(
            title = "家居巡检",
            schedule = RoutineSchedule.MANUAL_ONLY,
            steps = listOf(RoutineStep(RoutineStepKind.READ_SMART_HOME), RoutineStep(RoutineStepKind.CONTROL_HOME_DEVICE))
        )))
        val id = checkNotNull(store.read("letters", Mailbox.serializer())).routines.single().id
        assertTrue(tools.executeRoutine(id))
        val run = checkNotNull(store.read("letters", Mailbox.serializer())).routines.single().history.single()
        assertTrue(run.summary.contains("智能家居设备 2 台（在线 1 台）"))
        assertEquals(1, run.confirmationSteps)
    }
}
