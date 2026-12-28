// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.Mailbox
import io.sunaro.app.core.letters.NimRoutine
import io.sunaro.app.core.letters.NimRoutines
import io.sunaro.app.core.letters.RoutineActionReceipt
import io.sunaro.app.core.letters.RoutineAuthority
import io.sunaro.app.core.letters.RoutineRollbackKind
import io.sunaro.app.core.letters.RoutineRollbackState
import io.sunaro.app.core.letters.RoutineRunMode
import io.sunaro.app.core.letters.RoutineRunRecord
import io.sunaro.app.core.letters.RoutineSchedule
import io.sunaro.app.core.letters.RoutineStep
import io.sunaro.app.core.letters.RoutineStepKind
import io.sunaro.app.core.letters.RoutineTrustGrant
import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.KeyGenerator

class RoutineAuthorityTest {
    @get:Rule val folder = TemporaryFolder()
    private val key = KeyGenerator.getInstance("AES").generateKey()
    private val now = 1_800_000_000_000L
    private var tick = 500_000L
    private val name = "routine-authority.json"
    private val plan = NimRoutine(
        title = "本地草稿",
        createdAt = now - 1_000L,
        steps = listOf(
            RoutineStep(RoutineStepKind.READ_PENDING_TASKS),
            RoutineStep(RoutineStepKind.CREATE_NOTE_DRAFT),
            RoutineStep(RoutineStepKind.SEND_MAIL_DRAFT)
        )
    )

    private fun store() = JsonStore(folder.root, HistoryCipher { key })
    private fun open(store: JsonStore = store()) = RoutineAuthority(store) { tick }
    private fun nextId() = UUID.randomUUID().toString()

    private fun candidate(routine: NimRoutine = plan): RoutineTrustGrant = checkNotNull(
        NimRoutines.createTrustGrant(
            routine, setOf(RoutineStepKind.CREATE_NOTE_DRAFT), now, now - 100L,
            disclaimerAccepted = true, grantEpoch = 7L, previousReviewCount = 0
        )
    )

    private fun issue(authority: RoutineAuthority, routine: NimRoutine = plan): NimRoutine =
        routine.copy(trustGrant = checkNotNull(authority.issue(routine, candidate(routine), authority.generation)))

    private fun receipt() = RoutineActionReceipt.safeCreate(
        stepKind = RoutineStepKind.CREATE_NOTE_DRAFT,
        autoExecuted = true,
        summary = "已创建本地草稿",
        rollbackKind = RoutineRollbackKind.LOCAL_NOTE_DELETE,
        targetId = nextId(),
        expectedContentHash = "a".repeat(64),
        expectedUpdatedAt = now,
        runId = nextId()
    )

    @Test
    fun publicDigestAndChangedPlansDoNotAuthorizeAnything() {
        val authority = open()
        val proposal = candidate()
        assertTrue(NimRoutines.isGrantStructurallyValid(plan, proposal))
        assertFalse(authority.isCurrent(plan.copy(trustGrant = proposal), now))
        val review = authority.generation
        val issued = checkNotNull(authority.issue(plan, proposal, review))
        val approved = plan.copy(trustGrant = issued)
        assertNotEquals(proposal.grantEpoch, issued.grantEpoch)
        assertTrue(issued.grantEpoch > 0L)
        assertNull(authority.issue(plan, proposal, review))
        assertTrue(open().isCurrent(approved, now))
        val variants = listOf(
            approved.copy(id = nextId()),
            approved.copy(createdAt = now),
            approved.copy(title = "另一份计划"),
            approved.copy(schedule = RoutineSchedule.MANUAL_ONLY),
            approved.copy(steps = approved.steps.reversed()),
            approved.copy(steps = approved.steps.map { it.copy(allowAutoRun = false) }),
            approved.copy(steps = approved.steps.map { it.copy(allowAutoRun = true) })
        )
        for (modified in variants) {
            val computed = issued.copy(confirmedRiskHash = NimRoutines.computeRiskHash(modified, issued))
            assertFalse(authority.isCurrent(modified.copy(trustGrant = computed), now))
        }
        val external = issued.copy(trustedStepKinds = setOf(RoutineStepKind.SEND_MAIL_DRAFT))
        val rehashed = external.copy(confirmedRiskHash = NimRoutines.computeRiskHash(plan, external))
        assertNull(authority.issue(plan, rehashed, authority.generation))
        assertFalse(authority.isCurrent(plan.copy(trustGrant = rehashed)))
        assertFalse(authority.isCurrent(plan.copy(trustGrant = issued.copy(revokedAt = now))))
        assertFalse(authority.isCurrent(approved.copy(paused = true), now))
    }

    @Test
    fun restoringOnlyOldSealedLettersNeverReactivatesAnInvalidatedGrant() {
        val authority = open()
        val original = issue(authority)
        val store = store()
        assertTrue(store.write("letters", Mailbox.serializer(), Mailbox(routines = listOf(original))))
        val letters = store.fileFor("letters")
        val saved = letters.readBytes()
        fun replay(): NimRoutine {
            letters.writeBytes(saved)
            return checkNotNull(store.read("letters", Mailbox.serializer())).routines.single()
        }
        assertTrue(open().isCurrent(replay(), now))
        val pending = authority.generation
        assertTrue(authority.invalidate(plan.id))
        assertNull(authority.issue(plan, candidate(), pending))
        assertFalse(open().isCurrent(replay(), now))
        val renewed = issue(authority)
        assertNotEquals(original.trustGrant!!.grantEpoch, renewed.trustGrant!!.grantEpoch)
        assertTrue(open().isCurrent(renewed, now))
        assertFalse(open().isCurrent(replay(), now))
        val beforeDowngrade = authority.generation
        assertTrue(authority.invalidateAll())
        assertNull(authority.issue(plan, candidate(), beforeDowngrade))
        assertFalse(open().isCurrent(renewed, now))
        val last = issue(authority)
        assertTrue(authority.clear())
        assertFalse(open().isCurrent(last, now))
        assertFalse(open().isCurrent(replay(), now))
        val recreated = issue(open())
        assertTrue(open().isCurrent(recreated, now))
        assertFalse(open().isCurrent(last, now))
    }

    @Test
    fun executionChecksWallTimeAndElapsedTimeWithoutErasingReviewHistory() {
        val authority = open()
        val approved = issue(authority)
        val expiry = approved.trustGrant!!.expiresAt
        assertFalse(authority.isCurrent(approved, now - 1L))
        assertTrue(authority.isCurrent(approved, expiry - 1L))
        assertFalse(authority.isCurrent(approved, expiry))
        assertTrue(authority.isCurrent(approved))
        tick--
        assertFalse(open().isCurrent(approved, now))
        tick += 120_001L
        assertFalse(open().isCurrent(approved, now + 1L))
        assertTrue(open().isCurrent(approved, now + 120_000L))
        tick += RoutineTrustGrant.MAX_TTL_MS
        assertFalse(open().isCurrent(approved, expiry - 1L))
    }

    @Test
    fun receiptSurvivesRevocationButIsBoundToExactRunAndPostWriteVersion() {
        val authority = open()
        val entry = receipt()
        assertFalse(authority.register(plan.copy(trustGrant = candidate()), now, entry))
        val approved = issue(authority)
        assertFalse(authority.register(approved, now, entry.copy(expectedUpdatedAt = 0L)))
        assertFalse(authority.register(approved, now, entry.copy(runId = "")))
        assertFalse(authority.register(approved, now, entry.copy(autoExecuted = false)))
        assertFalse(authority.register(approved, now, entry.copy(stepKind = RoutineStepKind.SEND_MAIL_DRAFT)))
        assertTrue(authority.register(approved, now, entry))
        assertFalse(authority.register(approved, now, entry))
        assertTrue(authority.invalidateAll())
        assertFalse(authority.register(approved, now + 1L, receipt()))
        assertFalse(authority.consume(nextId(), now, entry))
        assertFalse(authority.consume(plan.id, now + 1L, entry))
        val changed = listOf(
            entry.copy(id = nextId()), entry.copy(runId = nextId()), entry.copy(targetId = nextId()),
            entry.copy(expectedContentHash = "b".repeat(64)), entry.copy(expectedUpdatedAt = now + 1L),
            entry.copy(rollbackKind = RoutineRollbackKind.DEVICE_INVERSE),
            entry.copy(rollbackState = RoutineRollbackState.UNDOING), entry.copy(undoneAt = now),
            entry.copy(summary = "不同的摘要")
        )
        changed.forEach { assertFalse(authority.consume(plan.id, now, it)) }
        assertTrue(open().canUndo(plan.id, now, entry))
        assertTrue(open().consume(plan.id, now, entry))
        assertFalse(authority.canUndo(plan.id, now, entry))
    }

    @Test
    fun interruptedUndoAndRestoredPendingHistoryCannotWinASecondClaim() {
        val authority = open()
        val approved = issue(authority)
        val entry = receipt()
        assertTrue(authority.register(approved, now, entry))
        val record = RoutineRunRecord(now, RoutineRunMode.EXECUTE, "完成", 0, 0, receipts = listOf(entry))
        val history = Mailbox(routines = listOf(approved.copy(history = listOf(record))))
        assertTrue(store().write("letters", Mailbox.serializer(), history))
        val pool = Executors.newFixedThreadPool(2)
        try {
            val start = CountDownLatch(1)
            val requests = List(2) {
                pool.submit<Boolean> {
                    start.await()
                    open().consume(approved.id, now, entry)
                }
            }
            start.countDown()
            assertEquals(1, requests.count { it.get(10, TimeUnit.SECONDS) })
        } finally {
            pool.shutdownNow()
        }
        // Simulate process death before the mailbox PENDING -> UNDOING write.
        val replay = checkNotNull(store().read("letters", Mailbox.serializer())).routines.single()
        val pending = replay.history.single().receipts.single()
        assertEquals(RoutineRollbackState.PENDING, pending.rollbackState)
        assertFalse(open().consume(replay.id, now, pending))
        assertFalse(open().register(replay, now + 1L, pending))
        assertTrue(open().register(replay, now + 1L, receipt()))
    }

    @Test
    fun deletionAndClearAlsoRemoveIndependentUndoPermissions() {
        val authority = open()
        val first = issue(authority)
        val second = issue(authority, plan.copy(id = nextId()))
        val one = receipt()
        val two = receipt()
        assertTrue(authority.register(first, now, one))
        assertTrue(authority.register(second, now, two))
        assertTrue(authority.remove(first.id))
        assertFalse(open().isCurrent(first))
        assertFalse(open().consume(first.id, now, one))
        assertTrue(open().isCurrent(second))
        assertTrue(open().canUndo(second.id, now, two))
        assertTrue(authority.clear())
        assertFalse(open().consume(second.id, now, two))
    }

    @Test
    fun plaintextEvenOfARealGrantCorruptionWrongKeyAndBackupOnlyFailClosed() {
        val authority = open()
        val approved = issue(authority)
        val entry = receipt()
        assertTrue(authority.register(approved, now, entry))
        val file = store().fileFor(name)
        val sealed = file.readBytes()
        val plain = HistoryCipher { key }.open(name, sealed)
        assertTrue(plain.toString(Charsets.UTF_8).contains(approved.id))
        assertFalse(plain.toString(Charsets.UTF_8).contains(entry.summary))
        val otherKey = KeyGenerator.getInstance("AES").generateKey()
        assertFalse(open(JsonStore(folder.root, HistoryCipher { otherKey })).isCurrent(approved))
        assertFalse(open(JsonStore(folder.root)).consume(approved.id, now, entry))
        file.writeBytes(plain)
        val reopened = open()
        assertFalse(reopened.isCurrent(approved))
        assertFalse(reopened.consume(approved.id, now, entry))
        assertNull(reopened.issue(plan, candidate(), reopened.generation))
        assertTrue(plain.contentEquals(file.readBytes()))
        file.writeBytes(sealed.copyOf(sealed.size - 1))
        assertFalse(open().isCurrent(approved))
        assertFalse(open().canUndo(approved.id, now, entry))
        File(folder.root, "$name.bak").writeBytes(sealed)
        assertTrue(file.delete())
        assertFalse(open().isCurrent(approved))
        assertFalse(open().consume(approved.id, now, entry))
        assertTrue(reopened.clear())
        assertTrue(reopened.isCurrent(issue(reopened), now))
    }

    // Occupy the atomic-write destination with a non-empty directory, even on elevated test hosts.
    private fun blockWrites() = folder.newFolder("$name.tmp").also {
        File(it, "occupied").writeText("test")
    }

    @Test
    fun retryMustCoverTheFailedRevocationBeforeUseCanResume() {
        val authority = open()
        val first = issue(authority)
        val other = issue(authority, plan.copy(id = nextId()))
        val entry = receipt()
        assertTrue(authority.register(first, now, entry))
        val blockedRevoke = blockWrites()
        assertFalse(authority.invalidate(first.id))
        assertTrue(blockedRevoke.deleteRecursively())
        assertFalse(authority.invalidate(other.id))
        assertFalse(authority.isCurrent(first, now))
        assertFalse(authority.isCurrent(other, now))
        assertTrue(authority.invalidate(first.id))
        assertFalse(open().isCurrent(first, now))
        assertTrue(authority.isCurrent(other, now))
        assertTrue(authority.canUndo(first.id, now, entry))

        val blockedRemoval = blockWrites()
        assertFalse(authority.remove(first.id))
        assertTrue(blockedRemoval.deleteRecursively())
        assertFalse(authority.invalidate(first.id))
        assertFalse(authority.invalidateAll())
        assertFalse(authority.consume(first.id, now, entry))
        assertTrue(authority.remove(first.id))
        assertFalse(open().canUndo(first.id, now, entry))
        assertTrue(open().isCurrent(other, now))
    }

    @Test
    fun noCipherNoKeyAndFailedAtomicWritesNeverReturnPermission() {
        val unprotected = open(JsonStore(folder.root))
        assertNull(unprotected.issue(plan, candidate(), unprotected.generation))
        assertTrue(unprotected.invalidateAll())
        val unavailable = open(JsonStore(folder.root, HistoryCipher { error("unavailable") }))
        assertNull(unavailable.issue(plan, candidate(), unavailable.generation))
        assertFalse(store().exists(name))
        val authority = open()
        val approved = issue(authority)
        val entry = receipt()
        assertTrue(authority.register(approved, now, entry))
        val blocked = blockWrites()
        assertNull(authority.issue(plan, candidate(), authority.generation))
        assertFalse(authority.register(approved, now + 1L, receipt()))
        assertFalse(authority.consume(plan.id, now, entry))
        assertFalse(authority.invalidate(plan.id))
        assertFalse(authority.isCurrent(approved, now))
        assertFalse(authority.canUndo(plan.id, now, entry))
        assertTrue(blocked.deleteRecursively())
        assertTrue(authority.invalidateAll())
        assertFalse(open().isCurrent(approved))
        assertTrue(open().consume(plan.id, now, entry))
        assertFalse(open().consume(plan.id, now, entry))
    }
}
