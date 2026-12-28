// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import android.os.SystemClock
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.JsonStore
import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Settings owns the single authority shared with the mailbox and workers. Only an interactive
 * confirmation can issue a grant. Restoring, importing or saving a mailbox never populates this
 * separate, strictly encrypted store. Always read it afresh, including before a local write.
 */
internal class RoutineAuthority(
    private val store: JsonStore,
    private val elapsed: () -> Long = SystemClock::elapsedRealtime
) {
    @Serializable
    private data class Approval(val createdAt: Long, val grant: RoutineTrustGrant, val elapsedAtGrant: Long)

    // Keep the run identity after a claim. Replaying the original receipt cannot register it again.
    @Serializable
    private data class Undo(val at: Long, val runId: String, val id: String, val digest: String?)

    @Serializable
    private data class Ledger(
        val version: Int,
        val approvals: Map<String, Approval>,
        val receipts: Map<String, List<Undo>>
    )

    private companion object {
        const val FILE = "routine-authority.json"
        const val VERSION = 1
        val noteOnly = setOf(RoutineStepKind.CREATE_NOTE_DRAFT)
        const val CLOCK_DRIFT_MS = 60_000L
        val contentHash = Regex("[0-9a-f]{64}")
        val random = SecureRandom()
        val monitor = Any()

        fun freshEpoch(): Long {
            var value: Long
            do { value = random.nextLong().ushr(1) } while (value == 0L)
            return value
        }
    }

    /** A pending review is process-local and becomes stale even on a rapid downgrade and upgrade. */
    @Volatile
    var generation: Long = freshEpoch()
        private set

    // Allow a failed operation to be retried. A narrower request must never lift the block.
    private data class Invalidation(val id: String?, val removeReceipts: Boolean) {
        fun covers(previous: Invalidation): Boolean =
            (id == null || id == previous.id) && (removeReceipts || !previous.removeReceipts)
    }

    private var failedInvalidation: Invalidation? = null
    private val invalidationFailed: Boolean get() = failedInvalidation != null

    /** Acquire after either the mailbox mutex or settings lock. Never suspend inside this section. */
    fun <T> locked(action: () -> T): T = synchronized(monitor, action)

    private fun read(): Ledger? {
        if (store.historyCipher == null) return null
        if (!store.exists(FILE)) return Ledger(VERSION, emptyMap(), emptyMap())
        return store.read(FILE, Ledger.serializer())?.takeIf {
            it.version == VERSION && it.approvals.size <= NimRoutines.LIMIT &&
                it.receipts.size <= NimRoutines.LIMIT && it.receipts.values.all { rows ->
                    rows.size <= NimRoutines.HISTORY_LIMIT
                }
        }
    }

    private fun save(next: Ledger) = store.historyCipher != null && store.write(FILE, Ledger.serializer(), next)

    private fun validPlan(routine: NimRoutine, grant: RoutineTrustGrant): Boolean =
        NimRoutines.validId(routine.id) && routine.valid() && routine.title == routine.title.trim() &&
            routine.steps.all { it == it.normalized() } && grant.revokedAt == null &&
            grant.trustedStepKinds == noteOnly && NimRoutines.isGrantStructurallyValid(routine, grant)

    /** Called only on the final UI confirmation, under the same lock as live policy validation. */
    fun issue(routine: NimRoutine, grant: RoutineTrustGrant, expectedGeneration: Long): RoutineTrustGrant? = locked {
        if (invalidationFailed || expectedGeneration != generation || routine.paused || !validPlan(routine, grant)) {
            return@locked null
        }
        generation = freshEpoch()
        val before = read() ?: return@locked null
        val previous = before.approvals[routine.id]
        if (previous == null && before.approvals.size >= NimRoutines.LIMIT) return@locked null
        val issuedAt = elapsed()
        if (issuedAt < 0L) return@locked null
        var epoch: Long
        do { epoch = freshEpoch() } while (epoch == grant.grantEpoch || epoch == previous?.grant?.grantEpoch)
        val draft = grant.copy(grantEpoch = epoch, trustedStepKinds = noteOnly)
        val issued = draft.copy(confirmedRiskHash = NimRoutines.computeRiskHash(routine, draft))
        val approval = Approval(routine.createdAt, issued, issuedAt)
        val next = before.copy(approvals = before.approvals + (routine.id to approval))
        issued.takeIf { save(next) }
    }

    /** Omit [now] only to verify provenance for display, e.g. to keep an expired review visible. */
    fun isCurrent(routine: NimRoutine, now: Long? = null): Boolean = locked {
        !invalidationFailed && read()?.matches(routine, now) == true
    }

    private fun Ledger.matches(routine: NimRoutine, now: Long?): Boolean {
        val approved = approvals[routine.id] ?: return false
        val grant = routine.trustGrant ?: return false
        if (approved.createdAt != routine.createdAt || grant.grantEpoch <= 0L ||
            approved.grant != grant || !validPlan(routine, grant)) return false
        if (now == null) return true
        if (routine.paused || now !in grant.grantedAt until grant.expiresAt ||
            now < (receipts[routine.id]?.firstOrNull()?.at ?: 0L)) return false
        val tick = elapsed()
        if (approved.elapsedAtGrant < 0L || tick < approved.elapsedAtGrant) return false
        val age = tick - approved.elapsedAtGrant
        return age < grant.expiresAt - grant.grantedAt && age <= now - grant.grantedAt + CLOCK_DRIFT_MS
    }

    fun invalidate(routineId: String): Boolean = discard(routineId, removeReceipts = false)
    fun invalidateAll(): Boolean = discard(null, removeReceipts = false)
    fun remove(routineId: String): Boolean = discard(routineId, removeReceipts = true)

    /** Revoke before publishing mailbox or settings changes. A failed revoke blocks further use. */
    private fun discard(id: String?, removeReceipts: Boolean): Boolean = locked {
        generation = freshEpoch()
        if (!store.exists(FILE)) {
            failedInvalidation = null
            return@locked true
        }
        val request = Invalidation(id, removeReceipts)
        if (failedInvalidation?.let { !request.covers(it) } == true) return@locked false
        val before = read()
        val saved = if (before == null) false else {
            val next = before.copy(
                approvals = if (id == null) emptyMap() else before.approvals - id,
                receipts = if (removeReceipts && id != null) before.receipts - id else before.receipts
            )
            next == before || save(next)
        }
        failedInvalidation = if (saved) null else request
        saved
    }

    /** Explicit user clear also recovers an unreadable store, even when the mailbox is empty. */
    fun clear(): Boolean = locked {
        generation = freshEpoch()
        val deleted = store.delete(FILE)
        failedInvalidation = if (deleted) null else Invalidation(null, removeReceipts = true)
        deleted
    }

    /** Only the actual local note commit calls this. History import and dry runs never do. */
    fun register(routine: NimRoutine, runAt: Long, receipt: RoutineActionReceipt): Boolean = locked {
        if (invalidationFailed) return@locked false
        val before = read() ?: return@locked false
        if (!before.matches(routine, runAt)) return@locked false
        val claim = receipt.claim(runAt) ?: return@locked false
        val rows = before.receipts[routine.id].orEmpty()
        if (rows.isEmpty() && before.receipts.size >= NimRoutines.LIMIT) return@locked false
        if (runAt <= (rows.firstOrNull()?.at ?: 0L) || rows.any { it.id == claim.id || it.runId == claim.runId }) {
            return@locked false
        }
        val updated = (listOf(claim) + rows).take(NimRoutines.HISTORY_LIMIT)
        save(before.copy(receipts = before.receipts + (routine.id to updated)))
    }

    // Bind every persisted field including note identity, revision, post-write hash and step kind.
    // Store no note text or receipt summary here. Only the authenticated ledger confers permission.
    private fun RoutineActionReceipt.claim(at: Long): Undo? {
        if (at <= 0L || !autoExecuted || stepKind != RoutineStepKind.CREATE_NOTE_DRAFT ||
            rollbackKind != RoutineRollbackKind.LOCAL_NOTE_DELETE || rollbackState != RoutineRollbackState.PENDING ||
            undoneAt != null || previousState.isNotEmpty() || expectedUpdatedAt <= 0L ||
            !NimRoutines.validId(id) || !NimRoutines.validId(runId) || !NimRoutines.validId(targetId) ||
            !contentHash.matches(expectedContentHash) || this != normalized()) return null
        val bytes = CoreJson.encodeToString(RoutineActionReceipt.serializer(), this).toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return Undo(at, runId, id, Base64.getEncoder().encodeToString(digest))
    }

    fun canUndo(routineId: String, runAt: Long, receipt: RoutineActionReceipt): Boolean = locked {
        if (invalidationFailed) return@locked false
        val expected = receipt.claim(runAt) ?: return@locked false
        read()?.receipts?.get(routineId)?.singleOrNull { it.id == receipt.id } == expected
    }

    /** Persist the one-way claim before changing the mailbox or returning permission to delete. */
    fun consume(routineId: String, runAt: Long, receipt: RoutineActionReceipt): Boolean = locked {
        if (invalidationFailed) return@locked false
        val expected = receipt.claim(runAt) ?: return@locked false
        val before = read() ?: return@locked false
        val rows = before.receipts[routineId] ?: return@locked false
        if (rows.singleOrNull { it.id == receipt.id } != expected) return@locked false
        val updated = rows.map { if (it == expected) it.copy(digest = null) else it }
        save(before.copy(receipts = before.receipts + (routineId to updated)))
    }
}
