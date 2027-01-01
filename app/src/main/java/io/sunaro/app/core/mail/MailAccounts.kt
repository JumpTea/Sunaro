// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.mail

import io.sunaro.app.core.store.SecretStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

@Serializable
internal data class MailAccount(
    val id: String,
    val address: String,
    val incoming: MailCheck,
    val outgoing: MailCheck,
    val checkedAt: Long,
    val paused: Boolean = false,
    val version: String = UUID.randomUUID().toString(),
    val alerts: Boolean = false,
    val autoTo: String = "",
    val watchId: String = "",
    val contextualReply: Boolean = false
)

@Serializable
internal data class MailCredential(
    val account: MailAccount, val code: String, val schema: Int = 1,
    val draft: String? = null, val watch: WatchState = WatchState()
) {
    override fun toString() = "MailCredential(redacted)"
}

internal class VaultSnapshot(val entries: List<MailCredential>, val unavailable: Int = 0)
internal data class MailDirectory(val accounts: List<MailAccount>, val unavailable: Int)

internal interface MailVault {
    fun load(): VaultSnapshot
    fun write(id: String, value: MailCredential?): Boolean
}

// Never guess which address belongs to an unreadable credential or silently replace it.
internal fun readMailSlots(ids: List<String>, read: (String) -> String?): VaultSnapshot {
    val decoded = ids.mapNotNull { id ->
        try {
            val entry = Json.decodeFromString<MailCredential>(read(id) ?: return@mapNotNull null)
            entry.takeIf {
                it.schema == 1 && it.account.id == id && id.isNotBlank() &&
                    MailService.resolve(it.account.address) != null && validMailCode(it.code)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: ClassCastException) {
            null
        }
    }
    val distinct = decoded.groupBy { it.account.address }.values.mapNotNull { it.singleOrNull() }
    return VaultSnapshot(distinct, ids.size - distinct.size)
}

internal class LocalMailVault(private val store: SecretStore) : MailVault {
    private val prefix = "mail.v1."
    override fun load() = readMailSlots(store.slots(prefix).map { it.removePrefix(prefix) }) {
        store.readFresh(prefix + it)
    }

    override fun write(id: String, value: MailCredential?) =
        store.replaceSlot(prefix + id, value?.let { Json.encodeToString(it) })
}

internal enum class MailChange { SAVED, FAILED, STALE, DUPLICATE, STORAGE }
internal data class MailResult(
    val change: MailChange, val incoming: MailCheck? = null, val outgoing: MailCheck? = null
)

internal class MailAccounts(private val vault: MailVault, private val provider: MailProvider,
    private val clearAlert: () -> Unit) {
    constructor(vault: MailVault, provider: MailProvider = DirectMailProvider) : this(vault, provider, {})
    private val lock = Mutex()
    private val pending = mutableMapOf<String, Job>()
    private var entries: MutableMap<String, MailCredential>? = null

    private var unavailable = 0
    val meetings = MailMeetings()
    // Called under the account lock. The receiver must never call back into the vault.
    internal var onInboxRevoked: (String) -> Unit = {}
    private val notices = MutableStateFlow<Set<String>>(emptySet())
    val mailNotices = notices.asStateFlow()

    // Only opaque event tokens leave the vault. A newer arrival must survive an old dismissal.
    private fun publishNotices() {
        val hadAlerts = notices.value.isNotEmpty()
        notices.value = entries.orEmpty().values.filter {
            val account = it.account
            account.alerts && account.watchId.isNotEmpty() && !account.paused &&
                account.incoming == MailCheck.OK && it.watch.notice.isNotEmpty()
        }.mapTo(mutableSetOf()) { it.watch.notice }
        if (hadAlerts && notices.value.isEmpty()) clearAlert()
    }

    suspend fun notifiedAccounts(shown: Set<String>) = withContext(Dispatchers.IO) {
        lock.withLock {
            records().values.filter { it.watch.notice in shown && it.watch.notice in notices.value }
                .map { it.account }.filter { it.alerts && it.watchId.isNotEmpty() &&
                    !it.paused && it.incoming == MailCheck.OK }
        }
    }

    suspend fun dismissNotices(shown: Set<String>) = withContext(Dispatchers.IO) {
        lock.withLock {
            val matches = records().values.filter { it.watch.notice.isNotEmpty() && it.watch.notice in shown }
            var success = true
            for (entry in matches) {
                if (pending.containsKey(entry.account.address) || save(entry.account.id,
                        entry.copy(watch = entry.watch.copy(notice = "")), revoke = false) != MailChange.SAVED)
                    success = false
            }
            success
        }
    }

    suspend fun approveMeeting(account: MailAccount, header: InboxHeader, body: String, now: Long) =
        withContext(Dispatchers.IO) {
            lock.withLock {
                if (records()[account.id]?.account != account || account.paused || account.incoming != MailCheck.OK)
                    return@withLock null
                meetings.approve(account, header, body, now)
            }
        }

    private fun records(): MutableMap<String, MailCredential> {
        entries?.let { return it }
        val snapshot = vault.load()
        unavailable = snapshot.unavailable
        return snapshot.entries.associateBy { it.account.id }.toMutableMap().also { entries = it; publishNotices() }
    }

    suspend fun configureWatch(account: MailAccount, alerts: Boolean, autoTo: String,
        reviewedUnknown: Boolean = false, contextual: Boolean = false): MailChange =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val old = records()[account.id] ?: return@withLock MailChange.STALE
                if (old.account != account || account.paused || account.incoming != MailCheck.OK)
                    return@withLock MailChange.STALE
                if (autoTo.isNotEmpty() && (account.outgoing != MailCheck.OK ||
                        !MailDraft.validAddress(autoTo) || records().values.any {
                            it.account.address.equals(autoTo, true)
                        })) return@withLock MailChange.FAILED
                if (pending.containsKey(account.address)) return@withLock MailChange.STALE
                if (autoTo.isNotEmpty() && old.watch.uncertain != reviewedUnknown) return@withLock MailChange.STALE
                val updated = account.copy(alerts = alerts, autoTo = autoTo,
                    contextualReply = contextual && autoTo.isNotEmpty(),
                    watchId = if (alerts || autoTo.isNotEmpty()) UUID.randomUUID().toString() else "")
                val watch = old.watch.copy(validity = 0, uid = 0, notice = "",
                    uncertain = old.watch.uncertain && autoTo.isEmpty())
                save(account.id, old.copy(account = updated, watch = watch))
            }
        }

    // Commit the cursor and submission reservation together before any SMTP operation.
    suspend fun pollWatch(account: MailAccount, now: Long, enabled: () -> Boolean = { true }): Boolean = withContext(Dispatchers.IO) {
        if (!enabled() || account.watchId.isBlank() || account.paused || account.incoming != MailCheck.OK)
            return@withContext false
        val before = lock.withLock { records()[account.id]?.takeIf { it.account == account }?.watch }
            ?: return@withContext false
        val page = watchWindow(account, before, enabled) ?: return@withContext false
        val own = lock.withLock { records().values.map { it.account.address } }
        val plan = before.plan(account, page, now, own) ?: return@withContext false
        val candidate = plan.second
        val message = if (candidate != null && account.contextualReply) {
            val row = page.rows.singleOrNull { candidate.matches(it) } ?: return@withContext false
            if (!enabled()) return@withContext false
            // No SMTP attempt yet. Leave the cursor intact for the next scheduled poll.
            val content = body(account, row) ?: return@withContext false
            if (content.check == MailCheck.NETWORK) return@withContext false
            candidate.contextual(content)
        } else candidate
        val job = currentCoroutineContext().job
        val (reserved, outgoing) = lock.withLock {
            val entry = records()[account.id] ?: return@withContext false
            if (entry.account != account || pending.containsKey(account.address)) return@withContext false
            if (!enabled()) return@withContext false
            if (entry.watch != before || records().values.map { it.account.address } != own)
                return@withContext false
            // Unsupported or mismatched text still produces the alert, without consuming a send.
            val next = if (message == null && candidate != null)
                before.copy(uid = plan.first.uid, notice = plan.first.notice) else plan.first
            val saved = entry.copy(watch = next)
            if (save(account.id, saved, revoke = false) != MailChange.SAVED) return@withContext false
            if (message != null) pending[account.address] = job
            else return@withContext account.alerts && entry.watch.validity == saved.watch.validity
            saved to message
        }
        try {
            ensureActive()
            val result = try {
                if (!enabled()) Delivery.NOT_SENT else provider.send(requireNotNull(outgoing), reserved.code)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Delivery.UNKNOWN
            }
            lock.withLock {
                if (records()[account.id] !== reserved) return@withLock false
                if (result != Delivery.UNKNOWN) save(account.id,
                    reserved.copy(watch = reserved.watch.copy(uncertain = false)), revoke = false)
                account.alerts
            }
        } finally {
            withContext(NonCancellable) { lock.withLock { pending.remove(account.address, job) } }
        }
    }

    suspend fun watchUncertain(account: MailAccount) = withContext(Dispatchers.IO) {
        lock.withLock { records()[account.id]?.takeIf { it.account == account }?.watch?.uncertain == true }
    }

    suspend fun list() = directory().accounts

    suspend fun directory(retry: Boolean = false) = withContext(Dispatchers.IO) {
        lock.withLock {
            if (retry && pending.isEmpty()) {
                entries = null
                meetings.retain(records().values.map { it.account })
            }
            MailDirectory(records().values.map { it.account }.sortedBy { it.address }, unavailable)
        }
    }

    private fun save(id: String, entry: MailCredential?, revoke: Boolean = true): MailChange {
        if (!vault.write(id, entry)) return MailChange.STORAGE
        if (revoke) meetings.revoke(id)
        val previous = records()[id]?.account
        if (previous != null && (entry == null || entry.account.paused || entry.account.incoming != MailCheck.OK ||
                entry.account.version != previous.version || entry.account.address != previous.address)) onInboxRevoked(id)
        if (entry == null) records().remove(id) else records()[id] = entry
        publishNotices()
        return MailChange.SAVED
    }

    suspend fun change(account: MailAccount, disconnect: Boolean): MailChange = withContext(Dispatchers.IO) {
        lock.withLock {
            val old = records()[account.id] ?: return@withLock MailChange.STALE
            if (old.account != account) return@withLock MailChange.STALE
            pending.remove(account.address)?.cancel()
            val updated = account.copy(alerts = false, autoTo = "", contextualReply = false, watchId = "", paused = !account.paused, version = UUID.randomUUID().toString())
            save(account.id, if (disconnect) null else old.copy(account = updated, watch = old.watch.copy(notice = "")))
        }
    }

    suspend fun draft(account: MailAccount): DraftSlot? = withContext(Dispatchers.IO) {
        lock.withLock {
            val current = records()[account.id] ?: return@withLock null
            if (account.paused || current.account != account) return@withLock null
            DraftSlot.read(current.draft)
        }
    }

    internal suspend fun startNextLetter(account: MailAccount, expected: DraftSlot, mail: MailDraft,
        origin: ReplyOrigin? = null, allowed: () -> Boolean = { true }): Boolean = withContext(Dispatchers.IO) {
        lock.withLock {
            val entry = records()[account.id] ?: return@withLock false
            if (entry.account != account || account.paused || account.outgoing != MailCheck.OK ||
                entry.draft != expected.raw || pending.containsKey(account.address) || !expected.completedSend ||
                expected.dispatch?.version != account.version || expected.draft == mail || mail.multiple ||
                mail.attachment != null || !mail.validTo || !mail.validSubject || !mail.validBody || mail.body.isBlank() ||
                origin != null && (!origin.current(account, mail.to) || expected.reply?.sameMessage(origin) == true))
                return@withLock false
            val next = DraftSlot.encode(mail, reply = origin)
            ensureActive()
            if (!allowed()) return@withLock false
            save(account.id, entry.copy(draft = next), revoke = false) == MailChange.SAVED
        }
    }

    suspend fun editDraft(account: MailAccount, expected: DraftSlot, draft: MailDraft?,
        reply: ReplyOrigin? = expected.reply, forward: ForwardOrigin? = expected.forward,
        allowed: () -> Boolean = { true }): MailChange =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val entry = records()[account.id] ?: return@withLock MailChange.STALE
                if (account.paused || entry.account != account || entry.draft != expected.raw)
                    return@withLock MailChange.STALE
                if (pending.containsKey(account.address) || expected.dispatch?.result == Delivery.UNKNOWN ||
                    expected.remote == RemoteDraft.UNKNOWN || draft != null && expected.dispatch?.reviewable == false)
                    return@withLock MailChange.STALE
                if (draft != null && (!draft.validTo || !draft.validSubject || !draft.validBody || expected.damaged))
                    return@withLock MailChange.FAILED
                if (draft != null && (expected.raw != null && (reply !== expected.reply || forward !== expected.forward) ||
                        forward != null && (reply != null || !forward.current(account)) ||
                        reply != null && (draft.multiple || !reply.current(account, draft.to)))) return@withLock MailChange.STALE
                if (draft?.attachment != null && (reply != null || forward != null)) return@withLock MailChange.FAILED
                val value = draft?.let { DraftSlot.encode(it, reply = reply, forward = forward) }
                ensureActive()
                if (!allowed()) return@withLock MailChange.STALE
                save(account.id, entry.copy(draft = value), revoke = false)
            }
        }

    suspend fun uploadConfirmed(account: MailAccount, expected: DraftSlot): RemoteDraft? = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext().job
        val mail = expected.draft ?: return@withContext null
        if (!expected.canUpload || account.paused || account.incoming != MailCheck.OK) return@withContext null
        fun credential(entry: MailCredential, status: RemoteDraft) =
            entry.copy(draft = DraftSlot.encode(mail, remote = status))
        val reserved = lock.withLock {
            val entry = records()[account.id] ?: return@withContext null
            if (entry.account != account || entry.draft != expected.raw || pending.containsKey(account.address))
                return@withContext null
            val locked = credential(entry, RemoteDraft.UNKNOWN)
            if (save(account.id, locked, revoke = false) != MailChange.SAVED) return@withContext null
            pending[account.address] = job
            locked
        }
        try {
            ensureActive()
            val message = MailSubmission(account.address, mail,
                DispatchRecord(UUID.randomUUID().toString(), account.version, System.currentTimeMillis()))
            val result = try {
                provider.upload(account, message, reserved.code)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                RemoteDraft.UNKNOWN
            }
            lock.withLock {
                ensureActive()
                if (records()[account.id] !== reserved || pending[account.address] !== job ||
                    result == RemoteDraft.UNKNOWN) return@withLock RemoteDraft.UNKNOWN
                if (save(account.id, credential(reserved, result), revoke = false) == MailChange.SAVED)
                    result else RemoteDraft.UNKNOWN
            }
        } finally {
            withContext(NonCancellable) { lock.withLock { pending.remove(account.address, job) } }
        }
    }

    /** A single live instruction is never a saved draft. Reserve the same account slot as the
     * editor, re-read the exact original and keep checking the live guard up to SMTP DATA. */
    internal suspend fun submitDirect(
        account: MailAccount, mail: MailDraft, operation: String, now: Long,
        row: AccountHeader?, origin: ReplyOrigin?, reply: Boolean, commit: () -> Boolean, allowed: () -> Boolean
    ): Delivery = withContext(Dispatchers.IO) {
        if (!allowed() || account.paused || account.outgoing != MailCheck.OK ||
            MailService.resolve(account.address) == null || mail.body.isBlank() || mail.multiple ||
            mail.attachment != null || !mail.validTo || !mail.validSubject || !mail.validBody ||
            (row == null) != (origin == null) || reply && origin == null) return@withContext Delivery.NOT_SENT
        val job = currentCoroutineContext().job
        val reserved = lock.withLock {
            val entry = records()[account.id] ?: return@withContext Delivery.NOT_SENT
            if (entry.account != account || pending.containsKey(account.address) ||
                entry.draft?.let { DraftSlot.read(it).dispatch?.result == Delivery.UNKNOWN } == true ||
                !allowed()) return@withContext Delivery.NOT_SENT
            pending[account.address] = job
            entry
        }
        try {
            fun live() = job.isActive && allowed()
            if (row != null && origin != null) {
                if (row.account != account || account.incoming != MailCheck.OK || !origin.current(account, mail.to) ||
                    !row.header.key.belongsTo(account) || !live()) return@withContext Delivery.NOT_SENT
                val fresh = try {
                    provider.body(account, reserved.code, row.header)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    return@withContext Delivery.NOT_SENT
                }
                if (!origin.sameMessage(row.replyOrigin(fresh))) return@withContext Delivery.NOT_SENT
            }
            val message = MailSubmission(account.address, mail, DispatchRecord(operation, account.version, now),
                origin.takeIf { reply }, allowed = ::live)
            val ready = lock.withLock {
                val active = records()
                active[account.id] === reserved && pending[account.address] === job &&
                    (row != null || active.values.count { !it.account.paused && it.account.outgoing == MailCheck.OK } == 1) &&
                    live() && commit()
            }
            if (!ready) return@withContext Delivery.NOT_SENT
            val result = try {
                provider.send(message, reserved.code)
            } catch (cancelled: CancellationException) {
                ensureActive()
                Delivery.UNKNOWN
            } catch (_: Exception) {
                Delivery.UNKNOWN
            }
            if (result != Delivery.UNKNOWN || !live() || account.incoming != MailCheck.OK) return@withContext result
            // Absence in an IMAP sent folder is not proof of non-delivery.
            val evidence = try {
                provider.evidence(account, reserved.code, operation, mail.to)
            } catch (cancelled: CancellationException) {
                ensureActive()
                SentEvidence.UNAVAILABLE
            } catch (_: Exception) {
                SentEvidence.UNAVAILABLE
            }
            if (evidence == SentEvidence.MATCH) Delivery.CHECKED_SENT else Delivery.UNKNOWN
        } finally {
            withContext(NonCancellable) { lock.withLock { pending.remove(account.address, job) } }
        }
    }

    /** Persist UNKNOWN first. Even a process death after DATA cannot make the old review reusable. */
    suspend fun sendConfirmed(account: MailAccount, expected: DraftSlot,
        allowed: () -> Boolean = { true }): Delivery? = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext().job
        val mail = expected.draft ?: return@withContext null
        if (MailService.resolve(account.address) == null) return@withContext null
        if (expected.reply?.current(account, mail.to) == false || expected.forward?.current(account) == false) return@withContext null
        val record = DispatchRecord(UUID.randomUUID().toString(), account.version, System.currentTimeMillis())
        val pair = lock.withLock {
            val entry = records()[account.id] ?: return@withContext null
            if (entry.account != account || account.paused || account.outgoing != MailCheck.OK ||
                pending.containsKey(account.address) || !expected.canSubmit || entry.draft != expected.raw)
                return@withContext null
            // Construct before reserving so a validation failure cannot strand a pending job.
            val submission = MailSubmission(account.address, mail, record, expected.reply, allowed = allowed)
            val reserved = entry.copy(draft = DraftSlot.encode(mail, record, expected.reply, expected.forward))
            ensureActive()
            if (!allowed()) return@withContext null
            if (save(account.id, reserved, revoke = false) != MailChange.SAVED) return@withContext null
            pending[account.address] = job
            reserved to submission
        }
        try {
            ensureActive()
            val result = try {
                if (allowed()) provider.send(pair.second, pair.first.code) else Delivery.NOT_SENT
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Delivery.UNKNOWN
            }
            lock.withLock {
                ensureActive()
                if (records()[account.id] !== pair.first || pending[account.address] !== job ||
                    result == Delivery.UNKNOWN) return@withLock Delivery.UNKNOWN
                val saved = save(account.id, pair.first.copy(
                    draft = DraftSlot.encode(mail, record.copy(result = result), expected.reply, expected.forward)), revoke = false)
                if (saved == MailChange.SAVED) result else Delivery.UNKNOWN
            }
        } finally {
            withContext(NonCancellable) { lock.withLock { pending.remove(account.address, job) } }
        }
    }

    suspend fun evidence(account: MailAccount, expected: DraftSlot): SentEvidence? {
        val record = expected.dispatch ?: return null
        val letter = expected.draft ?: return null
        if (letter.multiple || record.result != Delivery.UNKNOWN || record.version != account.version) return null
        return read(account) { code ->
            if (lock.withLock { records()[account.id]?.draft != expected.raw }) SentEvidence.UNAVAILABLE
            else provider.evidence(account, code, record.operation, letter.to)
        }
    }

    suspend fun reconcile(account: MailAccount, expected: DraftSlot, sent: Boolean): MailChange =
        withContext(Dispatchers.IO) {
            lock.withLock {
                val entry = records()[account.id] ?: return@withLock MailChange.STALE
                val record = expected.dispatch ?: return@withLock MailChange.STALE
                val mail = expected.draft ?: return@withLock MailChange.STALE
                if (entry.account != account || account.paused || entry.draft != expected.raw ||
                    record.result != Delivery.UNKNOWN || pending.containsKey(account.address)) return@withLock MailChange.STALE
                val checked = if (sent) Delivery.CHECKED_SENT else Delivery.CHECKED_NOT_SENT
                save(account.id, entry.copy(
                    draft = DraftSlot.encode(mail, record.copy(result = checked), expected.reply, expected.forward)), revoke = false)
            }
        }

    suspend fun inbox(account: MailAccount) = read(account) { provider.inbox(account.address, it) }

    suspend fun parts(account: MailAccount, header: InboxHeader): MailParts? {
        if (!InboxCursor(header.key, listOf(header.uid)).belongsTo(account)) return null
        return read(account) { provider.parts(account, it, header) }
    }

    suspend fun part(account: MailAccount, header: InboxHeader, part: MailPart): MailBody? {
        if (!part.readable || !part.belongsTo(header) || !InboxCursor(header.key, listOf(header.uid)).belongsTo(account)) return null
        return read(account) { provider.part(account, it, header, part) }
    }

    suspend fun body(account: MailAccount, header: InboxHeader): MailBody? {
        if (!InboxCursor(header.key, listOf(header.uid)).belongsTo(account)) return null
        return read(account) { provider.body(account, it, header) }
    }

    suspend fun arrivals(account: MailAccount, since: Long, validity: Long, after: Long): MailArrivals? =
        read(account) { provider.arrivals(account, it, since, validity, after) }

    suspend fun search(account: MailAccount, query: InboxSearch): InboxPage? =
        read(account) { provider.search(account, it, query) }

    suspend fun refresh(account: MailAccount, cached: List<InboxHeader>): InboxPage? {
        if (cached.isEmpty()) return page(account)
        val key = cached.first().key
        if (cached.any { it.key != key } || !InboxCursor(key, cached.map { it.uid }).belongsTo(account)) return null
        return read(account) { provider.refresh(account, it, cached) }
    }

    suspend fun page(account: MailAccount, cursor: InboxCursor? = null): InboxPage? {
        if (cursor != null && !cursor.belongsTo(account)) return null
        return read(account) { provider.page(account, it, cursor) }
    }

    private suspend fun <T> read(account: MailAccount, action: suspend (String) -> T): T? = withContext(Dispatchers.IO) {
        val request = currentCoroutineContext().job
        val code = lock.withLock {
            val entry = records()[account.id] ?: return@withContext null
            if (entry.account != account || account.paused || account.incoming != MailCheck.OK ||
                pending.containsKey(account.address)) return@withContext null
            pending[account.address] = request
            entry.code
        }
        try {
            val result = action(code)
            lock.withLock {
                ensureActive()
                result.takeIf { records()[account.id]?.account == account && pending[account.address] === request }
            }
        } finally {
            withContext(NonCancellable) { lock.withLock { pending.remove(account.address, request) } }
        }
    }

    suspend fun connect(address: String, code: String, replacing: MailAccount? = null): MailResult =
        withContext(Dispatchers.IO) {
            require(MailService.resolve(address) != null && validMailCode(code))
            val request = currentCoroutineContext().job
            lock.withLock {
                val existing = records().values.firstOrNull { it.account.address == address }?.account
                if (unavailable > 0 && replacing == null) return@withContext MailResult(MailChange.STORAGE)
                if (existing != replacing) return@withContext MailResult(
                    if (replacing == null) MailChange.DUPLICATE else MailChange.STALE
                )
                if (pending.containsKey(address)) return@withContext MailResult(MailChange.DUPLICATE)
                pending[address] = request
            }
            try {
                val incoming = provider.check(MailChannel.IMAP, address, code)
                ensureActive()
                val outgoing = provider.check(MailChannel.SMTP, address, code)
                lock.withLock {
                    ensureActive()
                    val status = when {
                        pending[address] !== request -> MailChange.STALE
                        incoming != MailCheck.OK && outgoing != MailCheck.OK -> MailChange.FAILED
                        else -> {
                            val id = replacing?.id ?: UUID.randomUUID().toString()
                            val alerts = incoming == MailCheck.OK && replacing?.paused != true &&
                                (replacing == null || replacing.alerts)
                            val account = MailAccount(id, address, incoming, outgoing, System.currentTimeMillis(),
                                paused = replacing?.paused == true, alerts = alerts,
                                watchId = if (alerts) UUID.randomUUID().toString() else "")
                            val previous = records()[id]
                            save(id, previous?.copy(account = account, code = code,
                                watch = previous.watch.copy(validity = 0, uid = 0, notice = "")) ?: MailCredential(account, code))
                        }
                    }
                    MailResult(status, incoming, outgoing)
                }
            } finally {
                withContext(NonCancellable) { lock.withLock { pending.remove(address, request) } }
            }
        }
}
