// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

import io.sunaro.app.core.connectors.NimHome
import io.sunaro.app.core.connectors.WorkspaceActionProposal
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.letters.Mailbox
import io.sunaro.app.core.letters.NimErrand
import io.sunaro.app.core.mail.AccountHeader
import io.sunaro.app.core.mail.MailBody
import io.sunaro.app.core.mail.PhoneAction
import io.sunaro.app.core.privacy.OutboundPrivacyGateway

internal enum class LiveCallModality { VOICE, VIDEO }

internal enum class ToolSurface(val nim: Boolean, val modality: LiveCallModality?) {
    CHAT_TEXT(false, null), CHAT_VOICE(false, LiveCallModality.VOICE), CHAT_VIDEO(false, LiveCallModality.VIDEO),
    NIM_TEXT(true, null), NIM_VOICE(true, LiveCallModality.VOICE), NIM_VIDEO(true, LiveCallModality.VIDEO)
}

internal enum class ToolOutcome { SAVED, SERVER_ACCEPTED, SENT_COPY, APP_HANDOFF, NOT_SENT, UNKNOWN }

/** Opaque provider identifiers belong to the caller, never to a model or spoken transcript. */
internal class ToolReceipt(val operationId: String, val outcome: ToolOutcome, val resourceId: String? = null)

internal enum class LiveCallToolKind {
    MAIL_LIST, MAIL_READ, MAIL_DRAFT, WORKSPACE_READ, WORKSPACE_WRITE, CALENDAR_SLOTS,
    TASKS_AGENDA, MORNING_BRIEF, NOTES_SEARCH, SMART_HOME_READ, SMART_HOME_CONTROL,
    MEMORY_AUDIT, ROUTINE_DRY_RUN, PROJECT_UPDATES, CONNECTOR_OVERVIEW, CONNECTOR_CONNECT,
    PHONE_ACTION, VISION_EXTRACT, NOTE_APPEND, TASK_CREATE, TOOL_NOTICE, TOOL_RECEIPT, MESSAGE_READ
}

/** The ordinal is one-based in speech, rendered rows and draft references. IDs are never spoken. */
internal data class LiveCallMailPreview(
    val index: Int, val subject: String, val from: String, val date: String, val snippet: String,
    val accountId: String, val headerUid: String
) {
    override fun toString() = "LiveCallMailPreview($index)"
}

/** A name may occupy [to] until the person supplies a valid address. It never authorizes delivery. */
internal data class LiveCallMailDraft(
    val to: String, val subject: String, val body: String,
    val replyIndex: Int? = null, val accountId: String? = null
) {
    override fun toString() = "LiveCallMailDraft(redacted)"
}

internal class LiveNoteAppend(val id: String, val updatedAt: Long, val addition: String)

/** A transient HUD turn. No executable callbacks, OAuth credentials or reusable approvals. */
internal data class LiveCallActionCard(
    val id: String,
    val kind: LiveCallToolKind,
    val title: String,
    val subtitle: String = "",
    val body: String = "",
    val spokenSummary: String,
    val providerId: String? = null,
    val workspaceProposal: WorkspaceActionProposal? = null,
    val mailRows: List<LiveCallMailPreview> = emptyList(),
    val mailDraft: LiveCallMailDraft? = null,
    val homeCommand: NimHome? = null,
    val phoneAction: PhoneAction? = null,
    val noteAppend: LiveNoteAppend? = null,
    val errand: NimErrand? = null,
    val requiresConfirmation: Boolean = false,
    val needsConnection: Boolean = false,
    val pendingCommand: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val receipt: ToolReceipt? = null
) {
    val resultText: String get() = when {
        kind == LiveCallToolKind.MAIL_LIST && mailRows.isNotEmpty() ->
            mailRows.joinToString("\n") { "${it.index}. ${it.subject} · ${it.from}" } +
                if (subtitle.isBlank()) "" else "\n$subtitle"
        kind == LiveCallToolKind.MAIL_READ && mailRows.isNotEmpty() -> "$title · $subtitle\n$body"
        else -> body.ifBlank { spokenSummary }
    }

    init {
        if (kind == LiveCallToolKind.WORKSPACE_WRITE || kind == LiveCallToolKind.MAIL_DRAFT ||
            kind == LiveCallToolKind.SMART_HOME_CONTROL || kind == LiveCallToolKind.PHONE_ACTION ||
            kind == LiveCallToolKind.NOTE_APPEND || kind == LiveCallToolKind.TASK_CREATE ||
            noteAppend != null || errand != null || workspaceProposal != null || mailDraft != null || phoneAction != null ||
            homeCommand is NimHome.Lights || homeCommand is NimHome.Device) require(requiresConfirmation)
    }

    override fun toString() = "LiveCallActionCard($kind)"
}

/**
 * Per-call, in-memory only. A new list invalidates the previous selection. Reads carry a
 * generation across suspension so a late IMAP response cannot repopulate a cleared session.
 */
internal class LiveCallSessionCache {
    private var generation = 0L
    private var command = 0L
    private var owner: Boolean? = null
    private val consumed = mutableSetOf<String>()
    private data class Access(val revision: Long, val grants: Set<String>, val ends: Map<String, Long>)
    private var access: Access? = null

    /** Keep IDs, never command text or executable work, across lock/unlock and surface changes. */
    @Synchronized fun beginTurn(turnId: String, surface: ToolSurface, mailbox: Mailbox): Long? {
        if (turnId.isBlank() || owner?.let { it != surface.nim } == true) {
            clear()
            return null
        }
        if (!consumed.add(turnId)) return null
        owner = surface.nim
        val live = Access(mailbox.pauseRevision, mailbox.grants.toSet(), mailbox.grantEnds.toMap())
        if (access != null && live != access) clear()
        access = live
        generation++
        replyReview = null
        lastVisualObservation = null
        return ++command
    }

    @Synchronized fun currentTurn(version: Long) = version == command

    @Synchronized fun clearIfCurrent(version: Long) {
        if (currentTurn(version)) clear()
    }

    @Synchronized fun binding(): Long = generation

    @Synchronized fun matches(version: Long, row: AccountHeader?): Boolean =
        generation == version && !workspaceMail && (row == null || headers.any { it === row })

    private var headers = emptyList<AccountHeader>()
    private var replyReview: Pair<String, AccountHeader>? = null
    @Volatile var workspaceMail = false
        private set
    @Volatile var selectedNotice: InfoItem? = null
        private set

    @Synchronized fun selectNotice(item: InfoItem?) {
        if (workspaceMail) selectWorkspaceMail() else rows = emptyList()
        selectedNotice = item
    }

    @Synchronized fun selectWorkspaceMail() {
        rows = emptyList()
        workspaceMail = true
    }

    var rows: List<AccountHeader>
        @Synchronized get() = headers.toList()
        @Synchronized set(value) {
            generation++
            headers = value.toList()
            workspaceMail = false
            selectedNotice = null
            replyReview = null
            lastMailBody = null
        }

    @get:Synchronized @set:Synchronized
    var lastMailBody: Pair<AccountHeader, MailBody>? = null

    @get:Synchronized @set:Synchronized
    var lastVisualObservation: String? = null

    @Synchronized fun beginList(): Long {
        rows = emptyList()
        return generation
    }

    @Synchronized fun beginRead(row: AccountHeader?) {
        generation++
        replyReview = null
        if (row == null || lastMailBody?.first !== row) lastMailBody = null
    }

    @Synchronized fun publish(listGeneration: Long, result: List<AccountHeader>): Boolean {
        if (listGeneration != generation) return false
        rows = result
        return true
    }

    @Synchronized fun select(row: AccountHeader, body: MailBody, expected: Long = generation): Boolean {
        if (generation != expected) return false
        if (headers.none { it === row }) return false
        generation++
        replyReview = null
        lastMailBody = row to body
        return true
    }

    /** A reused IMAP UID in another account/version must never retarget an existing draft. */
    @Synchronized fun bindReply(cardId: String, index: Int, row: AccountHeader): Boolean {
        if (headers.getOrNull(index - 1) !== row) return false
        replyReview = cardId to row
        return true
    }

    @Synchronized fun replyRow(cardId: String): AccountHeader? =
        replyReview?.takeIf { it.first == cardId }?.second

    /** Move only the inbox selection between two modalities of this call. Never transfer a review. */
    fun moveMailTo(destination: LiveCallSessionCache) {
        require(destination !== this)
        val transferred: Set<String>
        val role: Boolean?
        val originalAccess: Access?
        val (list, selection, workspace) = synchronized(this) {
            transferred = consumed.toSet()
            role = owner
            originalAccess = access
            Triple(headers, lastMailBody, workspaceMail).also { clear() }
        }
        synchronized(destination) {
            if (destination.owner != null && destination.owner != role) return
            destination.clear()
            destination.owner = role
            destination.access = originalAccess
            destination.consumed.addAll(transferred)
            if (workspace) destination.selectWorkspaceMail() else destination.rows = list
            selection?.let { (row, body) -> destination.select(row, body) }
        }
    }

    @Synchronized fun clear() {
        command++
        access = null
        rows = emptyList()
        lastVisualObservation = null
    }
}

private val tag = Regex("""</?[A-Za-z][A-Za-z0-9-]*(?:\s[^<>]*)?/?>""")
private val link = Regex("""!?\[([^\]\n]*)\]\([^)\n]*\)""")
private val markup = Regex("""(?m)^\s*[-•] +(?:\[ \] )?|[*#~\x60<>]|_{2,}""")
private val whitespace = Regex("""[\s\p{Z}\p{C}]+""")

/** Inspect the entire field before truncation, and again after removing formatting. */
internal fun callPreview(raw: String, limit: Int = 2400): String {
    val text = OutboundPrivacyGateway.redact(raw).text.replace(tag, "")
        .filterNot { it.isISOControl() && it != '\n' && it != '\t' }
    return OutboundPrivacyGateway.redact(text).text.trim().take(limit).dropLastWhile(Char::isHighSurrogate)
}

internal fun callSpeech(raw: String): String {
    val text = callPreview(raw).replace(link) { it.groupValues[1] }.replace(markup, "").replace(whitespace, " ")
    return callPreview(text, 140)
}
