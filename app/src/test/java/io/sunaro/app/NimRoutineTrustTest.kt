// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.LetterAccess
import io.sunaro.app.core.letters.Mailbox
import io.sunaro.app.core.letters.MailDelivery
import io.sunaro.app.core.letters.NimRoutine
import io.sunaro.app.core.letters.NimRoutines
import io.sunaro.app.core.letters.NimTools
import io.sunaro.app.core.letters.RoutineActionReceipt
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

class NimRoutineTrustTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class TestEnv(
        var box: Mailbox = Mailbox(),
        var now: Long = 1_800_000_000_000L,
        var access: LetterAccess = LetterAccess(
            destination = "deepseek-account",
            cloudSince = 1_799_000_000_000L,
            initiativeLevel = 2
        )
    ) {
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
            access = { access }
        )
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

        // effectiveAutoRunFor rejects paused box, paused routine, and invalid tier > 2 even for read-only steps.
        val readStep = RoutineStep(RoutineStepKind.READ_CALENDAR)
        assertTrue(r.effectiveAutoRunFor(readStep, now, tier = 1, boxPaused = false))
        assertFalse(r.effectiveAutoRunFor(readStep, now, tier = 1, boxPaused = true))
        assertFalse(r.copy(paused = true).effectiveAutoRunFor(readStep, now, tier = 1, boxPaused = false))
        assertFalse(r.effectiveAutoRunFor(readStep, now, tier = 99, boxPaused = false))
        assertFalse(r.effectiveAutoRunFor(readStep, now, tier = 0, boxPaused = false))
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
    fun sevenDayBoundaryNarrowVsExpandAndSaveStripsTrust() = runBlocking {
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

        // Grant trust for 2 write steps.
        val firstAt = env.now
        env.now += 5_000L
        val grantOk = env.tools.grantRoutineTrust(
            routineId = saved.id,
            selectedStepKinds = setOf(RoutineStepKind.CREATE_NOTE_DRAFT, RoutineStepKind.CONTROL_HOME_DEVICE),
            firstConfirmedAt = firstAt,
            disclaimerAccepted = true,
            grantEpoch = 1L
        )
        assertTrue(grantOk)
        val granted = env.box.routines.first { it.id == saved.id }.trustGrant!!
        assertEquals(1, granted.reviewCount)

        // Exact 7-day boundary: expiresAt - 1 is ACTIVE, expiresAt is EXPIRED_REVIEW_DUE.
        val grantedRoutine = env.box.routines.first { it.id == saved.id }
        assertEquals(RoutineTrustStatus.ACTIVE, grantedRoutine.trustStatus(granted.expiresAt - 1L, 2, false))
        assertEquals(RoutineTrustStatus.EXPIRED_REVIEW_DUE, grantedRoutine.trustStatus(granted.expiresAt, 2, false))
        assertEquals(7, NimRoutines.remainingDays(granted, granted.grantedAt))
        assertEquals(0, NimRoutines.remainingDays(granted, granted.expiresAt))

        // Dry run at Tier 2 reflects active trust.
        val dryRunT2 = NimRoutines.dryRun(grantedRoutine, env.box, granted.grantedAt, tier = 2)
        assertEquals(2, dryRunT2.trustedAutoCount)
        assertEquals(3, dryRunT2.autoPreviewLines.size)
        assertEquals(1, dryRunT2.confirmStepLabels.size)

        // Narrowing keeps original TTL and reviewCount.
        env.now += 86_400_000L // +1 day
        val narrowFirst = env.now - 1000L
        assertTrue(
            env.tools.grantRoutineTrust(
                routineId = saved.id,
                selectedStepKinds = setOf(RoutineStepKind.CREATE_NOTE_DRAFT),
                firstConfirmedAt = narrowFirst,
                disclaimerAccepted = true,
                grantEpoch = 1L
            )
        )
        val narrowed = env.box.routines.first { it.id == saved.id }.trustGrant!!
        assertEquals(granted.expiresAt, narrowed.expiresAt)
        assertEquals(granted.reviewCount, narrowed.reviewCount)

        // Expanding grants fresh 7-day TTL and increments reviewCount.
        assertTrue(
            env.tools.grantRoutineTrust(
                routineId = saved.id,
                selectedStepKinds = setOf(RoutineStepKind.CREATE_NOTE_DRAFT, RoutineStepKind.OPEN_CALENDAR_DRAFT),
                firstConfirmedAt = env.now - 1000L,
                disclaimerAccepted = true,
                grantEpoch = 2L
            )
        )
        val expanded = env.box.routines.first { it.id == saved.id }.trustGrant!!
        assertEquals(env.now + RoutineTrustGrant.DEFAULT_TTL_MS, expanded.expiresAt)
        assertEquals(2, expanded.reviewCount)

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

        assertTrue(
            env.tools.grantRoutineTrust(
                routineId = id,
                selectedStepKinds = setOf(RoutineStepKind.CREATE_NOTE_DRAFT),
                firstConfirmedAt = env.now - 2_000L,
                disclaimerAccepted = true
            )
        )

        // Paused box blocks background execution, but revoke still succeeds!
        env.box = env.box.copy(paused = true)
        assertFalse(env.tools.canAutoExecuteStepInBackground(id, RoutineStepKind.CREATE_NOTE_DRAFT))
        assertFalse(
            env.tools.grantRoutineTrust(
                routineId = id,
                selectedStepKinds = setOf(RoutineStepKind.CONTROL_HOME_DEVICE),
                firstConfirmedAt = env.now - 1_000L,
                disclaimerAccepted = true
            )
        )
        assertTrue(env.tools.revokeRoutineTrust(id))
        assertEquals(RoutineTrustStatus.REVOKED, env.box.routines.single().trustStatus(env.now, 2, true))
        // Valid revoked grant survives normalized() for UI badge.
        assertNotNull(env.box.routines.single().normalized().trustGrant)

        // Re-grant when unpaused, then test cloud revocation & tier drop.
        env.box = env.box.copy(paused = false)
        assertTrue(
            env.tools.grantRoutineTrust(
                routineId = id,
                selectedStepKinds = setOf(RoutineStepKind.CREATE_NOTE_DRAFT),
                firstConfirmedAt = env.now - 1_000L,
                disclaimerAccepted = true
            )
        )
        env.access = env.access.offline() // initiativeLevel stays 2, destination cleared!
        assertFalse(env.tools.canAutoExecuteStepInBackground(id, RoutineStepKind.CREATE_NOTE_DRAFT))
        assertFalse(
            env.tools.grantRoutineTrust(
                routineId = id,
                selectedStepKinds = setOf(RoutineStepKind.CONTROL_HOME_DEVICE),
                firstConfirmedAt = env.now - 1_000L,
                disclaimerAccepted = true
            )
        )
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
        assertTrue(env.tools.recordRoutineRun(id, RoutineRunRecord(env.now, RoutineRunMode.EXECUTE, "done", 1, 0, receipts = receipts)))
        val storedReceipts = env.box.routines.single().history.single().receipts
        assertEquals(NimRoutines.RECEIPTS_LIMIT, storedReceipts.size)

        val firstReceiptId = storedReceipts.first().id
        assertTrue(env.tools.beginReceiptUndo(id, env.now, firstReceiptId))
        // Second CAS claim must fail while UNDOING.
        assertFalse(env.tools.beginReceiptUndo(id, env.now, firstReceiptId))
        assertEquals(
            RoutineRollbackState.UNDOING,
            env.box.routines.single().history.single().receipts.first().rollbackState
        )
        assertTrue(env.tools.markReceiptUndoResult(id, env.now, firstReceiptId, RoutineRollbackState.UNDONE, env.now + 100L))
        // Repeated attempt must not overwrite terminal UNDONE state or re-claim.
        assertFalse(env.tools.beginReceiptUndo(id, env.now, firstReceiptId))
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
