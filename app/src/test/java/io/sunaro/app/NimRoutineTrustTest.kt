// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.LetterAccess
import io.sunaro.app.core.letters.Mailbox
import io.sunaro.app.core.letters.MailDelivery
import io.sunaro.app.core.letters.NimRoutine
import io.sunaro.app.core.letters.NimRoutines
import io.sunaro.app.core.letters.NimTools
import io.sunaro.app.core.letters.RoutineActionReceipt
import io.sunaro.app.core.letters.RoutineAuthority
import io.sunaro.app.core.letters.RoutineRollbackKind
import io.sunaro.app.core.letters.RoutineRollbackState
import io.sunaro.app.core.letters.RoutineRunMode
import io.sunaro.app.core.letters.RoutineRunRecord
import io.sunaro.app.core.letters.RoutineSchedule
import io.sunaro.app.core.letters.RoutineStep
import io.sunaro.app.core.letters.RoutineStepKind
import io.sunaro.app.core.letters.RoutineStepRisk
import io.sunaro.app.core.letters.RoutineTrustGrant
import io.sunaro.app.core.letters.RoutineTrustStatus
import io.sunaro.app.core.letters.effectiveRoutineTier
import io.sunaro.app.core.letters.routineTierLabel
import io.sunaro.app.core.notebook.NoteRepository
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDateTime
import java.time.ZoneId
import javax.crypto.KeyGenerator

class NimRoutineTrustTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private inner class TestEnv {
        var box = Mailbox()
        var now = LocalDateTime.of(2026, 12, 14, 10, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        var access = LetterAccess(initiativeLevel = 2).allowModel("deepseek-account", now)
        private val key = KeyGenerator.getInstance("AES").generateKey()
        private val store = JsonStore(tempFolder.newFolder(), HistoryCipher { key })
        val notes = NoteRepository(store)
        val local = setOf(RoutineStepKind.CREATE_NOTE_DRAFT)
        private val delivery = object : MailDelivery {
            override fun schedule(time: Long) = Unit
            override fun dismiss() = Unit
            override fun notifyUser() = Unit
        }
        val tools = NimTools(
            lock = Mutex(),
            load = { box },
            save = { box = it; true },
            delivery = delivery,
            notify = { false },
            clock = { now },
            access = { access },
            authority = RoutineAuthority(store) { now },
            notes = notes
        )

        suspend fun approve(id: String): RoutineTrustGrant {
            val first = checkNotNull(tools.beginRoutineTrust(id, local, disclaimerAccepted = true))
            now += 1_000L
            assertTrue(tools.grantRoutineTrust(id, local, first.firstConfirmedAt, true, first.grantEpoch))
            val routine = box.routines.single { it.id == id }
            assertTrue(tools.isRoutineTrustCurrent(routine))
            return checkNotNull(routine.trustGrant).also { assertEquals(first.expiresAt, it.expiresAt) }
        }
    }

    private fun multiWriteRoutine(now: Long, id: String = "routine-multi"): NimRoutine = NimRoutine(
        id = id,
        title = "早间全流程规则",
        schedule = RoutineSchedule.WEEKDAY_MORNING,
        steps = listOf(
            RoutineStep(RoutineStepKind.READ_CALENDAR),
            RoutineStep(RoutineStepKind.CREATE_NOTE_DRAFT, allowAutoRun = false),
            RoutineStep(RoutineStepKind.OPEN_CALENDAR_DRAFT, allowAutoRun = false),
            RoutineStep(RoutineStepKind.CONTROL_HOME_DEVICE, allowAutoRun = false)
        ),
        createdAt = now
    )

    @Test
    fun tierMatrixAndStepRiskClassification() {
        assertEquals(1, effectiveRoutineTier(null))
        assertEquals(1, effectiveRoutineTier(LetterAccess(initiativeLevel = null)))
        assertEquals(0, effectiveRoutineTier(LetterAccess(initiativeLevel = 0)))
        assertEquals(1, effectiveRoutineTier(LetterAccess(initiativeLevel = 1)))
        assertEquals(2, effectiveRoutineTier(LetterAccess(initiativeLevel = 2)))
        assertEquals(0, effectiveRoutineTier(LetterAccess(initiativeLevel = -1)))
        assertEquals(0, effectiveRoutineTier(LetterAccess(initiativeLevel = 99)))
        assertEquals("0 档纯手动", routineTierLabel(0))
        assertEquals("1 档只读自动", routineTierLabel(1))
        assertEquals("2 档可配置信任列表", routineTierLabel(2))

        assertEquals(RoutineStepRisk.READ_ONLY, RoutineStepKind.READ_CALENDAR.risk)
        assertEquals(RoutineStepRisk.LOCAL_WRITE, RoutineStepKind.CREATE_NOTE_DRAFT.risk)
        assertEquals(RoutineStepRisk.EXTERNAL_EFFECT, RoutineStepKind.OPEN_CALENDAR_DRAFT.risk)
        assertEquals(RoutineStepRisk.EXTERNAL_EFFECT, RoutineStepKind.SEND_MAIL_DRAFT.risk)
        assertEquals(RoutineStepRisk.EXTERNAL_EFFECT, RoutineStepKind.CONTROL_HOME_DEVICE.risk)
        assertFalse(RoutineStepKind.OPEN_CALENDAR_DRAFT.isBackgroundSafe)
        assertTrue(RoutineStepKind.CREATE_NOTE_DRAFT.isBackgroundSafe)

        // Tier 0 dryRun keeps every step manual.
        val now = 1_800_000_000_000L
        val r = multiWriteRoutine(now)
        val t0 = NimRoutines.dryRun(r, Mailbox(), now, tier = 0)
        assertEquals(0, t0.autoPreviewLines.size)
        assertEquals(4, t0.confirmStepLabels.size)

        // Tier 1 dryRun allows only read-only step.
        val t1 = NimRoutines.dryRun(r, Mailbox(), now, tier = 1)
        assertEquals(1, t1.autoPreviewLines.size)
        assertEquals(3, t1.confirmStepLabels.size)

        // Cloud revocation leaves the read policy intact. Dispatch separately checks source consent.
        val readStep = RoutineStep(RoutineStepKind.READ_CALENDAR)
        assertTrue(r.effectiveAutoRunFor(readStep, now, tier = 1, boxPaused = false))
        assertFalse(r.effectiveAutoRunFor(readStep, now, tier = 1, boxPaused = true))
        assertFalse(r.copy(paused = true).effectiveAutoRunFor(readStep, now, tier = 1, boxPaused = false))
        assertTrue(r.effectiveAutoRunFor(readStep, now, tier = 1, boxPaused = false, cloudRevoked = true))
        assertFalse(r.effectiveAutoRunFor(readStep, now, tier = 1, boxPaused = true, cloudRevoked = true))
        assertFalse(r.effectiveAutoRunFor(readStep, now, tier = 99, boxPaused = false))
        assertFalse(r.effectiveAutoRunFor(readStep, now, tier = 0, boxPaused = false))

        // Invalid upper tier dryRun classifies all steps as manual.
        val t99 = NimRoutines.dryRun(r, Mailbox(), now, tier = 99)
        assertTrue(t99.autoPreviewLines.isEmpty())
        assertEquals(4, t99.confirmStepLabels.size)
    }

    @Test
    fun antiForgeryCorpusFailsClosedWithoutThrowing() {
        val now = 1_800_000_000_000L
        val routine = multiWriteRoutine(now)
        val validGrant = NimRoutines.createTrustGrant(
            routine = routine,
            selectedStepKinds = setOf(RoutineStepKind.CREATE_NOTE_DRAFT),
            grantedAt = now,
            firstConfirmedAt = now - 30_000L,
            disclaimerAccepted = true,
            grantEpoch = 1L,
            previousReviewCount = 0
        )!!

        val forgedCases = listOf(
            "bad hash" to validGrant.copy(confirmedRiskHash = "a".repeat(64)),
            "short hash" to validGrant.copy(confirmedRiskHash = "deadbeef"),
            "Long.MAX_VALUE expiry" to validGrant.copy(expiresAt = Long.MAX_VALUE),
            "8-day TTL" to validGrant.copy(expiresAt = now + RoutineTrustGrant.DEFAULT_TTL_MS + 86_400_000L),
            "zero grantedAt" to validGrant.copy(grantedAt = 0L),
            "stale firstConfirmedAt" to validGrant.copy(firstConfirmedAt = now - RoutineTrustGrant.MAX_CONFIRM_WINDOW_MS - 1L),
            "future firstConfirmedAt" to validGrant.copy(firstConfirmedAt = now + 1L),
            "disclaimer false" to validGrant.copy(externalDisclaimerAccepted = false),
            "tier != 2" to validGrant.copy(tierAtGrant = 1),
            "negative reviewCount" to validGrant.copy(reviewCount = -1),
            "negative grantEpoch" to validGrant.copy(grantEpoch = -1L),
            "read-only kind" to validGrant.copy(trustedStepKinds = setOf(RoutineStepKind.READ_CALENDAR)),
            "missing step kind" to validGrant.copy(trustedStepKinds = setOf(RoutineStepKind.SEND_MAIL_DRAFT)),
            "forged revokedAt=0" to validGrant.copy(revokedAt = 0L),
            "forged revokedAt=-5" to validGrant.copy(revokedAt = -5L),
            "wrong version" to validGrant.copy(version = 99)
        )

        for ((label, grant) in forgedCases) {
            val encoded = CoreJson.encodeToString(NimRoutine.serializer(), routine.copy(trustGrant = grant))
            val decoded = CoreJson.decodeFromString(NimRoutine.serializer(), encoded)
            assertEquals("case=$label", RoutineTrustStatus.INVALID_FORGED, decoded.trustStatus(now, 2, false))
            assertNull("case=$label normalized must purge invalid grant", decoded.normalized().trustGrant)
            assertFalse("case=$label must never auto-run", decoded.effectiveAutoRunFor(RoutineStep(RoutineStepKind.CREATE_NOTE_DRAFT), now, 2, false))
        }

        // Cross-routine replay must fail.
        val other = routine.copy(id = "other-id")
        assertEquals(RoutineTrustStatus.INVALID_FORGED, other.copy(trustGrant = validGrant).trustStatus(now, 2, false))

        // Post-grant mutations (title, schedule, step order) must invalidate the grant.
        assertEquals(RoutineTrustStatus.INVALID_FORGED, routine.copy(title = "篡改标题", trustGrant = validGrant).trustStatus(now, 2, false))
        assertEquals(RoutineTrustStatus.INVALID_FORGED, routine.copy(schedule = RoutineSchedule.MANUAL_ONLY, trustGrant = validGrant).trustStatus(now, 2, false))
        assertEquals(RoutineTrustStatus.INVALID_FORGED, routine.copy(steps = routine.steps.reversed(), trustGrant = validGrant).trustStatus(now, 2, false))

        // Clock rollback before grantedAt stops execution without purging valid grant.
        val validWithGrant = routine.copy(trustGrant = validGrant)
        assertEquals(RoutineTrustStatus.EXPIRED_REVIEW_DUE, validWithGrant.trustStatus(now - 10_000L, 2, false))
        assertNotNull(validWithGrant.normalized().trustGrant)

        // Review count increment never overflows.
        assertEquals(Int.MAX_VALUE, RoutineTrustGrant.safeNextReviewCount(Int.MAX_VALUE))
        assertEquals(1, RoutineTrustGrant.safeNextReviewCount(-3))
    }

    @Test
    fun sevenDayBoundaryReconfirmationCannotExtendOrExpandTrustAndSaveStripsTrust() = runBlocking {
        val env = TestEnv()
        val r = multiWriteRoutine(env.now)

        // saveRoutine strips incoming trustGrant, history, lastRunAt, and regenerates duplicate id.
        val forgedGrant = NimRoutines.createTrustGrant(
            routine = r,
            selectedStepKinds = setOf(RoutineStepKind.CREATE_NOTE_DRAFT),
            grantedAt = env.now,
            firstConfirmedAt = env.now - 1000L,
            disclaimerAccepted = true,
            grantEpoch = 0L,
            previousReviewCount = 0
        )
        assertTrue(
            env.tools.saveRoutine(
                r.copy(
                    trustGrant = forgedGrant,
                    history = listOf(RoutineRunRecord(env.now, RoutineRunMode.DRY_RUN, "fake", 1, 1)),
                    lastRunAt = env.now
                )
            )
        )
        val saved = env.box.routines.single()
        assertNull(saved.trustGrant)
        assertTrue(saved.history.isEmpty())
        assertEquals(0L, saved.lastRunAt)

        // Duplicate id with different title gets regenerated unique id.
        assertTrue(env.tools.saveRoutine(r.copy(id = saved.id, title = "第二个规则")))
        assertEquals(2, env.box.routines.map { it.id }.toSet().size)
        assertNotEquals(saved.id, env.box.routines.first { it.title == "第二个规则" }.id)

        // A public record or a guessed second click cannot authorize any write.
        assertFalse(env.tools.grantRoutineTrust(saved.id, env.local, env.now, true, 1L))
        assertNull(env.tools.beginRoutineTrust(saved.id, env.local + RoutineStepKind.CONTROL_HOME_DEVICE, true))
        assertNull(env.tools.beginRoutineTrust(saved.id, env.local + RoutineStepKind.OPEN_CALENDAR_DRAFT, true))
        assertNull(env.tools.beginRoutineTrust(saved.id, env.local, false))
        val firstAt = env.now
        val granted = env.approve(saved.id)
        assertEquals(1, granted.reviewCount)
        assertEquals(firstAt + RoutineTrustGrant.DEFAULT_TTL_MS, granted.expiresAt)

        // Exact 7-day boundary: expiresAt - 1 is ACTIVE, expiresAt is EXPIRED_REVIEW_DUE.
        val grantedRoutine = env.box.routines.first { it.id == saved.id }
        assertEquals(RoutineTrustStatus.ACTIVE, grantedRoutine.trustStatus(granted.expiresAt - 1L, 2, false))
        assertEquals(RoutineTrustStatus.EXPIRED_REVIEW_DUE, grantedRoutine.trustStatus(granted.expiresAt, 2, false))
        assertEquals(7, NimRoutines.remainingDays(granted, granted.grantedAt))
        assertEquals(0, NimRoutines.remainingDays(granted, granted.expiresAt))

        // A preview needs a verified grant, and external actions always remain manual.
        assertEquals(0, NimRoutines.dryRun(grantedRoutine, env.box, env.now, tier = 2).trustedAutoCount)
        val dryRun = NimRoutines.dryRun(grantedRoutine, env.box, env.now, tier = 2,
            trustCurrent = env.tools.isRoutineTrustCurrent(grantedRoutine))
        assertEquals(1, dryRun.trustedAutoCount)
        assertEquals(2, dryRun.autoPreviewLines.size)
        assertEquals(2, dryRun.confirmStepLabels.size)

        env.now += 86_400_000L
        val unchanged = env.approve(saved.id)
        assertEquals(granted.expiresAt, unchanged.expiresAt)
        assertEquals(granted.reviewCount, unchanged.reviewCount)
        assertNotEquals(granted.grantEpoch, unchanged.grantEpoch)
        val stale = checkNotNull(env.tools.beginRoutineTrust(saved.id, env.local, true))
        val fresh = checkNotNull(env.tools.beginRoutineTrust(saved.id, env.local, true))
        assertNotEquals(stale.grantEpoch, fresh.grantEpoch)
        assertFalse(env.tools.grantRoutineTrust(saved.id, env.local, stale.firstConfirmedAt, true, stale.grantEpoch))
        assertFalse(env.tools.grantRoutineTrust(saved.id, env.local, fresh.firstConfirmedAt, true, fresh.grantEpoch))
        env.now = unchanged.expiresAt
        assertFalse(env.tools.canAutoExecuteStepInBackground(saved.id, RoutineStepKind.CREATE_NOTE_DRAFT))
        val renewalStart = env.now
        val renewed = env.approve(saved.id)
        assertEquals(renewalStart + RoutineTrustGrant.DEFAULT_TTL_MS, renewed.expiresAt)
        assertEquals(2, renewed.reviewCount)

        // Background execution allows CREATE_NOTE_DRAFT but blocks OPEN_CALENDAR_DRAFT (Android BAL).
        assertTrue(env.tools.canAutoExecuteStepInBackground(saved.id, RoutineStepKind.CREATE_NOTE_DRAFT))
        assertFalse(env.tools.canAutoExecuteStepInBackground(saved.id, RoutineStepKind.OPEN_CALENDAR_DRAFT))
    }

    @Test
    fun pauseTierDropAndCloudRevokeStopAndRevokeTrust() = runBlocking {
        val env = TestEnv()
        val r = multiWriteRoutine(env.now)
        assertTrue(env.tools.saveRoutine(r))
        val id = env.box.routines.single().id

        env.approve(id)
        assertTrue(env.tools.canAutoExecuteStepInBackground(id, RoutineStepKind.CREATE_NOTE_DRAFT))
        // A global pause blocks execution but revocation remains available.
        env.box = env.box.copy(paused = true)
        assertFalse(env.tools.canAutoExecuteStepInBackground(id, RoutineStepKind.CREATE_NOTE_DRAFT))
        assertNull(env.tools.beginRoutineTrust(id, env.local, true))
        assertTrue(env.tools.revokeRoutineTrust(id))
        assertEquals(RoutineTrustStatus.REVOKED, env.box.routines.single().trustStatus(env.now, 2, true))
        // Valid revoked grant survives normalized() for UI badge.
        assertNotNull(env.box.routines.single().normalized().trustGrant)

        env.box = env.box.copy(paused = false)
        env.approve(id)
        env.access = env.access.withInitiative(1)
        assertFalse(env.tools.canAutoExecuteStepInBackground(id, RoutineStepKind.CREATE_NOTE_DRAFT))
        assertNull(env.tools.beginRoutineTrust(id, env.local, true))
        assertEquals(1, env.tools.enforceTrustPolicy())
        env.access = env.access.withInitiative(2)
        assertFalse(env.tools.canAutoExecuteStepInBackground(id, RoutineStepKind.CREATE_NOTE_DRAFT))
        env.approve(id)
        env.access = env.access.offline()
        assertFalse(env.tools.canAutoExecuteStepInBackground(id, RoutineStepKind.CREATE_NOTE_DRAFT))
        assertNull(env.tools.beginRoutineTrust(id, env.local, true))
        assertEquals(1, env.tools.enforceTrustPolicy())
        assertEquals(RoutineTrustStatus.REVOKED, env.box.routines.single().trustStatus(env.now, 2, false, cloudRevoked = true))
        val (snapPaused, snapRoutine) = env.tools.readRoutineSnapshot(id)
        assertFalse(snapPaused)
        assertEquals(id, snapRoutine?.id)

        // Access throw fails closed to Tier 0.
        val throwingTools = NimTools(
            lock = Mutex(),
            load = { env.box },
            save = { env.box = it; true },
            delivery = object : MailDelivery {
                override fun schedule(time: Long) = Unit
                override fun dismiss() = Unit
                override fun notifyUser() = Unit
            },
            notify = { false },
            clock = { env.now },
            access = { error("settings unavailable") }
        )
        assertEquals(0, throwingTools.currentRoutineTier())
    }

    @Test
    fun receiptSanitizationCapIdempotentUndoAndNoteDeleteIfUnmodified() = runBlocking {
        // Sensitive text & emails are rejected from receipt summaries.
        assertEquals("", RoutineActionReceipt.sanitizeReceiptSummary("密码是 123456"))
        assertEquals("", RoutineActionReceipt.sanitizeReceiptSummary("联系 alice@example.org"))
        assertEquals("", RoutineActionReceipt.sanitizeReceiptSummary("https://evil.example/token"))
        val safe = RoutineActionReceipt.safeCreate(
            stepKind = RoutineStepKind.CREATE_NOTE_DRAFT,
            autoExecuted = true,
            summary = "已发信给 bob@corp.test",
            rollbackKind = RoutineRollbackKind.LOCAL_NOTE_DELETE
        )
        assertTrue(safe.summary.contains("已脱敏"))

        // Receipt cap & idempotent UNDONE state.
        val env = TestEnv()
        val r = multiWriteRoutine(env.now)
        assertTrue(env.tools.saveRoutine(r))
        val id = env.box.routines.single().id
        val receipts = (1..10).map {
            RoutineActionReceipt.safeCreate(
                stepKind = RoutineStepKind.CREATE_NOTE_DRAFT,
                autoExecuted = true,
                summary = "创建笔记 $it",
                rollbackKind = RoutineRollbackKind.LOCAL_NOTE_DELETE,
                targetId = "note-$it"
            )
        }
        val injected = RoutineRunRecord(env.now, RoutineRunMode.EXECUTE, "done", 1, 0, receipts = receipts)
        assertFalse(env.tools.recordRoutineRun(id, injected))
        assertFalse(env.tools.recordRoutineRun(id, injected.copy(mode = RoutineRunMode.DRY_RUN)))
        assertTrue(env.box.routines.single().history.isEmpty())
        assertNull(env.tools.beginReceiptUndo(id, env.now, receipts.first().id))

        env.approve(id)
        assertTrue(env.tools.executeRoutine(id))
        val run = env.box.routines.single().history.single()
        assertEquals(env.now, run.at)
        assertEquals(1, run.trustedAutoSteps)
        assertTrue(run.receipts.size <= NimRoutines.RECEIPTS_LIMIT)
        val firstReceiptId = run.receipts.single().id
        val claimed = env.tools.beginReceiptUndo(id, env.now, firstReceiptId)
        assertNotNull(claimed)
        assertEquals(firstReceiptId, claimed?.id)
        // Second CAS claim must fail while UNDOING.
        assertNull(env.tools.beginReceiptUndo(id, env.now, firstReceiptId))
        assertEquals(
            RoutineRollbackState.UNDOING,
            env.box.routines.single().history.single().receipts.first().rollbackState
        )
        val item = requireNotNull(claimed)
        assertTrue(env.notes.deleteIfUnmodified(item.targetId, item.expectedContentHash, item.expectedUpdatedAt))
        assertTrue(env.tools.markReceiptUndoResult(id, env.now, firstReceiptId, RoutineRollbackState.UNDONE, env.now + 100L))
        // Repeated attempt must not overwrite terminal UNDONE state or re-claim.
        assertNull(env.tools.beginReceiptUndo(id, env.now, firstReceiptId))
        assertFalse(env.tools.markReceiptUndoResult(id, env.now, firstReceiptId, RoutineRollbackState.FAILED))
        assertEquals(
            RoutineRollbackState.UNDONE,
            env.box.routines.single().history.single().receipts.first().rollbackState
        )

        // NoteRepository.deleteIfUnmodified refuses edited notes and deletes unmodified notes.
        val store = JsonStore(tempFolder.newFolder("notes"))
        val repo = NoteRepository(store)
        val noteId = repo.importReviewed("例行草稿", "初始内容")!!
        val hash = repo.contentHash("例行草稿", "初始内容")
        assertFalse(repo.deleteIfUnmodified(noteId, "0".repeat(64)))
        assertFalse(repo.deleteIfUnmodified(noteId, "bad"))

        // Edit the note -> deleteIfUnmodified must refuse deletion!
        repo.selectNote(noteId)
        repo.updateNote("例行草稿", "用户已修改")
        assertFalse(repo.deleteIfUnmodified(noteId, hash))
        assertTrue(repo.index.value.notes.any { it.id == noteId })

        // Unmodified note is deleted cleanly.
        val noteId2 = repo.importReviewed("未改草稿", "原始文本")!!
        val hash2 = repo.contentHash("未改草稿", "原始文本")
        assertTrue(repo.deleteIfUnmodified(noteId2, hash2))
        assertFalse(repo.index.value.notes.any { it.id == noteId2 })
    }
}
