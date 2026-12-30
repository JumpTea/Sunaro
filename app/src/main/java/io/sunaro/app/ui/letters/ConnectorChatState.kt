// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.compose.runtime.*
import io.sunaro.app.core.mail.*
import io.sunaro.app.core.brain.AgentIntent
import io.sunaro.app.core.brain.AgentTool
import java.time.ZoneId
import kotlinx.coroutines.*

internal enum class HandoffKind { EXTERNAL, ACCOUNT, DOCUMENT }

internal data class HandoffEnvelope(
    val kind: HandoffKind,
    val action: String,
    val status: String,
    val at: Long
) {
    fun text(): String = "$action · $status"
}

/** Immutable three-part brief kept in history so later follow-ups never shrink an earlier card. */
internal data class BriefSnapshot(
    val summary: String,
    val calendar: String,
    val tasks: String,
    val createdAt: Long,
    val rowKeys: List<String> = emptyList()
) {
    val mail: String get() = summary
    fun text(): String = listOf(
        uiString(R.string.ui_connector_chat_state_schedule) + calendar.ifBlank { uiString(R.string.ui_connector_calendar_calendar_unread) }.removePrefix(uiString(R.string.ui_agenda_calendar_prefix)),
        uiString(R.string.ui_connector_chat_state_mail) + summary.ifBlank { uiString(R.string.ui_connector_chat_state_mail_unchecked) },
        uiString(R.string.ui_connector_chat_state_tasks) + tasks.ifBlank { uiString(R.string.ui_connector_chat_state_no_tasks) }
    ).joinToString("\n")
}

private const val MAX_PRIVATE_SCAN = 4096

private fun nextTurnAt(at: Long): Long {
    val next = if (at == Long.MAX_VALUE) Long.MAX_VALUE else at + 1
    return maxOf(next, System.currentTimeMillis())
}

/** The account/mail version that produced a meeting draft. Rechecked before opening the calendar. */
internal data class MeetingGuard(
    val accountId: String,
    val version: String,
    val headerKey: InboxKey,
    val mailVersion: String?,
    val paused: Boolean,
    val previewedAt: Long,
    val zone: ZoneId,
    val leadMinutes: Int?
)

/** Shared transient state. Only the calendar and mail controllers can mutate protected fields. */
internal sealed class ConnectorChatState(
    internal val accounts: MailAccounts,
    private val scope: CoroutineScope,
    protected val permitted: () -> Boolean,
    protected val calendar: (Long, Long) -> Boolean?
) {
    internal val calendarPermitted: Boolean get() = permitted()
    var choices by mutableStateOf(emptyList<MailAccount>())
        protected set
    protected var lookup: HomeMailRequest? = null
    protected var missingAccount = false
    protected var explicitConnect = false
    protected var armedHandoff: HandoffEnvelope? = null
    var handoffReceipt by mutableStateOf<HandoffEnvelope?>(null)
        protected set
    protected var meetingGuard: MeetingGuard? = null
    val meetingLead: Int? get() = meetingGuard?.leadMinutes
    var question by mutableStateOf("")
        private set
    var rows by mutableStateOf(emptyList<AccountHeader>())
        protected set
    var selected by mutableStateOf<AccountHeader?>(null)
        protected set
    var body by mutableStateOf<MailBody?>(null)
        protected set
    private var current by mutableStateOf<MailDraft?>(null, referentialEqualityPolicy())
    protected var reviewed by mutableStateOf<MailDraft?>(null, referentialEqualityPolicy())
    protected var retainedTime: NimConnectors.DateChoice? by mutableStateOf(null)
    internal var clock: () -> Long = System::currentTimeMillis
    internal var localZone: () -> ZoneId = ZoneId::systemDefault
    val dateChoice: NimConnectors.DateChoice? get() =
        reply?.let { NimConnectors.dateChoice(it, clock(), localZone()) }?.takeUnless { it == retainedTime }

    protected data class NewLetter(val text: String, val request: HomeMailRequest, val previous: MailDraft)
    protected var replacement by mutableStateOf<NewLetter?>(null)
    val replacing get() = replacement != null

    val canConfirmInChat get() = captureAllowed() && reply != null && dateChoice == null && !replacing && reviewed === reply && !blocked && !busy &&
        pending == null && !manage && reply?.let { it.validTo && it.validSubject && it.validBody && it.body.isNotBlank() } == true
    protected var blocked by mutableStateOf(false)
    var reply: MailDraft?
        get() = current
        protected set(value) {
            reviewed = null
            retainedTime = null
            replacement = null
            blocked = false
            // Identity is the review revision, even when undo restores identical content.
            current = value?.copy()
        }

    // A full preview, never a composer command or an off-screen lazy item, enables voice/text approval.
    fun previewed(mail: MailDraft, account: MailAccount) {
        if (captureAllowed() && !busy && !blocked && !replacing && dateChoice == null && pending == null && mail === reply &&
            account == (sender ?: selected?.account)) reviewed = mail
    }

    fun closeDraft() {
        if (busy) return
        if (sender != null) clear() else {
            reply = null
            message = ""
        }
    }

    var brief by mutableStateOf(false)
        protected set
    protected var persistStyle: (Boolean) -> Unit = {}
    fun useStyle(short: Boolean, store: (Boolean) -> Unit) {
        brief = short
        persistStyle = store
    }

    // Stable command phrases for ReplyWriter. NimBubbles localizes the labels separately.
    val suggestions: List<String> get() = when {
        !captureAllowed() -> emptyList()
        reply != null && !brief && ReplyWriter.shorter(question) -> listOf("以后回复简短些", "更礼貌些")
        reply != null -> if (brief) listOf("更礼貌些", "再简短些") else listOf("再简短些", "更礼貌些")
        selected?.replyOrigin(body) == null -> emptyList()
        NimConnectors.category(requireNotNull(selected).header) == "日程" -> listOf("稍后确认", "委婉拒绝", "请求改期")
        else -> listOf("确认收到", "表达感谢", "先不承诺")
    }

    var message by mutableStateOf("")
    var summary by mutableStateOf("")
    var time by mutableStateOf("")
    var pending by mutableStateOf<CalendarWindow?>(null)
    var appLaunch by mutableStateOf<NimPlan?>(null)
        protected set
    var meeting by mutableStateOf<PhoneAction.Draft?>(null)
        protected set
    var meetingChange by mutableStateOf<PendingMeetingChange?>(null)
        protected set
    var capture by mutableStateOf<CaptureReview?>(null)
        protected set
    var captureAllowed by mutableStateOf<() -> Boolean>({ true })
    private var boundRevision: Long? = null
    private var boundPaused = false

    /** Bind each review and pending job to the current pause cycle, including a pause/resume between frames. */
    fun bindPause(revision: Long, paused: Boolean, allowed: () -> Boolean) {
        if (boundRevision == revision && boundPaused == paused) return
        val invalidate = paused || boundRevision != null && !boundPaused
        boundRevision = revision
        boundPaused = paused
        captureAllowed = allowed
        if (!invalidate) return
        val interruptedSend = sending
        val pendingWrite = editing || writing || meeting != null || meetingChange != null || capture != null ||
            pendingSlot != null || appLaunch != null
        job?.cancel()
        job = null
        busy = false
        sending = false
        stage = ""
        appLaunch = null
        armedHandoff = null
        explicitConnect = false
        meeting = null
        meetingChange = null
        meetingGuard = null
        capture = null
        if (pendingSlot != null) pending = null
        pendingSlot = null
        suggested = null
        waitingInstruction = ""
        generated = null
        if (writing && !editing) {
            choices = emptyList()
            lookup = null
            restoring = false
            missingAccount = false
        }
        // Preserve unsaved text, but invalidate even a dialog holding a structurally identical draft.
        if (editing) {
            reply = reply
            ordinaryTurn()
        }
        if (interruptedSend) {
            manage = true
            message = uiString(R.string.ui_connector_chat_state_sending_interrupted_check_sent_before)
        } else if (pendingWrite) message = if (editing) uiString(R.string.ui_connector_chat_state_draft_kept_review_again_after) else uiString(R.string.ui_connector_chat_state_action_canceled)
    }
    var pendingTasks: () -> List<io.sunaro.app.core.letters.AgentTaskState> = { emptyList() }
    var briefSummary: ((List<String>) -> String)? = null
    var captureReceipt by mutableStateOf<CaptureReceipt?>(null)
        protected set
    var pendingSlot by mutableStateOf<PendingSlotPlan?>(null)
        protected set
    var manage by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var stage by mutableStateOf("")
        protected set
    var sending by mutableStateOf(false)
    protected var job: Job? = null
    val active get() = question.isNotEmpty()
    val editing get() = reply != null

    protected fun resetSensitive() {
        job?.cancel()
        job = null
        slot = null
        generated = null
        waitingInstruction = ""
        person = ""
        sender = null
        restoring = false
        tool = null
        appLaunch = null
        capture = null
        captureReceipt = null
        pendingSlot = null
        meeting = null
        meetingChange = null
        meetingGuard = null
        photo = null
        history = emptyList()
        recentBodies = emptyList()
        question = ""
        lookup = null
        missingAccount = false
        explicitConnect = false
        choices = emptyList()
        rows = emptyList()
        selected = null
        body = null
        suggested = null
        reply = null
        pending = null
        time = ""
        summary = ""
        message = ""
        manage = false
        busy = false
        stage = ""
        sending = false
    }

    protected fun armExternal(action: PhoneAction, now: Long) {
        armedHandoff = HandoffEnvelope(HandoffKind.EXTERNAL, action.label, action.result + "。", now)
    }

    fun disarmHandoff() {
        armedHandoff = null
    }

    fun clear() {
        resetSensitive()
        armedHandoff = null
        handoffReceipt = null
    }

    protected fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        stage = if (sending) uiString(R.string.ui_connector_chat_state_review_submit_email) else uiString(R.string.ui_connected_apps_check_mail_access)
        val task = scope.launch(start = CoroutineStart.LAZY) {
            try {
                block()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                if (isActive && sending) {
                    reply = null
                    manage = true
                }
                if (isActive) {
                    when {
                        sending -> message = uiString(R.string.ui_connector_chat_state_send_status_unknown_check_sent)
                        capture != null -> capture?.error = uiString(R.string.ui_connector_chat_state_could_not_verify_save_try)
                        tool == NimPlan.Brief -> summary = uiString(R.string.ui_connector_chat_state_cannot_read_mail_right_now)
                        else -> message = uiString(R.string.ui_connector_chat_state_could_not_finish_try_again)
                    }
                }
            } finally {
                if (job === coroutineContext.job) {
                    stage = ""
                    sending = false
                    busy = false
                }
            }
        }
        job = task
        task.start()
    }

    var writer: suspend (String, MailDraft?) -> String? = { _, _ -> null }
    protected var generated: MailDraft? = null
    var writerTarget: io.sunaro.app.core.letters.ProjectRecipient? = null
    protected var generationTarget: io.sunaro.app.core.letters.ProjectRecipient? = null
    protected var waitingInstruction = ""
    protected var person = ""
    val incomplete get() = sender != null && reply?.let { !it.validTo || it.body.isBlank() || !it.validSubject } == true

    protected var slot: DraftSlot? = null
    var sender by mutableStateOf<MailAccount?>(null)
        protected set
    protected var restoring = false
    var at by mutableLongStateOf(0L)
        private set
    var history by mutableStateOf(emptyList<ConnectorChat.Turn>())
        protected set
    var tool by mutableStateOf<NimPlan?>(null)
        protected set
    var photo by mutableStateOf<android.net.Uri?>(null)
        private set
    val anchor get() = when {
        pending != null -> "grant"
        tool == NimPlan.Brief -> "question"
        replacing -> "replace"
        incomplete -> "question"
        editing -> "draft"
        time.isNotEmpty() -> "time"
        selected != null && message.isEmpty() -> "mail-" + rows.indexOf(selected)
        question == uiString(R.string.ui_connector_chat_new_mail) && summary.isNotEmpty() -> "summary"
        else -> "question"
    }
    val writing get() = restoring || lookup?.compose != null

    fun picked(uri: android.net.Uri?) {
        if (editing || busy) return
        clear()
        turn(uiString(R.string.ui_connected_apps_choose_photo))
        photo = uri?.takeIf { it.scheme == "content" }
        message = if (photo == null) uiString(R.string.ui_connector_chat_state_no_usable_photo_selected) else uiString(R.string.ui_connector_chat_state_previewed_chat_only_nothing_uploaded)
    }

    private var recentBodies = emptyList<String>()

    protected fun briefSnapshot(): BriefSnapshot? {
        if (tool != NimPlan.Brief || !active) return null
        return BriefSnapshot(
            summary = summary,
            calendar = time,
            tasks = message,
            createdAt = at,
            rowKeys = rows.map { it.account.id + ":" + it.header.uid }
        )
    }

    protected fun turn(text: String) {
        capture = null
        captureReceipt = null
        pendingSlot = null
        if (tool == NimPlan.Capture) tool = null
        appLaunch = null
        armedHandoff = null
        meeting = null
        meetingChange = null
        meetingGuard = null
        handoffReceipt = null
        if (active) {
            val brief = briefSnapshot()
            val answer = brief?.text() ?: listOf(message, reply?.body.orEmpty(), time, selected?.header?.subject.orEmpty(), summary)
                .firstOrNull { it.isNotBlank() }.orEmpty()
            history = (history + ConnectorChat.Turn(question, clipText(answer, 180), at, brief)).takeLast(10)
        }
        at = nextTurnAt(at)
        question = text
        message = ""
    }

    fun ordinaryTurn() {
        // A later "确认发送" must not send a forgotten draft from earlier in the conversation.
        if (editing) {
            reviewed = null
            blocked = true
        }
    }

    // Only user text can cross into normal chat. Keep references and copied local excerpts on device.
    fun privateFollowUp(input: String): Boolean {
        if (MailIntake.blocked(input) != null || Regex("授权码|口令|密码|验证码").containsMatchIn(input)) return true
        val text = input.trim()
        if (Regex("""@|原信|收件人|发件人|回邮件|写信给|草稿|转发邮件|这封|那封""").containsMatchIn(text)) return true
        if (!active) return false
        if (pendingSlot != null && io.sunaro.app.core.letters.SlotParser.parseSwitchCommand(text) != null) return true
        if (NimRegistry.default.resolve(NimInput(text, null, rows.indexOf(selected), rows.size, editing)) != null)
            return true
        if (Regex("""@|邮件|邮箱|原信|回信|来信|草稿|正文|发件|收件|主题|回复|这封|那封|第.{1,5}封|确认发送|发出去|改成|改为|润色|日历|空档|待办|刚才|上面|这段|这些|本地|私密|别发|不要发|总结一下|翻译一下""").containsMatchIn(text))
            return true
        return copiedPrivate(text)
    }

    private fun copiedPrivate(text: String): Boolean {
        if (text.length > MAX_PRIVATE_SCAN) return true
        fun overlaps(value: String?): Boolean {
            if (value.isNullOrBlank()) return false
            val width = minOf(6, text.length, value.length)
            if (width < 2) return text == value
            val fragments = text.lowercase().windowed(width).toHashSet()
            return value.lowercase().windowedSequence(width).any { it in fragments }
        }
        return recentBodies.any(::overlaps) || overlaps(reply?.body) || overlaps(reply?.subject) ||
            overlaps(time) || overlaps(message) || rows.any { overlaps(it.header.subject) || overlaps(it.header.from) } ||
            history.any { overlaps(it.answer) }
    }

    suspend fun capabilities(): String {
        val available = accounts.list().filterNot { it.paused }
        val read = available.any { it.incoming == MailCheck.OK }
        val send = available.any { it.outgoing == MailCheck.OK }
        return "收信权限=$read，发信权限=$send，日历权限=" + permitted() + "。"
    }

    fun turnContext(): String = when {
        editing -> "正在写信，缺地址=" + (reply?.validTo == false) + "，缺正文=" + reply?.body.isNullOrBlank() + "。"
        rows.isNotEmpty() -> "邮箱共" + rows.size + "封，当前序号" + (rows.indexOf(selected) + 1) +
            "，0表示未选。疑似自动通知序号：" + rows.mapIndexedNotNull { index, row ->
                (index + 1).takeIf { NimConnectors.likelyNotification(row.header) }
            }.take(12).joinToString("、") + "。不确定回复对象时追问，不猜序号。"
        writing -> "正在写邮件。"
        else -> ""
    }

    fun localPlan(input: String, request: HomeMailRequest?): NimPlan? =
        NimRegistry.default.resolve(NimInput(input.trim(), request, rows.indexOf(selected), rows.size, editing, original = input))

    // Keep sensitive values, primary approvals and explicit local draft fields on the device.
    fun modelInput(input: String, request: HomeMailRequest?): String? {
        val text = input.trim()
        if (request != null || localPlan(input, request) != null) return null
        if (pendingSlot != null && io.sunaro.app.core.letters.SlotParser.parseSwitchCommand(text) != null) return null
        if (text in setOf("确认发送", "确认发送这封邮件", "取消写信", "取消邮件", "不发了", "关闭草稿") ||
            choices.isNotEmpty() || copiedPrivate(text) || editing && '@' in text) return null
        val safe = AgentIntent.modelText(text, request) ?: return null
        return safe.takeUnless { it == text && privateFollowUp(text) }
    }

    /** A new inbox notice can invalidate an ordinal or an edit. It does not own the user's chat turn. */
    fun afterInference(input: String, safe: String, request: HomeMailRequest?, inferred: AgentIntent?,
        connected: Boolean, previousAt: Long, previousDraft: MailDraft?): AgentIntent? {
        if (request != null || reply !== previousDraft) return null
        if (inferred != null && inferred.tool != AgentTool.CHAT) return inferred.takeIf { !busy && at == previousAt }
        if (!connected || safe != input.trim() || privateFollowUp(input)) return null
        return inferred ?: if (!editing) AgentIntent.chatFallback(input, safe, request) else null
    }

    fun blockedByPause(input: String, request: HomeMailRequest?): Boolean {
        if (captureAllowed()) return false
        val text = input.trim()
        if (editing && text in setOf("取消写信", "取消邮件", "不发了", "关闭草稿")) return false
        val plan = localPlan(input, request)
        if (plan != null) return !plan.readOnlyDuringPause()
        return editing && (incomplete || '@' in text || LetterWriting.requested(text))
    }

    protected var suggested: String? = null
    protected suspend fun ensureActiveJob() = currentCoroutineContext().ensureActive()

    fun claimLaunch(plan: NimPlan): Boolean {
        if (appLaunch !== plan || busy) return false
        appLaunch = null
        if (plan.readOnlyDuringPause() || captureAllowed()) return true
        message = uiString(R.string.ui_connector_chat_state_nim_paused_app_stayed_closed)
        return false
    }

    fun pickedDocument(context: android.content.Context, uri: android.net.Uri?) {
        if (busy || editing) return
        clear()
        turn(uiString(R.string.ui_connector_chat_state_choose_file))
        tool = NimPlan.Document
        if (uri == null || uri.scheme != "content") {
            message = uiString(R.string.ui_connector_chat_state_no_file_selected)
            return
        }
        run {
            stage = uiString(R.string.ui_connector_chat_state_reading_file)
            try {
                val document = context.contentResolver.readMaterial(uri, "")
                try {
                    val text = document.sections.joinToString("")
                    val clipped = text.take(700).dropLastWhile(Char::isHighSurrogate)
                    message = uiString(R.string.ui_connector_chat_state_local_preview) + (if (document.missingTextPages.isEmpty()) "" else uiString(R.string.ui_connector_chat_state_some_pages_have_no_text)) +
                        "\n" + clipped + if (text.length > clipped.length) "…" else ""
                } finally {
                    document.close()
                }
            } catch (e: Exception) {
                ensureActiveJob()
                message = context.getString(materialFailure(e))
            }
        }
    }

    fun listMail() {
        if (busy || editing) return
        if (tool == NimPlan.Meeting || tool == NimPlan.Capture) tool = null
        capture = null
        captureReceipt = null
        pendingSlot = null
        meeting = null
        meetingChange = null
        meetingGuard = null
        selected = null
        body = null
        pending = null
        time = ""
        message = ""
        at = nextTurnAt(at)
        question = uiString(R.string.ui_connector_chat_state_mail_list)
    }

    fun choose(row: AccountHeader) = run {
        if (editing || row !in rows) return@run
        turn(uiString(R.string.ui_connector_chat_state_view_email) + (rows.indexOf(row) + 1) + uiString(R.string.ui_connector_chat_state_list))
        tool = null
        time = ""
        pending = null
        open(row, suggested)
    }

    protected suspend fun open(row: AccountHeader, content: String?) {
        stage = uiString(R.string.ui_connector_chat_state_reading_original_email)
        suggested = null
        selected = row
        body = null
        reply = null
        message = ""
        val result = accounts.body(row.account, row.header)
        ensureActiveJob()
        if (result == null || result.expired || result.check != MailCheck.OK) {
            message = if (result?.expired == true) uiString(R.string.ui_connector_chat_state_email_changed_check_mail_again)
                else uiString(R.string.ui_connector_chat_state_cannot_read_original_safely_as)
            return
        }
        body = result
        result.text?.let { recentBodies = (recentBodies + it).takeLast(4) }
        if (content != null) prepareReply(content, literal = false)
    }

    protected fun prepareReply(text: String, literal: Boolean) {
        if (!captureAllowed()) return
        val row = selected ?: return
        val origin = row.replyOrigin(body)
        if (origin == null) {
            message = uiString(R.string.ui_connector_chat_state_could_not_verify_reply_address)
            return
        }
        val written = if (literal) text else ReplyWriter.draft(text, brief = brief)
        if (written == null || !MailDraft("", "", written).validBody) {
            message = uiString(R.string.ui_connector_chat_state_unsure_what_write_specify_reply)
            return
        }
        val subject = row.header.subject
        reply = MailDraft(origin.replyTo, clipText(
            if (subject.startsWith("Re:", true)) subject else "Re: $subject",
            MailDraft.SUBJECT_LIMIT), written)
        message = ""
    }

}
