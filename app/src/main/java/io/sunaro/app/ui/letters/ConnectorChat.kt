// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import android.Manifest
import androidx.core.content.edit
import androidx.compose.animation.*
import androidx.compose.animation.core.spring
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.sunaro.app.core.hub.AndroidContextPort
import io.sunaro.app.core.mail.*
import io.sunaro.app.core.brain.AgentIntent
import io.sunaro.app.core.brain.AgentTool
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.*

/** A short-lived active handoff marker. Only non-sensitive labels reach the envelope. */
internal const val HANDOFF_TTL_MS = 2 * 60_000L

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
        "日程 · " + calendar.ifBlank { "未读取日历" }.removePrefix("日历 · "),
        "来信 · " + summary.ifBlank { "未查看来信" },
        "待办 · " + tasks.ifBlank { "暂无待办" }
    ).joinToString("\n")
}

private const val MAX_PRIVATE_SCAN = 4096

private fun handoffWithinTtl(at: Long, now: Long): Boolean {
    if (now < at) return false
    val elapsed = now - at
    // A negative difference means the true elapsed time overflowed Long; treat it as expired.
    return elapsed >= 0L && elapsed <= HANDOFF_TTL_MS
}

private fun clipText(text: String, limit: Int): String {
    if (limit <= 0) return ""
    if (text.length <= limit) return text
    return text.take(limit).dropLastWhile(Char::isHighSurrogate)
}

private fun nextTurnAt(at: Long): Long {
    val next = if (at == Long.MAX_VALUE) Long.MAX_VALUE else at + 1
    return maxOf(next, System.currentTimeMillis())
}

private fun saturatedPlusOne(value: Long): Long = if (value == Long.MAX_VALUE) value else value + 1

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

/** Transient local turns. Mail, drafts and calendar results never enter model history. */
internal class ConnectorChat(internal val accounts: MailAccounts, private val scope: CoroutineScope,
    private val permitted: () -> Boolean, private val calendar: (Long, Long) -> Boolean?) {
    var choices by mutableStateOf(emptyList<MailAccount>())
        private set
    private var lookup: HomeMailRequest? = null
    private var missingAccount = false
    private var explicitConnect = false
    private var armedHandoff: HandoffEnvelope? = null
    var handoffReceipt by mutableStateOf<HandoffEnvelope?>(null)
        private set
    private var meetingGuard: MeetingGuard? = null
    val meetingLead: Int? get() = meetingGuard?.leadMinutes
    var question by mutableStateOf("")
        private set
    var rows by mutableStateOf(emptyList<AccountHeader>())
        private set
    var selected by mutableStateOf<AccountHeader?>(null)
        private set
    var body by mutableStateOf<MailBody?>(null)
        private set
    private var current by mutableStateOf<MailDraft?>(null, referentialEqualityPolicy())
    private var reviewed by mutableStateOf<MailDraft?>(null, referentialEqualityPolicy())
    private var retainedTime: NimConnectors.DateChoice? by mutableStateOf(null)
    internal var clock: () -> Long = System::currentTimeMillis
    internal var localZone: () -> ZoneId = ZoneId::systemDefault
    val dateChoice: NimConnectors.DateChoice? get() =
        reply?.let { NimConnectors.dateChoice(it, clock(), localZone()) }?.takeUnless { it == retainedTime }
    fun resolveDate(draft: MailDraft, choice: NimConnectors.DateChoice, useCandidate: Boolean) {
        if (!captureAllowed() || busy || reply !== draft || choice != dateChoice || (useCandidate && choice.unclearHalfDay)) return
        reply = if (useCandidate) draft.copy(body = choice.applyTo(draft.body, choice.next)) else draft
        if (!useCandidate) retainedTime = choice
        message = "请重新核对日期和完整邮件。"
    }

    private data class NewLetter(val text: String, val request: HomeMailRequest, val previous: MailDraft)
    private var replacement by mutableStateOf<NewLetter?>(null)
    val replacing get() = replacement != null
    fun switchDraft(replace: Boolean) {
        val proposal = replacement ?: return
        if (!captureAllowed() || busy || reply !== proposal.previous) return
        replacement = null
        if (replace) {
            clear()
            accept(proposal.text, proposal.request)
        } else {
            reply = proposal.previous
            message = "已保留原稿，请重新核对。"
        }
    }

    val canConfirmInChat get() = captureAllowed() && reply != null && dateChoice == null && !replacing && reviewed === reply && !blocked && !busy &&
        pending == null && !manage && reply?.let { it.validTo && it.validSubject && it.validBody && it.body.isNotBlank() } == true
    private var blocked by mutableStateOf(false)
    var reply: MailDraft?
        get() = current
        private set(value) {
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
        private set
    private var persistStyle: (Boolean) -> Unit = {}
    fun useStyle(short: Boolean, store: (Boolean) -> Unit) {
        brief = short
        persistStyle = store
    }

    val suggestions: List<String> get() = when {
        !captureAllowed() -> emptyList()
        reply != null && !brief && ReplyWriter.shorter(question) -> listOf("以后回复简短些", "更礼貌些")
        reply != null -> if (brief) listOf("更礼貌些", "再简短些") else listOf("再简短些", "更礼貌些")
        selected?.replyOrigin(body) == null -> emptyList()
        NimConnectors.category(requireNotNull(selected).header) == "日程" -> listOf("稍后确认", "委婉拒绝", "请求改期")
        else -> listOf("确认收到", "表达感谢", "先不承诺")
    }

    private fun rewrite(instruction: String) {
        val old = reply
        val next = ReplyWriter.draft(instruction, old?.body.orEmpty(), brief)
        if (next == null || !MailDraft("", "", next).validBody) {
            blocked = true
            message = "没把握怎么改。可以说“委婉拒绝”或“告诉他……”"
        } else if (old == null) prepare(next, literal = true)
        else {
            reply = old.copy(body = next)
            if (next == old.body) message = "已保留原意，没有再删减。"
        }
    }

    fun revise(mail: MailDraft) {
        if (!captureAllowed() || busy || reply == null) return
        reply = mail
        message = ""
    }
    var message by mutableStateOf("")
    var summary by mutableStateOf("")
    var time by mutableStateOf("")
    var pending by mutableStateOf<CalendarWindow?>(null)
    var appLaunch by mutableStateOf<NimPlan?>(null)
        private set
    var meeting by mutableStateOf<PhoneAction.Draft?>(null)
        private set
    var meetingChange by mutableStateOf<PendingMeetingChange?>(null)
        private set
    var capture by mutableStateOf<CaptureReview?>(null)
        private set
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
            message = "发送已中断，请先在邮箱核对发送结果，勿重复发送。"
        } else if (pendingWrite) message = if (editing) "草稿已保留，恢复后请重新核对。" else "本次操作已取消。"
    }
    var pendingTasks: () -> List<io.sunaro.app.core.letters.AgentTaskState> = { emptyList() }
    var briefSummary: ((List<String>) -> String)? = null
    var captureReceipt by mutableStateOf<CaptureReceipt?>(null)
        private set
    var pendingSlot by mutableStateOf<PendingSlotPlan?>(null)
        private set
    var manage by mutableStateOf(false)
    var busy by mutableStateOf(false)
    var stage by mutableStateOf("")
        private set
    var sending by mutableStateOf(false)
    private var job: Job? = null
    val active get() = question.isNotEmpty()
    val editing get() = reply != null

    private fun resetSensitive() {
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

    fun clear() {
        resetSensitive()
        armedHandoff = null
        handoffReceipt = null
    }

    /** Arm before leaving for a system app. It carries no body, draft, number, place or credential. */
    fun armHandoff(kind: HandoffKind, action: String, status: String, now: Long = clock()) {
        armedHandoff = HandoffEnvelope(kind, action, status, now)
    }

    fun armExternalHandoff(action: PhoneAction, now: Long = clock()) {
        armHandoff(HandoffKind.EXTERNAL, action.label, action.result + "。", now)
    }

    fun armAccountHandoff(now: Long = clock()) {
        armHandoff(HandoffKind.ACCOUNT, "邮箱账号", "正在连接或管理邮箱", now)
    }

    fun armDocumentHandoff(now: Long = clock()) {
        armHandoff(HandoffKind.DOCUMENT, "文件", "正在选择文件", now)
    }

    fun disarmHandoff() {
        armedHandoff = null
    }

    /**
     * Always clears every draft, body and private context. Only an active, unexpired
     * intentional handoff keeps a minimal non-sensitive receipt for the next resume.
     */
    fun stopForBackground(now: Long = clock()) {
        val envelope = armedHandoff?.takeIf { handoffWithinTtl(it.at, now) }
        val keepConnect = envelope?.kind == HandoffKind.ACCOUNT
        armedHandoff = null
        resetSensitive()
        if (envelope != null) {
            handoffReceipt = envelope
            if (keepConnect) explicitConnect = true
        } else {
            handoffReceipt = null
        }
    }

    /** Validate and surface the minimal receipt after returning from a short handoff. */
    fun resumeFromBackground(now: Long = clock()): HandoffEnvelope? {
        armedHandoff = null
        val receipt = handoffReceipt ?: return null
        if (!handoffWithinTtl(receipt.at, now)) {
            handoffReceipt = null
            if (receipt.kind == HandoffKind.ACCOUNT) explicitConnect = false
            return null
        }
        return receipt
    }

    private fun run(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        stage = if (sending) "核对并提交邮件" else "检查邮箱授权"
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
                        sending -> message = "发送结果未知，请先核对已发送邮件。"
                        capture != null -> capture?.error = "暂时无法核对或保存，请稍后重试。"
                        tool == NimPlan.Brief -> summary = "邮件暂时无法读取，请稍后重试。"
                        else -> message = "暂时无法完成，请稍后重试。"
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
    private var generated: MailDraft? = null
    var writerTarget: io.sunaro.app.core.letters.ProjectRecipient? = null
    private var generationTarget: io.sunaro.app.core.letters.ProjectRecipient? = null
    private var waitingInstruction = ""
    private var person = ""
    val incomplete get() = sender != null && reply?.let { !it.validTo || it.body.isBlank() || !it.validSubject } == true

    private fun askNext(mail: MailDraft): String = when {
        !mail.validTo -> if (person.isEmpty()) "发给谁？直接告诉我收件人的邮箱地址。"
            else "还不能确定「$person」的邮箱。请直接发一个完整地址。"
        mail.body.isBlank() -> "想对 " + mail.to + " 说什么？直接说正文，或让我自由发挥。"
        !mail.validSubject -> "邮件主题想用什么？"
        else -> ""
    }

    private suspend fun generateLetter(command: String) {
        val allowed = captureAllowed
        if (!allowed()) return
        stage = "拟写邮件"
        val old = reply ?: return
        ordinaryTurn()
        val target = writerTarget
        val previous = old.takeIf { generated === it && generationTarget == target }?.copy(to = "")
        val result = if (LetterWriting.safe(command) && (person.isBlank() || !command.contains(person)))
            writer(command, previous) else null
        ensureActiveJob()
        if (!allowed() || old !== reply || target != writerTarget) return
        val next = LetterWriting.generated(result, old)
        if (next == null) {
            message = if (old.body.isBlank()) "这次没能拟好。你可以直接告诉我正文，邮件还没发。"
                else "这次没能改好，保留了原稿。邮件还没发。"
            return
        }
        reply = if (sender == null) next.copy(subject = old.subject) else next
        generated = reply
        generationTarget = target
        message = askNext(requireNotNull(reply))
    }

    private fun composeTurn(text: String): Boolean {
        val old = reply ?: return false
        if (text in setOf("取消写信", "取消邮件", "不发了", "关闭草稿")) {
            closeDraft()
            return true
        }
        val contact = text.removePrefix("发给").removePrefix("给").removePrefix("邮箱是").trim()
        val address = if (person.isNotBlank() && contact.startsWith(person + "的邮箱是"))
            contact.removePrefix(person + "的邮箱是").trim() else contact
        if (sender != null && MailDraft.validAddress(address)) {
            turn(text)
            reply = old.copy(to = address)
            val instruction = waitingInstruction
            waitingInstruction = ""
            if (instruction.isNotBlank()) {
                run { generateLetter(instruction) }
            } else {
                message = askNext(requireNotNull(reply))
            }
            return true
        }
        if (LetterWriting.requested(text)) {
            turn(text)
            if (!old.validTo) {
                waitingInstruction = text
                message = askNext(old)
            } else run { generateLetter(text) }
            return true
        }
        if (!incomplete || text.contains('@') && text.startsWith("收件人")) return false
        if (NimRegistry.default.resolve(NimInput(text, null, -1, 0, true)) != null) return false
        if (Regex("""讲个|天气|聊聊|你好|笑话|故事|今天几号""").containsMatchIn(text)) return false
        turn(text)
        if ('@' in text || !old.validTo || Regex("""^(?:发吧|发出去|发送|确认|不要发|取消|算了)""").containsMatchIn(text)) {
            message = askNext(old)
            return true
        }
        val body = LetterWriting.content(text)
        val next = if (old.body.isBlank()) old.copy(subject = old.subject.ifBlank { "来信" }, body = body)
            else old.copy(subject = body)
        if (next.validSubject && next.validBody) reply = next
        message = askNext(requireNotNull(reply))
        return true
    }

    private var slot: DraftSlot? = null
    var sender by mutableStateOf<MailAccount?>(null)
        private set
    private var restoring = false
    data class Turn(val ask: String, val answer: String, val at: Long, val brief: BriefSnapshot? = null,
        val followup: Boolean = false)
    var at by mutableLongStateOf(0L)
        private set
    var history by mutableStateOf(emptyList<Turn>())
        private set
    var tool by mutableStateOf<NimPlan?>(null)
        private set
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
        question == "有新邮件" && summary.isNotEmpty() -> "summary"
        else -> "question"
    }
    val writing get() = restoring || lookup?.compose != null

    fun arrivals(notices: Set<String>) {
        if (!captureAllowed() || active || busy || notices.isEmpty()) return
        turn("有新邮件")
        run {
            val watched = accounts.notifiedAccounts(notices)
            ensureActiveJob()
            if (watched.isEmpty()) {
                clear()
                return@run
            }
            val query = HomeMailRequest.inbox()
            lookup = query
            load(query, watched.take(3))
            if (captureAllowed() && rows.isNotEmpty() && watched.size <= 3 && !summary.contains("未读到"))
                accounts.dismissNotices(notices)
        }
    }

    fun picked(uri: android.net.Uri?) {
        if (editing || busy) return
        clear()
        turn("选择照片")
        photo = uri?.takeIf { it.scheme == "content" }
        message = if (photo == null) "未选择可用照片。" else "仅在本次对话预览，未上传。"
    }

    private var recentBodies = emptyList<String>()

    private fun briefSnapshot(): BriefSnapshot? {
        if (tool != NimPlan.Brief || !active) return null
        return BriefSnapshot(
            summary = summary,
            calendar = time,
            tasks = message,
            createdAt = at,
            rowKeys = rows.map { it.account.id + ":" + it.header.uid }
        )
    }

    private fun turn(text: String) {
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
            history = (history + Turn(question, clipText(answer, 180), at, brief)).takeLast(10)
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

    // Keep sensitive values, primary approvals and explicit local draft fields on the device.
    fun modelInput(input: String, request: HomeMailRequest?): String? {
        val text = input.trim()
        if (NimRegistry.direct(text) != null) return null
        if (pendingSlot != null && io.sunaro.app.core.letters.SlotParser.parseSwitchCommand(text) != null) return null
        if (text in setOf("确认发送", "确认发送这封邮件", "取消写信", "取消邮件", "不发了", "关闭草稿") ||
            choices.isNotEmpty() || copiedPrivate(text) || editing && '@' in text) return null
        return AgentIntent.modelText(text, request)
    }

    fun blockedByPause(input: String, request: HomeMailRequest?): Boolean {
        if (captureAllowed()) return false
        val text = input.trim()
        if (editing && text in setOf("取消写信", "取消邮件", "不发了", "关闭草稿")) return false
        val plan = NimRegistry.default.resolve(NimInput(text, request, rows.indexOf(selected), rows.size, editing))
        if (plan != null) return !plan.readOnlyDuringPause()
        return editing && (incomplete || '@' in text || LetterWriting.requested(text))
    }

    fun accept(input: String, request: HomeMailRequest?, intent: AgentIntent? = null, local: (NimPlan) -> String = { "此功能暂不可用。" }): Boolean {
        if (busy) return false
        if (blockedByPause(input, request) || intent != null && !captureAllowed()) {
            ordinaryTurn()
            if (!active) turn("操作已暂停")
            message = "Nim 已暂停，恢复后再操作。"
            return true
        }
        if (pendingSlot != null && !editing && capture == null && intent == null) {
            when (val switch = io.sunaro.app.core.letters.SlotParser.parseSwitchCommand(input)) {
                io.sunaro.app.core.letters.SlotSwitch.Cancel -> {
                    cancelSlotPlan()
                    return true
                }
                io.sunaro.app.core.letters.SlotSwitch.NextInWindow -> {
                    nextSlotForPlan()
                    return true
                }
                is io.sunaro.app.core.letters.SlotSwitch.ChangeWindow -> {
                    changeSlotWindow(switch.spec)
                    return true
                }
                null -> Unit
            }
        }
        CaptureCommand.parse(input)?.let {
            if (intent != null || capture != null) return false
            beginCapture(it)
            return true
        }
        if (!editing && active && input.trim() in setOf("返回列表", "返回邮件列表", "回到列表") && rows.isNotEmpty()) {
            listMail()
            return true
        }
        if (request?.invalid == true) return false
        if ((active || request != null) && MailIntake.blocked(input) != null) {
            message = "请勿在对话中输入口令或授权码。"
            return true
        }
        val text = input.trim()
        if (choices.isNotEmpty()) {
            val index = listOf("第一个", "第二个", "第三个").indexOf(text).takeIf { it >= 0 }
                ?: text.toIntOrNull()?.minus(1)
            val account = index?.let(choices::getOrNull) ?: choices.singleOrNull { it.address == text }
            if (account != null) { select(listOf(account)); return true }
        }
        if (intent?.tool == AgentTool.CHAT) return false
        if (editing && (request?.compose != null || intent?.tool == AgentTool.WRITE)) {
            val newRequest = request?.takeIf { it.compose != null }
                ?: HomeMailRequest.newLetter(AgentIntent.addressIn(text).orEmpty())
            ordinaryTurn()
            replacement = NewLetter(text, newRequest, requireNotNull(reply))
            message = "另写一封会放弃未保存的原稿。"
            return true
        }
        if (replacing && text !in setOf("取消写信", "不发了", "关闭草稿")) {
            message = "请先选择保留原稿或另写一封。"
            return true
        }
        if (intent?.tool == AgentTool.AUTHOR) {
            if (reply == null) return false
            turn(text)
            if (reply?.validTo != true) {
                waitingInstruction = text
                message = askNext(requireNotNull(reply))
            } else run { generateLetter(text) }
            return true
        }
        if (intent?.tool == AgentTool.CONTENT || intent?.tool == AgentTool.SUBJECT) {
            val old = reply ?: return false
            val next = if (intent.tool == AgentTool.CONTENT)
                old.copy(subject = old.subject.ifBlank { "来信" }, body = LetterWriting.content(text))
            else old.copy(subject = text)
            turn(text)
            if (next.validSubject && next.validBody) reply = next
            message = askNext(requireNotNull(reply))
            return true
        }
        if (editing && intent == null && request == null && (captureAllowed() ||
                text in setOf("取消写信", "取消邮件", "不发了", "关闭草稿")) && composeTurn(text)) return true
        val suggestedPlan = intent?.plan(rows.size, rows.indexOf(selected))
        if (intent != null && suggestedPlan == null) return false
        val plan = when {
            suggestedPlan is NimPlan.Mail && intent.tool == AgentTool.WRITE && request?.compose != null -> NimPlan.Mail(request)
            suggestedPlan is NimPlan.Mail && intent.tool == AgentTool.WRITE ->
                NimPlan.Mail(HomeMailRequest.newLetter(AgentIntent.addressIn(text).orEmpty()))
            suggestedPlan is NimPlan.Read && intent.tool == AgentTool.REPLY -> {
                val follow = NimConnectors.follow(text)
                if (follow?.reply == true && follow.index == suggestedPlan.follow?.index)
                    NimPlan.Read(follow, suggestedPlan.window) else suggestedPlan
            }
            else -> suggestedPlan
        } ?: NimRegistry.default.resolve(NimInput(text, request, rows.indexOfFirst { it == selected },
            rows.size, editing)) ?: if (active && (rows.isNotEmpty() || lookup != null) &&
            Regex("^(?:请)?(?:帮我)?(?:回信|回复|回他|回她|那封|这封|刚才|第.+封|改成|发给|收件人|正文|主题)").containsMatchIn(text)) {
            message = "未能确定邮件或操作。请用“回第一封”或打开草稿再编辑。"
            return true
        } else return false
        if (!captureAllowed() && !plan.readOnlyDuringPause()) {
            ordinaryTurn()
            message = "Nim 已暂停，恢复后再操作。"
            return true
        }
        if (editing && input.trim() !in setOf("确认发送", "确认发送这封邮件", "发吧", "发送", "发出去")) {
            reviewed = null
            blocked = true
        }
        if (plan is NimPlan.Preference) {
            turn(text)
            brief = plan.brief
            persistStyle(brief)
            reply?.let { reply = it.copy() }
            message = if (brief) "以后在本机优先拟简短回复。说“恢复默认回复风格”可取消。"
                else "已恢复默认回复风格。"
            return true
        }
        if (plan is NimPlan.Rewrite) {
            turn(text)
            rewrite(plan.instruction)
            return true
        }
        if (plan is NimPlan.Edit) {
            turn(text)
            if (plan.field.isEmpty() && ReplyWriter.directive(plan.value) && !text.startsWith("就说")) {
                rewrite(plan.value)
                return true
            }
            if (reply == null) prepare("")
            val old = reply ?: return true
            reply = when (plan.field) {
                "主题", "标题" -> old.copy(subject = plan.value)
                "收件人" -> if (sender != null) old.copy(to = plan.value) else {
                    message = "回复地址由原信确定，不能更换。"
                    return true
                }
                else -> old.copy(body = plan.value)
            }
            if (incomplete && message.isEmpty()) message = askNext(requireNotNull(reply))
            return true
        }
        if (plan == NimPlan.Confirm) {
            turn(text)
            val mail = reply
            when {
                mail == null -> message = "没有当前草稿，未发送。"
                text !in setOf("确认发送", "确认发送这封邮件") ->
                    message = "未发送。核对无误后说「确认发送」，或点「核对」。"
                !canConfirmInChat -> {
                    message = "未发送，请先核对完整草稿和地址，可点「核对」。"
                }
                else -> send()
            }
            return true
        }
        val window = (plan as? NimPlan.Read)?.window
        val follow = (plan as? NimPlan.Read)?.follow
        if (editing && follow?.reply == true && rows.getOrNull(follow.index) == selected && selected != null &&
            follow.text.isNotEmpty() && window == null) {
            turn(text)
            rewrite(follow.text)
            return true
        }
        if (editing && (window == null || follow != null)) {
            message = "草稿还在。请先保存、发送或关闭草稿。"
            return false
        }
        if (plan is NimPlan.Read && plan.follow?.reply == true &&
            rows.getOrNull(plan.follow.index)?.header?.let(NimConnectors::likelyNotification) == true &&
            plan.follow.text.isBlank() && !editing) {
            turn(text)
            message = "这封看起来是自动通知，可能无人收信。要回复哪封？也可以打开原信再拟稿。"
            return true
        }
        if (plan == NimPlan.Clarify) {
            turn(text)
            selected = null
            body = null
            message = "无法确定是哪封邮件，请按列表编号选择。"
            return true
        }
        if (plan == NimPlan.Meeting) {
            turn(text)
            pending = null
            time = ""
            val command = MeetingCommand.parse(text)
            val row = command?.index(rows.indexOf(selected), rows.size)?.let(rows::getOrNull)
            tool = null
            when {
                command == null || command.unclear ->
                    message = when (command?.mode) {
                        MeetingCommandMode.CANCEL -> "请说明要取消哪封邮件里的会议提醒，如“按第二封邮件取消会议提醒”。"
                        MeetingCommandMode.UPDATE -> "请说明要更新哪封邮件里的会议提醒，如“把第一封邮件里的会议改期”。"
                        else -> "想提前多久？可以说“把这封邮件加入日历，提前 15 分钟提醒我”。"
                    }
                row == null -> message = if (rows.isEmpty()) "请先查信，再选择一封会议邮件。"
                    else "是哪封邮件？可以说“把第一封邮件里的会议加入日历”或“把第一封邮件里的会议改期”。"
                selected == row && body != null -> prepareMeeting(row, command)
                else -> run {
                    open(row, null)
                    if (body != null) prepareMeeting(row, command)
                }
            }
            return true
        }
        if (plan !is NimPlan.Read || tool != null && tool != NimPlan.Brief && tool != NimPlan.Meeting && tool != NimPlan.Capture) {
            val brief = briefSnapshot()
            val prior = if (active) (history + Turn(question,
                brief?.text() ?: clipText(listOf(message, time, summary).filter { it.isNotBlank() }.joinToString("\n"), 180),
                at, brief)).takeLast(10)
                else emptyList()
            clear()
            history = prior
        }
        turn(text)
        if (plan is NimPlan.Read) tool = null
        if (plan == NimPlan.Brief) {
            tool = plan
            val tasks = local(NimPlan.Agenda)
            run { briefToday(tasks) }
            return true
        }
        if (plan is NimPlan.External || plan == NimPlan.ConnectMail || plan == NimPlan.Document) {
            tool = plan
            // Only the resumed launcher may arm a receipt, after it owns this pending plan.
            disarmHandoff()
            explicitConnect = plan == NimPlan.ConnectMail
            appLaunch = plan
            return true
        }
        if (plan !is NimPlan.Read && plan !is NimPlan.Mail && plan != NimPlan.Restore) {
            tool = plan
            message = local(plan)
            return true
        }
        time = ""
        pending = null
        run {
            if (plan is NimPlan.Mail || plan == NimPlan.Restore) {
                restoring = plan == NimPlan.Restore
                val query = (plan as? NimPlan.Mail)?.request ?: HomeMailRequest.inbox()
                lookup = query
                val directory = accounts.directory()
                ensureActiveJob()
                val choices = directory.accounts.filter {
                    !it.paused && (if (writing) it.outgoing else it.incoming) == MailCheck.OK
                }
                if (choices.isEmpty()) {
                    missingAccount = true
                    manage = true
                    message = if (directory.unavailable > 0) "邮箱暂时不可用，请检查连接。"
                        else if (writing) "没有可发信的账号，请检查授权和暂停状态。"
                        else "还没有可以读取的邮箱。可以先连接账号，或从原应用分享邮件。"
                    return@run
                }
                if (choices.size in 1..3 && directory.unavailable == 0 && (!writing || choices.size == 1)) {
                    load(query, choices)
                    if (intent?.tool == AgentTool.WRITE && intent.question.isNotBlank() && reply?.validTo == false &&
                        person.isEmpty()) message = intent.question
                }
                else {
                    this@ConnectorChat.choices = choices
                    message = if (writing) "用哪个邮箱写信？" else "查看哪个邮箱？"
                }
            } else if (follow != null) {
                val row = rows.getOrNull(follow.index)
                if (row == null) {
                    selected = null
                    body = null
                    message = "没有对应编号。请先说“查看最近邮件”，再按列表编号选择。"
                    return@run
                }
                open(row, if (follow.reply) follow.text else null)
                if (intent?.tool == AgentTool.REPLY && follow.reply && reply != null && writerTarget != null &&
                    follow.text.isBlank() && LetterWriting.safe(text)) {
                    // Offer only the user's instruction, never the original letter or its address.
                    generateLetter("为这条请求拟一封回复，信息不足时仅确认收悉。" + text)
                }
            }
            if (window != null) {
                checkTime(window)
                if (editing && captureAllowed()) blocked = false
            }
        }
        return true
    }

    private var suggested: String? = null
    private suspend fun ensureActiveJob() = currentCoroutineContext().ensureActive()

    fun select(selected: List<MailAccount>) {
        val request = lookup ?: return
        if (busy || selected.size !in 1..3 || !choices.containsAll(selected)) return
        if (writing && (selected.size != 1 || !captureAllowed())) return
        choices = emptyList()
        message = ""
        run { load(request, selected) }
    }

    private suspend fun load(request: HomeMailRequest, selected: List<MailAccount>) {
        stage = if (writing) "读取本机草稿" else when (selected.singleOrNull()?.address?.substringAfterLast('@')?.lowercase()) {
            "qq.com" -> "查收 QQ 邮箱"
            "163.com" -> "查收 163 邮箱"
            else -> "查收邮件"
        }
        val zone = ZoneId.systemDefault()
        if (writing) {
            val allowed = captureAllowed
            if (!allowed()) return
            val account = selected.single()
            val before = accounts.draft(account)
            ensureActiveJob()
            if (!allowed()) return
            val content = if (restoring) before?.plainLetter()
                else request.compose?.takeIf { before?.raw == null || before.completedSend }
            if (before == null || content == null) {
                manage = true
                message = "没有可恢复的普通草稿，或已有草稿及发送记录。请到邮箱核对，未覆盖任何内容。"
                return
            }
            slot = before
            sender = account
            reply = content
            person = request.person
            waitingInstruction = request.instruction
            if (content.validTo && waitingInstruction.isNotEmpty()) {
                waitingInstruction = ""
                generateLetter(request.instruction)
                return
            }
            message = when {
                restoring -> "已恢复加密草稿。"
                content.validTo && content.validSubject && content.validBody -> ""
                else -> askNext(content)
            }
            return
        }
        val first = accounts.combined(selected)
        ensureActiveJob()
        val result = if (request.period == null) first else accounts.finishWindow(selected, first)
        ensureActiveJob()
        rows = request.period?.let { result.within(it, LocalDate.now(zone), zone, request.filter) }
            ?: result.matches(request.filter)
        summary = mailBrief(request.period, rows, result)
        if (request.replyText != null) message = "请点选要回复的原邮件。"
        suggested = request.replyText
    }

    var readSlots: (Long, Long) -> List<io.sunaro.app.core.hub.BusySlot>? = { _, _ -> null }

    suspend fun followupCalendar(start: Long, end: Long): List<io.sunaro.app.core.hub.BusySlot>? {
        if (!permitted() || end <= start) return null
        return try {
            withContext(Dispatchers.IO) { readSlots(start, end) }?.takeIf { permitted() }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        }
    }

    private fun handoffFeedback(text: String) {
        val receipt = handoffReceipt?.takeIf { it.kind == HandoffKind.ACCOUNT && !active }
        if (receipt != null) handoffReceipt = receipt.copy(status = text) else message = text
    }

    // Recheck credentials only for the visibly pending read/draft. A send can never be resumed here.
    fun resumeMailbox() {
        if (!captureAllowed() || busy || editing || sending) return
        val accountReceipt = handoffReceipt?.takeIf { it.kind == HandoffKind.ACCOUNT }
        val explicit = explicitConnect || accountReceipt != null
        if (!explicit && (!active || !missingAccount)) return
        val request = lookup
        val wasMissing = missingAccount
        val brief = tool == NimPlan.Brief && active
        val briefTasks = if (brief) message else null
        armedHandoff = null
        explicitConnect = false
        run {
            val writingNow = writing
            val directory = accounts.directory(retry = true)
            ensureActiveJob()
            val available = directory.accounts.filter {
                !it.paused && (if (writingNow) it.outgoing else it.incoming) == MailCheck.OK
            }
            if (available.isEmpty()) {
                if (explicit || wasMissing) {
                    missingAccount = true
                    manage = true
                    if (brief) {
                        summary = "仍未绑定可读取的邮箱，请检查授权和暂停状态。"
                        if (briefTasks != null) message = briefTasks
                    } else {
                        handoffFeedback(if (writingNow) "仍未绑定可发信的邮箱，请检查授权和暂停状态。"
                            else "仍未绑定可读取的邮箱，请检查授权和暂停状态。")
                    }
                }
                return@run
            }
            missingAccount = false
            manage = false
            message = ""
            if (brief && request != null) {
                // Keep the already generated calendar/tasks part; only fill in the mail part of the brief.
                summary = ""
                load(request, available.take(3))
                if (briefTasks != null) message = briefTasks
                if (available.size > 3 || directory.unavailable > 0) summary += "\n未覆盖所有邮箱。"
            } else if (request != null && wasMissing && (directory.unavailable == 0 && available.size <= 3 &&
                    (!writingNow || available.size == 1))) {
                load(request, available)
            } else if (request != null && wasMissing) {
                choices = available
                message = if (writingNow) "用哪个邮箱写信？" else "查看哪个邮箱？"
            } else if (explicit || wasMissing) {
                handoffFeedback(if (writingNow) "邮箱已连接，可以继续写信。" else "邮箱已连接，可以继续查信或写信。")
            }
        }
    }

    private suspend fun briefToday(tasks: String) {
        stage = "整理日历、待办和邮件"
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val end = LocalDate.now(zone).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val day = CalendarWindow("今天", now, end, zone = zone)
        message = tasks
        if (permitted()) readDay(day) else pending = day
        val directory = accounts.directory()
        ensureActiveJob()
        val query = HomeMailRequest.inbox(MailPeriod.TODAY)
        lookup = query
        val available = directory.accounts.filter { !it.paused && it.incoming == MailCheck.OK }
        if (available.isEmpty()) {
            missingAccount = true
            summary = if (directory.unavailable == 0) "还没有可读取的邮箱。" else "邮箱暂时无法读取。"
            manage = true
        } else {
            load(query, available.take(3))
            briefSummary?.let { formatter ->
                message = formatter(rows.map { it.header.subject })
            }
            if (available.size > 3 || directory.unavailable > 0) summary += "\n未覆盖所有邮箱。"
        }
    }

    private suspend fun readDay(day: CalendarWindow) {
        val slots = withContext(Dispatchers.IO) { readSlots(day.start, day.end) }
        time = DayBrief.calendar(day.start, day.zone, slots.takeIf { permitted() })
    }

    fun claimLaunch(plan: NimPlan): Boolean {
        if (appLaunch !== plan || busy) return false
        appLaunch = null
        return plan.readOnlyDuringPause() || captureAllowed()
    }

    fun pickedDocument(context: android.content.Context, uri: android.net.Uri?) {
        if (busy || editing) return
        clear()
        turn("选择文件")
        tool = NimPlan.Document
        if (uri == null || uri.scheme != "content") {
            message = "没有选择文件。"
            return
        }
        run {
            stage = "读取文件"
            try {
                val document = context.contentResolver.readMaterial(uri, "")
                try {
                    val text = document.sections.joinToString("")
                    val clipped = text.take(700).dropLastWhile(Char::isHighSurrogate)
                    message = "本机预览" + (if (document.missingTextPages.isEmpty()) "" else " · 部分页没有文字") +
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

    private suspend fun checkTime(window: CalendarWindow) {
        stage = "查看日历"
        if (!permitted()) {
            pending = window
            return
        }
        if (window.gapMinutes > 0) {
            val slots = withContext(Dispatchers.IO) { readSlots(window.start, window.end) }
            time = window.label + " · " + window.openings(slots.takeIf { permitted() }, clock())
            return
        }
        if (window.end <= clock()) {
            time = window.label + " · 这个时段已经过去了。"
            return
        }
        val busyAt = withContext(Dispatchers.IO) { calendar(window.start, window.end) }
        time = window.label + " · " + when (busyAt) {
            true -> "日历有冲突，请核对后再回复。"
            false -> "可见日历中没有忙碌安排。"
            null -> "未能读取日历，无法判断。"
        }
    }

    fun permission(granted: Boolean) {
        val window = pending ?: return
        pending = null
        val slotPlan = pendingSlot?.takeIf { it.needsPermission }
        if (slotPlan != null) {
            if (granted) {
                run { resolveSlotPlan(slotPlan.itemTitle, slotPlan.itemIndex, slotPlan.spec, slotPlan.excludedStarts) }
            } else {
                pendingSlot = slotPlan.copy(
                    needsPermission = false,
                    status = "未授予日历权限，已保存清单，未查找空档。"
                )
            }
            return
        }
        if (granted) {
            run { if (tool == NimPlan.Brief) readDay(window) else checkTime(window) }
        } else {
            time = if (tool == NimPlan.Brief) "未读取日历" else "未读取日历，仍可自行填写回复。"
        }
    }

    private fun beginCapture(command: CaptureCommand) {
        if (editing || writing || choices.isNotEmpty()) {
            ordinaryTurn()
            message = "请先处理当前的邮件草稿或账号选择。"
            return
        }
        // Keep typed note contents out of the conversation, its history and the model context.
        turn(command.label)
        pending = null
        time = ""
        tool = NimPlan.Capture
        when {
            !captureAllowed() -> message = "Nim 已暂停，恢复后再试。"
            command.unclear -> message = if (command.fromAgenda) {
                "请一次选择一种操作，比如“把没完成的事存成笔记”。"
            } else {
                "请一次选择一种操作，比如“把这封邮件存为笔记”或“提取这封邮件里的待办”。"
            }
            command.fromAgenda -> when (val result = io.sunaro.app.core.letters.AgendaSnapshot.build(
                pendingTasks(), clock(), localZone()
            )) {
                io.sunaro.app.core.letters.AgendaBuildResult.Empty ->
                    message = "当前没有未完成的待办或提醒，未创建笔记。"
                io.sunaro.app.core.letters.AgendaBuildResult.Blocked ->
                    message = "待办包含敏感信息或内容过长，无法直接存入笔记。"
                is io.sunaro.app.core.letters.AgendaBuildResult.Ready -> {
                    val snap = result.snapshot
                    capture = CaptureReview(CaptureDraft(CaptureKind.NOTE, snap.title, snap.text), agenda = snap)
                }
            }
            !command.fromMail -> {
                command.inputProblem?.let {
                    message = it
                    return
                }
                capture = CaptureReview(CaptureDraft(CaptureKind.NOTE, "随手记", command.content))
            }
            else -> {
                val row = command.index(rows.indexOf(selected), rows.size)?.let(rows::getOrNull)
                if (row == null) {
                    message = if (rows.isEmpty()) "请先查信，再告诉我要整理哪一封。"
                        else "要整理哪封邮件？可以说“把第一封存为笔记”或“提取第二封的待办”。"
                    return
                }
                fun preview() {
                    val original = body ?: return
                    val draft = CaptureDraft.fromMail(command.kind, row, original)
                    when {
                        !captureAllowed() -> message = "Nim 已暂停，未创建草稿。"
                        draft == null -> message = "这封邮件的正文不完整、过长或包含敏感信息，无法直接整理。"
                        else -> capture = CaptureReview(draft, row, original, clock(), followUpSlot = command.followUpSlot)
                    }
                }
                if (selected === row && body != null) preview() else run {
                    open(row, null)
                    preview()
                }
            }
        }
    }

    fun cancelCapture(review: CaptureReview) {
        if (capture !== review || review.writing) return
        if (busy) {
            job?.cancel()
            job = null
            stage = ""
            busy = false
        }
        capture = null
        message = if (captureAllowed()) "已取消，没有保存。" else "Nim 已暂停，未保存。"
    }

    private fun refreshAgendaReview() {
        when (val result = io.sunaro.app.core.letters.AgendaSnapshot.build(pendingTasks(), clock(), localZone())) {
            is io.sunaro.app.core.letters.AgendaBuildResult.Ready -> {
                val fresh = result.snapshot
                capture = CaptureReview(
                    CaptureDraft(CaptureKind.NOTE, fresh.title, fresh.text),
                    agenda = fresh,
                    initialError = "待办已更新，请核对最新内容后再保存。"
                )
            }
            io.sunaro.app.core.letters.AgendaBuildResult.Empty -> {
                capture = null
                message = "待办已全部完成或已清空，未保存过期笔记。"
            }
            io.sunaro.app.core.letters.AgendaBuildResult.Blocked -> {
                capture = null
                message = "待办已更新，但包含敏感信息或内容过长，未保存。"
            }
        }
    }

    fun saveCapture(
        review: CaptureReview,
        draft: CaptureDraft,
        followUp: FollowUpSlotPlan? = null,
        write: suspend (CaptureDraft) -> CaptureCommit
    ) {
        if (busy || capture !== review || draft.kind != review.initial.kind || draft.problem() != null) return
        review.error = ""
        run {
            stage = when {
                review.row != null -> "核对原信"
                review.agenda != null -> "核对待办"
                else -> "保存笔记"
            }
            if (!captureAllowed()) {
                capture = null
                if (review.row != null) body = null
                message = "Nim 已暂停，未保存。"
                return@run
            }
            if (review.agenda != null && !review.agenda.matches(pendingTasks())) {
                refreshAgendaReview()
                return@run
            }
            val source = if (!review.expired(clock())) review.checkSource(accounts) else CaptureSource.INVALID
            ensureActiveJob()
            if (capture !== review) return@run
            if (source == CaptureSource.INVALID || !captureAllowed() || review.expired(clock()) ||
                review.row != null && (selected !== review.row || body !== review.original)) {
                capture = null
                if (review.row != null) body = null
                message = if (!captureAllowed()) "Nim 已暂停，未保存。"
                    else "无法核对原信或邮箱状态，未保存。请重新查信。"
                return@run
            }
            if (source == CaptureSource.RETRY) {
                review.error = "暂时无法读取原信，修改已保留。请稍后再试。"
                return@run
            }
            stage = if (draft.checklist) "保存清单" else "保存笔记"
            review.writing = true
            val result = try { write(draft) } finally { review.writing = false }
            ensureActiveJob()
            if (capture !== review) return@run
            when (result) {
                CaptureCommit.Paused -> {
                    capture = null
                    message = "Nim 已暂停，未保存。"
                }
                CaptureCommit.StaleAgenda -> refreshAgendaReview()
                CaptureCommit.Failed -> {
                    review.error = if (draft.checklist) "清单未保存，请检查是否重复或待办已满。"
                        else "笔记未保存，请检查笔记本后重试。"
                }
                is CaptureCommit.Saved -> {
                    capture = null
                    captureReceipt = result.receipt
                    message = if (draft.checklist) "已将 ${draft.lines.size} 件事存入待办清单。" else "已存入本机笔记本。"
                    if (result.receipt == CaptureReceipt.Checklist && followUp != null) {
                        val idx = followUp.itemIndex ?: if (draft.lines.size == 1) 0 else -1
                        val title = draft.lines.getOrNull(idx)
                        if (title != null) {
                            resolveSlotPlan(title, idx, followUp.spec, emptySet())
                        }
                    }
                }
            }
        }
    }

    private suspend fun resolveSlotPlan(
        itemTitle: String,
        itemIndex: Int,
        spec: io.sunaro.app.core.letters.SlotSpec,
        excluded: Set<Long>
    ) {
        if (!captureAllowed()) return
        stage = "查找日历空档"
        val now = clock()
        val zone = localZone()
        val query = spec.resolve(now, zone)
        if (query == null) {
            pendingSlot = PendingSlotPlan(
                itemTitle, itemIndex, spec, null, excludedStarts = excluded,
                status = "这个目标时段已过期或不够明确，可换一个时间，或取消后续。",
                zone = zone
            )
            return
        }
        if (!permitted()) {
            pendingSlot = PendingSlotPlan(
                itemTitle, itemIndex, spec, query, excludedStarts = excluded,
                needsPermission = true,
                status = "需要读取日历忙闲权限，才能查找 ${query.label} 的空档。",
                zone = zone
            )
            pending = CalendarWindow(query.label, query.start, query.end, query.durationMinutes, zone)
            return
        }
        val busySlots = followupCalendar(query.start, query.end)
        ensureActiveJob()
        if (!captureAllowed()) {
            pendingSlot = null
            message = "Nim 已暂停，已取消后续空档查找。"
            return
        }
        if (busySlots == null) {
            pendingSlot = PendingSlotPlan(
                itemTitle, itemIndex, spec, query, excludedStarts = excluded,
                status = "暂时无法读取日历忙闲，可重试或取消后续。",
                zone = zone
            )
            return
        }
        val chosen = io.sunaro.app.core.letters.NimFollowups.firstSlot(
            now, query, busySlots, excludeStarts = excluded
        )
        pendingSlot = PendingSlotPlan(
            itemTitle, itemIndex, spec, query,
            slot = chosen,
            excludedStarts = excluded,
            status = if (chosen == null) "${query.label}内没有连续 ${query.durationLabel()} 的空档，可以换时间或取消后续。" else "",
            zone = zone
        )
    }

    fun nextSlotForPlan() {
        val plan = pendingSlot ?: return
        if (busy) return
        val nextExcluded = plan.slot?.startAt?.let { plan.excludedStarts + it } ?: plan.excludedStarts
        run { resolveSlotPlan(plan.itemTitle, plan.itemIndex, plan.spec, nextExcluded) }
    }

    fun changeSlotWindow(spec: io.sunaro.app.core.letters.SlotSpec) {
        val plan = pendingSlot ?: return
        if (busy) return
        run { resolveSlotPlan(plan.itemTitle, plan.itemIndex, spec, emptySet()) }
    }

    fun cancelSlotPlan() {
        if (busy || pendingSlot == null) return
        pendingSlot = null
        message = "已取消后续空档安排，待办清单已保留。"
    }

    fun openSlotCalendarDraft(launch: (PhoneAction.Draft) -> Boolean) {
        val plan = pendingSlot ?: return
        val slot = plan.slot ?: return
        val step = plan.calendarStep() ?: return
        if (busy || !captureAllowed()) return
        run {
            stage = "核对日历冲突"
            val busyNow = followupCalendar(slot.startAt, slot.endAt)
            ensureActiveJob()
            if (pendingSlot !== plan) return@run
            if (!captureAllowed()) {
                pendingSlot = null
                message = "Nim 已暂停，未打开日历。"
                return@run
            }
            if (localZone() != plan.zone ||
                !io.sunaro.app.core.letters.NimFollowups.slotStillFree(clock(), slot, busyNow)
            ) {
                val reason = if (busyNow != null && io.sunaro.app.core.hub.CalendarRead.busy(busyNow, slot.startAt, slot.endAt)) {
                    "这段时间已有安排，未打开日历。"
                } else {
                    "现在无法核实这个空档，未打开日历。"
                }
                pendingSlot = plan.copy(conflict = true, status = reason)
                return@run
            }
            val draft = PhoneAction.Draft(step, "日历", step.text)
            armExternalHandoff(draft)
            if (launch(draft)) {
                pendingSlot = plan.copy(handedOff = true, status = draft.result)
            } else {
                disarmHandoff()
                pendingSlot = plan.copy(status = "未能打开日历，请确认已安装日历应用。")
            }
        }
    }

    fun openCapturedNote(receipt: CaptureReceipt.Note, select: suspend (String) -> Boolean, open: () -> Unit) {
        if (busy || captureReceipt !== receipt) return
        run {
            stage = "打开笔记"
            val found = select(receipt.id)
            ensureActiveJob()
            if (captureReceipt !== receipt) return@run
            if (found) open() else message = "笔记已保存，但暂时打不开。请在笔记本里查看。"
        }
    }

    private fun prepareMeeting(row: AccountHeader, command: MeetingCommand) {
        if (!captureAllowed()) return
        val originalBody = body?.takeIf { !it.expired && it.check == MailCheck.OK && !it.firstPartOnly }
        val original = originalBody?.text
        val now = clock()
        val zone = localZone()
        val change = if (row == selected && original != null && !row.account.paused && row.header.key.belongsTo(row.account)) {
            MeetingChangeParser.parse(row.header, original, now, zone)
        } else null
        if (change != null && originalBody != null) {
            val match = MeetingChangeParser.match(change, pendingTasks())
            val lead = if (change.kind == MeetingChangeKind.RESCHEDULE) {
                command.lead ?: (match as? MeetingMatch.Unique)?.inferredLeadMinutes ?: 15
            } else null
            val newDue = if (change.kind == MeetingChangeKind.RESCHEDULE && change.newStart != null && lead != null) {
                change.newStart - lead * 60_000L
            } else null
            if (newDue != null && newDue <= now) {
                message = "新会议的提前提醒时间已过，请缩短提前量或手动核对。"
                return
            }
            tool = NimPlan.Meeting
            meeting = null
            meetingGuard = null
            meetingChange = PendingMeetingChange(
                row = row,
                original = originalBody,
                openedAt = now,
                zone = zone,
                change = change,
                match = match,
                selectedTask = (match as? MeetingMatch.Unique)?.task,
                leadMinutes = lead,
                newDue = newDue
            )
            message = ""
            return
        }
        if (command.mode != MeetingCommandMode.ADD) {
            message = "这封邮件里没有明确的会议改期或取消信息，请核对原信。"
            return
        }
        val step = if (row == selected && original != null && !row.account.paused && row.header.key.belongsTo(row.account))
            MailMeetings().preview(row.header, original, now, zone) else null
        val start = step?.start
        if (step == null || start == null || !step.valid()) {
            message = "没能从原信确定唯一的会议时间。可以直接告诉我，比如“添加日程 明天下午三点项目会”。"
            return
        }
        val lead = command.lead
        val due = start - (lead ?: 0) * 60_000L
        if (due <= now) {
            message = "提前提醒的时间已过。可以缩短提前量，或只说“加入日历”。"
            return
        }
        fun date(at: Long) = java.time.Instant.ofEpochMilli(at).atZone(zone)
            .format(java.time.format.DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm"))
        val detail = date(start) + " · " + step.text
        tool = NimPlan.Meeting
        meetingGuard = MeetingGuard(row.account.id, row.account.version, row.header.key,
            step.mailVersion, row.account.paused, now, zone, lead)
        meeting = PhoneAction.Draft(step, "日历", detail)
        message = detail + "，预计一小时。" + if (lead == null) "" else
            "\n提前 ${lead} 分钟，${date(due)} 提醒。请在日历里保存，回来后确认提醒。"
    }

    fun chooseMeetingCandidate(task: io.sunaro.app.core.letters.AgentTaskState) {
        val current = meetingChange ?: return
        if (!captureAllowed() || busy || current.applied) return
        val match = current.match as? MeetingMatch.Ambiguous ?: return
        if (task !in match.candidates) return
        val lead = if (current.change.kind == MeetingChangeKind.RESCHEDULE) {
            current.change.oldStart?.let { old ->
                ((old - task.scheduled) / 60_000L).toInt().takeIf { it in 1..1440 }
            } ?: current.leadMinutes ?: 15
        } else null
        val newDue = if (current.change.kind == MeetingChangeKind.RESCHEDULE && current.change.newStart != null && lead != null) {
            current.change.newStart - lead * 60_000L
        } else null
        meetingChange = current.copy(
            selectedTask = task,
            leadMinutes = lead,
            newDue = newDue,
            status = ""
        )
    }

    fun dismissMeetingChange() {
        if (busy || meetingChange == null) return
        meetingChange = null
        message = "已忽略本次会议变更，原提醒未修改。"
    }

    private fun withVerifiedChange(expected: PendingMeetingChange, action: suspend () -> Unit) {
        if (busy || meetingChange !== expected || expected.applied) return
        val allowed = captureAllowed
        run {
            stage = "核对原信"
            val now = clock()
            if (!allowed() || expected.expired(now) || localZone() != expected.zone) {
                meetingChange = null
                body = null
                message = if (!allowed()) "Nim 已暂停，未执行操作。" else "会议变更核对已过期，未执行操作。"
                return@run
            }
            val directory = accounts.directory(retry = true)
            ensureActiveJob()
            if (meetingChange !== expected) return@run
            if (!allowed() || directory.accounts.none { it == expected.row.account }) {
                meetingChange = null
                body = null
                message = if (!allowed()) "Nim 已暂停，未执行操作。" else "原信或邮箱状态已变化，未执行操作。"
                return@run
            }
            val fresh = accounts.body(expected.row.account, expected.row.header)
            ensureActiveJob()
            if (meetingChange !== expected) return@run
            if (fresh == null || fresh.check == MailCheck.NETWORK || fresh.check == MailCheck.TLS) {
                meetingChange = expected.copy(status = "暂时无法核对原信，请稍后重试。")
                return@run
            }
            val current = accounts.directory().accounts.any { it == expected.row.account }
            ensureActiveJob()
            if (meetingChange !== expected) return@run
            if (!current || fresh.expired || fresh.check != MailCheck.OK || fresh.firstPartOnly ||
                fresh.text != expected.original.text || !allowed() || expected.expired(clock()) || localZone() != expected.zone) {
                meetingChange = null
                body = null
                message = if (!allowed()) "Nim 已暂停，未执行操作。" else "原信或邮箱状态已变化，未执行操作。"
                return@run
            }
            action()
        }
    }

    fun openChangedCalendar(expected: PendingMeetingChange, launch: (PhoneAction.Draft) -> Boolean) {
        val change = expected.change
        val start = change.newStart ?: return
        if (change.kind != MeetingChangeKind.RESCHEDULE) return
        withVerifiedChange(expected) {
            val step = io.sunaro.app.core.letters.AppStep(io.sunaro.app.core.letters.NimTool.CALENDAR, "", change.title, start)
            if (start <= clock() || !step.valid()) {
                meetingChange = expected.copy(status = "新时间已失效，请重新核对原信。")
                return@withVerifiedChange
            }
            val draft = PhoneAction.Draft(step, "日历", step.text)
            armExternalHandoff(draft)
            if (!launch(draft)) {
                disarmHandoff()
                meetingChange = expected.copy(status = "未能打开日历，请检查日历应用。")
            }
        }
    }

    fun applyMeetingChange(expected: PendingMeetingChange, commit: suspend (PendingMeetingChange) -> Boolean) {
        if (expected.selectedTask == null) return
        withVerifiedChange(expected) {
            stage = "更新提醒"
            val ok = commit(expected)
            ensureActiveJob()
            if (meetingChange !== expected) return@withVerifiedChange
            meetingChange = if (ok) {
                expected.copy(
                    applied = true,
                    status = if (expected.change.kind == MeetingChangeKind.CANCEL) {
                        "已取消原提醒，请同时在系统日历中删除原日程。"
                    } else {
                        "已按新时间更新原提醒（未重复创建）。"
                    }
                )
            } else {
                expected.copy(status = "原提醒状态已变化，未更新。请重新查看待办。")
            }
        }
    }

    /** Recheck the calendar handoff against the current account, pause state and source version. */
    suspend fun verifyMeeting(action: PhoneAction.Draft): Boolean {
        if (!captureAllowed() || busy || meeting !== action) return false
        val now = clock()
        val start = action.step.start
        if (start == null || start <= now) {
            meeting = null
            meetingGuard = null
            message = "会议时间已过，请重新安排。"
            return false
        }
        val guard = meetingGuard
        val row = selected
        val original = body
        val directory = try {
            accounts.directory(retry = true)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            if (meeting === action) {
                meeting = null
                meetingGuard = null
                message = "暂时无法核对原信，请稍后重试。"
            }
            return false
        }
        // The user may have moved to another request while the vault was being re-read.
        if (!captureAllowed() || meeting !== action || meetingGuard !== guard || selected !== row || body !== original) return false
        val account = guard?.let { g -> directory.accounts.firstOrNull { it.id == g.accountId } }
        val checked = clock()
        val valid = guard != null && checked - guard.previewedAt in 0 until 900_000L &&
            localZone() == guard.zone && start - (guard.leadMinutes ?: 0) * 60_000L > checked &&
            account != null && row != null && row.header.key == guard.headerKey &&
            original != null && !original.expired && original.check == MailCheck.OK && !original.firstPartOnly &&
            !guard.paused && !account.paused && account.incoming == MailCheck.OK &&
            account.version == guard.version && guard.headerKey.belongsTo(account) &&
            action.step.mailVersion != null && action.step.mailVersion == guard.mailVersion && action.step.valid() &&
            original.text?.let { MailMeetings().preview(row.header, it, checked, guard.zone) } == action.step
        if (!valid) {
            meeting = null
            meetingGuard = null
            body = null
            message = "原信或邮箱状态已变化，请重新读取原信后再加入日历。"
            return false
        }
        return true
    }

    fun consumeMeeting(action: PhoneAction.Draft) {
        if (meeting === action) {
            meeting = null
            meetingGuard = null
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
        question = "邮件列表"
    }

    fun choose(row: AccountHeader) = run {
        if (editing || row !in rows) return@run
        turn("查看第" + (rows.indexOf(row) + 1) + "封")
        tool = null
        time = ""
        pending = null
        open(row, suggested)
    }

    private suspend fun open(row: AccountHeader, content: String?) {
        stage = "读取原信"
        suggested = null
        selected = row
        body = null
        reply = null
        message = ""
        val result = accounts.body(row.account, row.header)
        ensureActiveJob()
        if (result == null || result.expired || result.check != MailCheck.OK) {
            message = if (result?.expired == true) "这封邮件已变化，请重新查信。"
                else "未能读取原信。仅支持可安全读取的纯文本正文，可在邮箱应用中查看其他格式。"
            return
        }
        body = result
        result.text?.let { recentBodies = (recentBodies + it).takeLast(4) }
        if (content != null) prepare(content)
    }

    fun prepare(text: String, literal: Boolean = false) {
        if (!captureAllowed()) return
        val row = selected ?: return
        val origin = row.replyOrigin(body)
        if (origin == null) {
            message = "无法可靠确认回信地址或发信权限，未创建回复。"
            return
        }
        val written = if (literal) text else ReplyWriter.draft(text, brief = brief)
        if (written == null || !MailDraft("", "", written).validBody) {
            message = "没把握如何拟稿，可以说“委婉拒绝”或“告诉他……”"
            return
        }
        val subject = row.header.subject
        reply = MailDraft(origin.replyTo, clipText(
            if (subject.startsWith("Re:", true)) subject else "Re: $subject",
            MailDraft.SUBJECT_LIMIT), written)
        message = ""
    }

    fun save(expected: MailDraft? = reply) {
        val allowed = captureAllowed
        val account = sender ?: return
        val mail = reply ?: return
        if (!allowed() || expected !== mail || manage) return
        val before = slot ?: return
        run {
            stage = "保存本机草稿"
            val saved = accounts.saveLetter(account, before, mail, allowed)
            ensureActiveJob()
            if (!allowed() || reply !== mail) return@run
            if (saved == null) {
                manage = true
                message = "未能保存，请核对账号和已有草稿。"
            } else {
                slot = saved
                message = "已加密保存到本机。下次可说“继续写邮件”。"
            }
        }
    }

    fun confirmVisible(mail: MailDraft, account: MailAccount) {
        if (!canConfirmInChat || mail !== reply || account != (sender ?: selected?.account)) return
        send()
    }

    fun confirmDialog(mail: MailDraft, account: MailAccount, complete: Boolean) {
        if (!complete || mail !== reply || account != (sender ?: selected?.account) || manage) return
        send()
    }

    private fun send() {
        val allowed = captureAllowed
        if (!allowed()) {
            ordinaryTurn()
            return
        }
        val row = selected
        val origin = row?.replyOrigin(body)
        val account = sender
        val before = slot
        val mail = reply ?: return
        if (busy || replacing || dateChoice != null || pending != null || mail.multiple || mail.attachment != null || !mail.validTo || !mail.validBody || !mail.validSubject || mail.body.isBlank()) return
        reviewed = null
        blocked = true
        sending = true
        message = "正在核对并发送…"
        run {
            val result = when {
                account != null && before != null -> {
                    val saved = accounts.saveLetter(account, before, mail, allowed)
                    ensureActiveJob()
                    saved?.let {
                        slot = it
                        accounts.sendConfirmed(account, it, allowed)
                    }
                }
                row != null && origin != null -> accounts.submitReply(row, origin, mail, allowed)
                else -> null
            }
            ensureActiveJob()
            if (result != null) reply = null
            message = when (result) {
                Delivery.ACCEPTED, Delivery.CHECKED_SENT -> "发信服务已接受，尚未确认对方收到。"
                Delivery.UNKNOWN -> "发送结果未知，请先核对已发送邮件，勿重复发送。"
                null -> if (!allowed()) "Nim 已暂停，未发送。" else "原信或账号已变化，或已有草稿。未发送，请检查邮箱与草稿。"
                else -> "发信未成功，请检查账号与草稿。"
            }
            manage = result != Delivery.ACCEPTED && (result != null || allowed())
        }
    }
}

internal val LocalMailConversation = staticCompositionLocalOf<ConnectorChat?> { null }

@Composable
internal fun rememberConnectorChat(accounts: MailAccounts): ConnectorChat {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val chat = remember(accounts, context) {
        val port = AndroidContextPort(context)
        val styles = context.getSharedPreferences("nim_reply_style", android.content.Context.MODE_PRIVATE)
        ConnectorChat(accounts, scope, { port.calendarPermission }, port::busyDuring).apply {
            readSlots = port::calendarSlots
            useStyle(styles.getBoolean("brief", false)) { value -> styles.edit { putBoolean("brief", value) } }
        }
    }
    return chat
}

internal class InlineTurn(val key: String, val at: Long, val content: @Composable () -> Unit)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun connectorItems(chat: ConnectorChat, service: io.sunaro.app.core.letters.LetterBox,
    calendar: CalendarHandoff, shape: Int, agenda: () -> Unit, pickPhoto: () -> Unit,
    manage: () -> Unit, openNote: (CaptureReceipt.Note) -> Unit): List<InlineTurn> {
    var calendarRequest by remember { mutableStateOf<CalendarWindow?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (calendarRequest != null && calendarRequest === chat.pending) chat.permission(granted)
        calendarRequest = null
    }
    val request = chat.pending
    LaunchedEffect(request, chat.busy) {
        if (request != null && !chat.busy && calendarRequest == null) {
            calendarRequest = request
            try { permission.launch(Manifest.permission.READ_CALENDAR) }
            catch (_: RuntimeException) { calendarRequest = null; chat.permission(false) }
        }
    }
    if (!chat.active) {
        val receipt = chat.handoffReceipt ?: return emptyList()
        val items = mutableListOf(InlineTurn("handoff", receipt.at) { HandoffReceipt(receipt, shape) })
        if (chat.manage) items += InlineTurn("manage", saturatedPlusOne(receipt.at)) {
            TextButton(manage) { Text(manageLabel(chat)) }
        }
        return items
    }
    val row = chat.selected
    val draft = chat.reply
    val origin = row?.replyOrigin(chat.body)?.takeIf { chat.captureAllowed() }
    val items = mutableListOf<InlineTurn>()
    fun item(key: String, at: Long = chat.at, content: @Composable () -> Unit) {
        items.add(InlineTurn(key, at, content))
    }
    chat.handoffReceipt?.let { receipt ->
        item("handoff", receipt.at) { HandoffReceipt(receipt, shape) }
    }
    chat.history.forEach { turn ->
        item("history-" + turn.at, turn.at) {
            NimBubble(turn.ask, true, shape)
            val brief = turn.brief
            if (brief != null) BriefHistoryCard(brief, shape)
            else if (turn.answer.isNotEmpty()) NimBubble(turn.answer, false, shape)
        }
    }
    if (chat.question != "有新邮件" || chat.summary.isEmpty()) item("question") {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            AnimatedContent(if (chat.manage && draft == null) clipText(chat.question, 64) else chat.question, transitionSpec = {
                (slideInHorizontally(spring(.72f, 400f)) { it / 4 } + fadeIn()) togetherWith
                    (slideOutVertically(spring(stiffness = 600f)) { -it / 2 } + fadeOut())
            }, label = "question") { NimBubble(it, it != "有新邮件", shape) }
            if (draft == null || chat.busy || chat.incomplete) NimStatus(chat, shape)
            chat.meeting?.let { MeetingLink(chat, it, service, calendar) }
            chat.meetingChange?.let { change ->
                MeetingChangeCard(chat, change, service, shape)
            }
            val receipt = chat.captureReceipt
            if (chat.tool == NimPlan.Agenda || receipt == CaptureReceipt.Checklist)
                OutlinedButton(agenda) { Text("处理待办") }
            if (receipt is CaptureReceipt.Note)
                OutlinedButton({ openNote(receipt) }, enabled = !chat.busy) { Text("查看笔记") }
            chat.pendingSlot?.let { plan ->
                SlotPlanCard(chat, plan, shape)
            }
            if (chat.tool == NimPlan.Photo) Button(pickPhoto) { Text("从系统相册选择") }
            chat.photo?.let { uri ->
                var failed by remember(uri) { mutableStateOf(false) }
                val context = LocalContext.current
                val image = remember(uri) { ImageRequest.Builder(context).data(uri)
                    .diskCachePolicy(CachePolicy.DISABLED).memoryCachePolicy(CachePolicy.DISABLED).build() }
                if (failed) Text("无法读取所选照片，请重新选择。")
                else AsyncImage(image, "所选照片", Modifier.fillMaxWidth().heightIn(max = 360.dp),
                    onError = { failed = true })
            }
        }
    }
    chat.choices.forEachIndexed { index, account ->
        item("account-" + account.id) { TextButton({ chat.select(listOf(account)) }) { Text("第" + (index + 1) + "个 · " + account.address) } }
    }
    if (!chat.writing && chat.choices.size in 2..3) item("combine") {
        TextButton({ chat.select(chat.choices) }) { Text("合并查看") }
    }
    chat.pending?.let { window ->
        item("grant") {
            Text("正在请求读取" + window.label + "的日历忙闲")
        }
    }
    if (chat.time.isNotEmpty() && draft == null && chat.tool != NimPlan.Brief) item("time") { NimBubble("日历 · " + chat.time, false, shape) }
    if (chat.manage) item("manage") {
        TextButton(manage) { Text(manageLabel(chat)) }
    }
    if (chat.captureAllowed() && chat.replacing) item("replace") {
        Text("另写一封将放弃未保存的原稿，收件人和发送确认都将重置。")
        Row {
            TextButton({ chat.switchDraft(false) }) { Text("保留原稿") }
            Button({ chat.switchDraft(true) }) { Text("另写一封") }
        }
    }
    if (draft != null && !chat.incomplete) item("draft") { DraftCard(chat, draft, shape) }
    if ((chat.tool == NimPlan.Meeting || chat.tool == NimPlan.Capture) && draft == null && row != null && chat.body != null) {
        item("meeting-original") {
            var expanded by remember(row) { mutableStateOf(false) }
            TextButton({ expanded = !expanded }, Modifier.padding(start = 44.dp)) {
                Text(if (expanded) "收起原信" else "核对原信")
            }
            if (expanded) OriginalLetter(row, chat.body, showTitle = true)
        }
    } else if (chat.summary.isNotEmpty() && draft == null) {
        if (chat.tool != NimPlan.Brief) item("summary") { NimBubble(if (chat.question == "有新邮件") "有新邮件 · " + chat.summary else chat.summary, false, shape) }
        val multiple = chat.rows.any { it.account.id != chat.rows.first().account.id }
        var expanded by remember(chat.rows) { mutableStateOf(false) }
        // Never change the numbers used by follow-up requests, even when a row is collapsed.
        val visible = when {
            row != null -> listOf(chat.rows.indexOf(row)).filter { it >= 0 }
            expanded -> chat.rows.indices.toList()
            else -> chat.rows.indices.take(3)
        }
        visible.forEachIndexed { position, index ->
            val entry = chat.rows[index]
            item("mail-$index") {
                MailListItem(entry, index, multiple, !chat.busy, position == 0, position == visible.lastIndex) {
                    if (entry === row) chat.listMail() else chat.choose(entry)
                }
                if (entry === row) {
                    OriginalLetter(entry, chat.body, showTitle = false)
                    if (!chat.busy && chat.body == null) {
                        TextButton({ chat.choose(entry) }) { Text("重新读取") }
                    }
                    if (origin != null && !chat.busy) {
                        ReplySuggestions(chat)
                    }
                    FlowRow {
                        if (origin != null && !chat.busy) {
                            TextButton({ chat.prepare("") }) { Text("拟一封回复") }
                        }
                        if (!chat.busy && chat.body != null && chat.captureAllowed()) {
                            TextButton({ chat.accept("把这封邮件存为笔记", null) }) { Text("存笔记") }
                            TextButton({ chat.accept("提取这封邮件的待办", null) }) { Text("提取待办") }
                        }
                        TextButton(chat::listMail, enabled = !chat.busy) { Text("收起原信") }
                    }
                }
            }
        }
        if (chat.rows.size > 3 && row == null) item("mail-expand") {
            TextButton({ expanded = !expanded }, Modifier.padding(start = 40.dp)) {
                Text(if (expanded) "收起列表" else "查看其余 ${chat.rows.size - 3} 封")
            }
        }
    }
    return items
}

private fun manageLabel(chat: ConnectorChat): String =
    if (chat.summary.startsWith("还没有") || chat.message.startsWith("还没有") ||
        chat.message.contains("未绑定") || chat.handoffReceipt?.status?.contains("未绑定") == true) "连接邮箱"
    else "邮箱与草稿"

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MeetingChangeCard(
    chat: ConnectorChat,
    pending: PendingMeetingChange,
    service: io.sunaro.app.core.letters.LetterBox,
    shape: Int
) {
    val context = LocalContext.current
    val lifecycle = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    fun openCalendar() = chat.openChangedCalendar(pending) { draft ->
        if (lifecycle.currentState != androidx.lifecycle.Lifecycle.State.RESUMED || !chat.captureAllowed() || service.state.value.paused) false
        else try {
            context.startActivity(draft.intent())
            true
        } catch (_: RuntimeException) { false }
    }
    val fmt = remember(pending.zone) {
        java.time.format.DateTimeFormatter.ofPattern("yyyy年M月d日 HH:mm")
    }
    fun formatTime(at: Long) = java.time.Instant.ofEpochMilli(at).atZone(pending.zone).format(fmt)
    val change = pending.change
    val isReschedule = change.kind == MeetingChangeKind.RESCHEDULE
    val text = buildString {
        append(if (isReschedule) "会议改期 · ${change.title}" else "会议取消 · ${change.title}")
        pending.selectedTask?.let { task ->
            val oldAt = task.scheduled.takeIf { it > 0L } ?: task.due
            if (oldAt > 0L) append("\n原提醒：${formatTime(oldAt)}")
        }
        change.oldStart?.let { append("\n原会议：${formatTime(it)}") }
        change.newStart?.let { append("\n新会议：${formatTime(it)}") }
        if (isReschedule && pending.newDue != null) {
            append("\n新提醒：${formatTime(pending.newDue)}（提前 ${pending.leadMinutes ?: 15} 分钟）")
        }
        when {
            pending.status.isNotEmpty() -> append("\n${pending.status}")
            pending.match is MeetingMatch.None -> append("\n未找到匹配的已有本机提醒。")
            pending.match is MeetingMatch.Ambiguous && pending.selectedTask == null ->
                append("\n找到 ${pending.match.candidates.size} 条同名提醒，请先选择要${if (isReschedule) "更新" else "取消"}哪一条：")
        }
    }
    NimBubble(text, false, shape)
    if (!chat.captureAllowed()) return
    val match = pending.match
    if (match is MeetingMatch.Ambiguous && pending.selectedTask == null && !pending.applied) {
        Column(
            Modifier.fillMaxWidth().padding(start = 44.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            match.candidates.forEach { candidate ->
                val whenAt = candidate.scheduled.takeIf { it > 0L } ?: candidate.due
                val label = if (whenAt > 0L) "${formatTime(whenAt)} · ${candidate.goal}" else candidate.goal
                OutlinedButton(
                    onClick = { chat.chooseMeetingCandidate(candidate) },
                    enabled = !chat.busy
                ) { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            TextButton({ chat.dismissMeetingChange() }, enabled = !chat.busy) { Text("忽略变更") }
        }
        return
    }
    FlowRow(
        Modifier.fillMaxWidth().padding(start = 44.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val selected = pending.selectedTask
        if (selected != null && !pending.applied) {
            Button(
                onClick = {
                    chat.applyMeetingChange(pending) { approved ->
                        val target = approved.selectedTask ?: return@applyMeetingChange false
                        if (isReschedule) {
                            val due = approved.newDue ?: return@applyMeetingChange false
                            service.tasks.rescheduleMeetingReminder(target, due)
                        } else {
                            service.tasks.cancelMeetingReminder(target)
                        }
                    }
                },
                enabled = !chat.busy
            ) {
                Text(if (isReschedule) "确认更新原提醒" else "确认取消原提醒")
            }
            if (isReschedule && change.newStart != null) {
                OutlinedButton(
                    onClick = ::openCalendar,
                    enabled = !chat.busy
                ) { Text("核对新日历草稿") }
            }
            TextButton({ chat.dismissMeetingChange() }, enabled = !chat.busy) {
                Text(if (isReschedule) "保留原提醒" else "忽略变更")
            }
        } else if (match is MeetingMatch.None && !pending.applied) {
            if (isReschedule && change.newStart != null) {
                OutlinedButton(
                    onClick = ::openCalendar,
                    enabled = !chat.busy
                ) { Text("在日历中核对新时间") }
            }
            TextButton({ chat.dismissMeetingChange() }, enabled = !chat.busy) { Text("关闭") }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SlotPlanCard(chat: ConnectorChat, plan: PendingSlotPlan, shape: Int) {
    val context = LocalContext.current
    val body = buildString {
        append("后续空档 · 第 ${plan.itemIndex + 1} 项「${plan.itemTitle}」")
        plan.query?.let { append("\n目标时段：${it.label} · ${it.durationLabel()}") }
        val slot = plan.slot
        if (slot != null && !plan.conflict && plan.query != null) {
            val endText = io.sunaro.app.core.letters.NimFollowups.time(slot.endAt, plan.zone).substringAfterLast(' ')
            append("\n建议时间：${io.sunaro.app.core.letters.NimFollowups.time(slot.startAt, plan.zone)}–$endText")
        }
        if (plan.status.isNotEmpty()) append("\n${plan.status}")
    }
    NimBubble(body, false, shape)
    FlowRow(
        Modifier.fillMaxWidth().padding(start = 44.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (plan.conflict) {
            OutlinedButton({ chat.nextSlotForPlan() }, enabled = !chat.busy) { Text("重新找空档") }
        } else if (plan.slot != null && !plan.handedOff && plan.calendarStep() != null) {
            OutlinedButton({
                chat.openSlotCalendarDraft { draft ->
                    try {
                        context.startActivity(draft.intent())
                        true
                    } catch (_: RuntimeException) {
                        false
                    }
                }
            }, enabled = !chat.busy) { Text("核对日历草稿") }
            TextButton({ chat.nextSlotForPlan() }, enabled = !chat.busy) { Text("换时间") }
        }
        if (!plan.handedOff) {
            TextButton({ chat.cancelSlotPlan() }, enabled = !chat.busy) { Text("取消后续") }
        }
    }
}

@Composable
private fun BriefHistoryCard(brief: BriefSnapshot, shape: Int) {
    NimBubble("今日简报\n" + brief.text(), false, shape)
}

@Composable
private fun HandoffReceipt(receipt: HandoffEnvelope, shape: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        NimBubble("交接回执\n" + receipt.text(), false, shape)
        if (receipt.kind == HandoffKind.EXTERNAL) {
            Text("仅交接，结果请在对应应用中确认", Modifier.padding(start = 44.dp, end = 8.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun MailListItem(entry: AccountHeader, index: Int, multiple: Boolean, enabled: Boolean, first: Boolean, last: Boolean, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val stamp = remember(entry) {
        entry.sentAt?.let { java.time.Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())
            .format(java.time.format.DateTimeFormatter.ofPattern("M/d HH:mm")) }.orEmpty()
    }
    val top = if (first) 18.dp else 9.dp
    val bottom = if (last) 18.dp else 9.dp
    val indent = if (androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width >=
        with(androidx.compose.ui.platform.LocalDensity.current) { 360.dp.roundToPx() }) 44.dp else 4.dp
    Row(Modifier.fillMaxWidth().padding(start = indent).clip(RoundedCornerShape(top, top, bottom, bottom))
        .background(colors.surface.copy(alpha = .94f))
        .clickable(enabled = enabled, onClickLabel = "查看原信", onClick = open)
        .padding(horizontal = 12.dp, vertical = 9.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.background(colors.primaryContainer, RoundedCornerShape(10.dp)).size(28.dp),
            contentAlignment = Alignment.Center) {
            Text((index + 1).toString(), style = MaterialTheme.typography.titleSmall, color = colors.onPrimaryContainer)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(entry.header.from, Modifier.weight(1f).padding(end = 8.dp), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
                Text(stamp, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            Text(entry.header.subject.ifBlank { "无主题" }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall)
            if (multiple) Text(entry.account.address, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun OriginalLetter(row: AccountHeader, body: MailBody?, showTitle: Boolean = true) {
    Surface(shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth()) {
        SelectionContainer {
            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (showTitle || row.header.subject.length > 16) Text(row.header.subject.ifBlank { "无主题" }, style = MaterialTheme.typography.titleLarge)
                Text(row.header.from + "\n" + row.header.date + "\n收件箱 · " + row.account.address,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (body != null) {
                    HorizontalDivider()
                    Text(body.text?.takeIf { it.isNotBlank() } ?: "没有可显示的正文。", style = MaterialTheme.typography.bodyLarge)
                    if (body.firstPartOnly) Text("仅显示首段 MIME 正文，未读取其他部分。", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}
