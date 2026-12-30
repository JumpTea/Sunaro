// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import io.sunaro.app.R
import io.sunaro.app.core.mail.*
import io.sunaro.app.core.brain.AgentIntent
import io.sunaro.app.core.brain.AgentTool
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.*

/** A short-lived active handoff marker. Only non-sensitive labels reach the envelope. */
internal const val HANDOFF_TTL_MS = 2 * 60_000L

internal fun clipText(text: String, limit: Int): String {
    if (limit <= 0) return ""
    if (text.length <= limit) return text
    return text.take(limit).dropLastWhile(Char::isHighSurrogate)
}

internal fun saturatedPlusOne(value: Long): Long = if (value == Long.MAX_VALUE) value else value + 1

private fun handoffWithinTtl(at: Long, now: Long): Boolean {
    if (now < at) return false
    val elapsed = now - at
    // A negative difference means the true elapsed time overflowed Long; treat it as expired.
    return elapsed >= 0L && elapsed <= HANDOFF_TTL_MS
}

/** Transient local turns. Mail, drafts and calendar results never enter model history. */
internal class ConnectorChat(
    accounts: MailAccounts, scope: CoroutineScope,
    permitted: () -> Boolean, calendar: (Long, Long) -> Boolean?
) : ConnectorCalendar(accounts, scope, permitted, calendar) {
    data class Turn(val ask: String, val answer: String, val at: Long, val brief: BriefSnapshot? = null,
        val followup: Boolean = false, val capability: io.sunaro.app.core.connectors.Capability? = null)

    /** Arm before leaving for a system app. It carries no body, draft, number, place or credential. */
    fun armHandoff(kind: HandoffKind, action: String, status: String, now: Long = clock()) {
        armedHandoff = HandoffEnvelope(kind, action, status, now)
    }

    fun armExternalHandoff(action: PhoneAction, now: Long = clock()) {
        armExternal(action, now)
    }

    fun armAccountHandoff(now: Long = clock()) {
        armHandoff(HandoffKind.ACCOUNT, uiString(R.string.ui_connector_chat_mail_account), uiString(R.string.ui_connector_chat_connecting_managing_mail), now)
    }

    fun armDocumentHandoff(now: Long = clock()) {
        armHandoff(HandoffKind.DOCUMENT, uiString(R.string.ui_connected_apps_files), uiString(R.string.ui_connector_chat_choosing_file), now)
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
        if (handoffWithinTtl(receipt.at, now)) return receipt
        dismissReceipt(receipt)
        return null
    }

    /** Release queued notices when the receipt expires, even if Nim stays in the foreground. */
    suspend fun expireReceipt(receipt: HandoffEnvelope) {
        val now = clock()
        if (handoffWithinTtl(receipt.at, now)) delay(HANDOFF_TTL_MS - (now - receipt.at) + 1)
        dismissReceipt(receipt)
    }

    private fun dismissReceipt(receipt: HandoffEnvelope) {
        if (handoffReceipt !== receipt) return
        handoffReceipt = null
        if (receipt.kind == HandoffKind.ACCOUNT) explicitConnect = false
    }

    fun prepare(text: String, literal: Boolean = false) = prepareReply(text, literal)

    fun saveCapture(
        review: CaptureReview, draft: CaptureDraft, followUp: FollowUpSlotPlan? = null,
        write: suspend (CaptureDraft) -> CaptureCommit
    ) = commitCapture(review, draft, followUp, write)

    fun resolveDate(draft: MailDraft, choice: NimConnectors.DateChoice, useCandidate: Boolean) {
        if (!captureAllowed() || busy || reply !== draft || choice != dateChoice || (useCandidate && choice.unclearHalfDay)) return
        reply = if (useCandidate) draft.copy(body = choice.applyTo(draft.body, choice.next)) else draft
        if (!useCandidate) retainedTime = choice
        message = uiString(R.string.ui_connector_chat_review_date_full_email_again)
    }

    fun switchDraft(replace: Boolean) {
        val proposal = replacement ?: return
        if (!captureAllowed() || busy || reply !== proposal.previous) return
        replacement = null
        if (replace) {
            clear()
            accept(proposal.text, proposal.request)
        } else {
            reply = proposal.previous
            message = uiString(R.string.ui_connector_chat_original_draft_kept_review_again)
        }
    }

    private fun rewrite(instruction: String) {
        val old = reply
        val next = ReplyWriter.draft(instruction, old?.body.orEmpty(), brief)
        if (next == null || !MailDraft("", "", next).validBody) {
            blocked = true
            message = uiString(R.string.ui_connector_chat_unsure_how_revise_specify_what)
        } else if (old == null) prepare(next, literal = true)
        else {
            reply = old.copy(body = next)
            if (next == old.body) message = uiString(R.string.ui_connector_chat_kept_meaning_without_shortening_further)
        }
    }

    fun revise(mail: MailDraft) {
        if (!captureAllowed() || busy || reply == null) return
        reply = mail
        message = ""
    }

    private fun askNext(mail: MailDraft): String = when {
        !mail.validTo -> if (person.isEmpty()) uiString(R.string.ui_connector_chat_who_enter_their_email_address)
            else uiString(R.string.ui_connector_chat_i_can_t_verify_address, person)
        mail.body.isBlank() -> uiString(R.string.ui_connector_chat_what_would_you_like_tell) + mail.to + uiString(R.string.ui_connector_chat_enter_message_ask_me_draft)
        !mail.validSubject -> uiString(R.string.ui_connector_chat_what_subject_should_i_use)
        else -> ""
    }

    private suspend fun generateLetter(command: String) {
        val allowed = captureAllowed
        if (!allowed()) return
        stage = uiString(R.string.ui_connector_chat_drafting_email)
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
            message = if (old.body.isBlank()) uiString(R.string.ui_connector_chat_could_not_draft_enter_message)
                else uiString(R.string.ui_connector_chat_revision_failed_original_draft_kept)
            return
        }
        reply = if (sender == null) next.copy(subject = old.subject) else next
        generated = reply
        generationTarget = target
        message = askNext(requireNotNull(reply))
    }

    // Draft commands and protocol field names must remain independent of UI locale.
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

    fun arrivals(notices: Set<String>) {
        if (!captureAllowed() || active || busy || handoffReceipt != null || notices.isEmpty()) return
        turn(uiString(R.string.ui_connector_chat_new_mail))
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

    fun accept(input: String, request: HomeMailRequest?, intent: AgentIntent? = null, local: (NimPlan) -> String = { uiString(R.string.ui_connector_chat_feature_unavailable) }): Boolean {
        if (busy) return false
        if (blockedByPause(input, request) || intent != null && !captureAllowed()) {
            ordinaryTurn()
            if (!active) turn(uiString(R.string.ui_connector_chat_action_paused))
            message = uiString(R.string.ui_connector_chat_resume_nim_continue)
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
            message = uiString(R.string.ui_connector_chat_keep_passwords_authorization_codes_out)
            return true
        }
        val text = input.trim()
        // A trimmed handoff may look valid even though the original cannot safely open an app.
        if (request == null && intent == null && !editing && PhoneAction.unsafeAfterTrimming(input, clock(), localZone())) {
            ordinaryTurn()
            turn(uiString(R.string.ui_connector_chat_phone_app))
            message = uiString(R.string.ui_connector_chat_command_too_long_contains_control)
            return true
        }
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
            message = uiString(R.string.ui_connector_chat_starting_over_discards_unsaved_draft)
            return true
        }
        if (replacing && text !in setOf("取消写信", "不发了", "关闭草稿")) {
            message = uiString(R.string.ui_connector_chat_choose_whether_keep_draft_start)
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
        } ?: localPlan(input, request) ?: if (active && (rows.isNotEmpty() || lookup != null) &&
            Regex("^(?:请)?(?:帮我)?(?:回信|回复|回他|回她|那封|这封|刚才|第.+封|改成|发给|收件人|正文|主题)").containsMatchIn(text)) {
            message = uiString(R.string.ui_connector_chat_which_email_action_try_reply)
            return true
        } else return false
        if (!captureAllowed() && !plan.readOnlyDuringPause()) {
            ordinaryTurn()
            message = uiString(R.string.ui_connector_chat_resume_nim_continue)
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
            message = if (brief) uiString(R.string.ui_connector_chat_short_replies_preferred_device)
                else uiString(R.string.ui_connector_chat_default_reply_style_restored)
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
                    message = uiString(R.string.ui_connector_chat_replies_use_original_sender_address)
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
                mail == null -> message = uiString(R.string.ui_connector_chat_no_current_draft_nothing_sent)
                text !in setOf("确认发送", "确认发送这封邮件") ->
                    message = uiString(R.string.ui_connector_chat_nothing_sent_review_message_tap)
                !canConfirmInChat -> {
                    message = uiString(R.string.ui_connector_chat_nothing_sent_tap_review_check)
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
            message = uiString(R.string.ui_connector_chat_save_send_close_current_draft)
            return false
        }
        if (plan is NimPlan.Read && plan.follow?.reply == true &&
            rows.getOrNull(plan.follow.index)?.header?.let(NimConnectors::likelyNotification) == true &&
            plan.follow.text.isBlank() && !editing) {
            turn(text)
            message = uiString(R.string.ui_connector_chat_looks_automated_may_not_accept)
            return true
        }
        if (plan == NimPlan.Clarify) {
            turn(text)
            selected = null
            body = null
            message = uiString(R.string.ui_connector_chat_select_an_email_by_its)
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
                        MeetingCommandMode.CANCEL -> uiString(R.string.ui_connector_chat_which_email_contains_meeting_reminder)
                        MeetingCommandMode.UPDATE -> uiString(R.string.ui_connector_chat_which_email_contains_meeting_reschedule)
                        else -> uiString(R.string.ui_connector_chat_how_early_should_reminder_be)
                    }
                row == null -> message = if (rows.isEmpty()) uiString(R.string.ui_connector_chat_check_mail_first_choose_meeting)
                    else uiString(R.string.ui_connector_chat_which_email_contains_meeting_add)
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
                    message = if (directory.unavailable > 0) uiString(R.string.ui_connector_chat_mail_unavailable_check_connection)
                        else if (writing) uiString(R.string.ui_connector_chat_no_account_can_send_check)
                        else uiString(R.string.ui_connector_chat_no_readable_accounts_connect_one)
                    return@run
                }
                if (choices.size in 1..3 && directory.unavailable == 0 && (!writing || choices.size == 1)) {
                    load(query, choices)
                    if (intent?.tool == AgentTool.WRITE && intent.question.isNotBlank() && reply?.validTo == false &&
                        person.isEmpty()) message = intent.question
                }
                else {
                    this@ConnectorChat.choices = choices
                    message = if (writing) uiString(R.string.ui_connector_chat_which_account_should_send) else uiString(R.string.ui_connector_chat_which_inbox_should_i_check)
                }
            } else if (follow != null) {
                val row = rows.getOrNull(follow.index)
                if (row == null) {
                    selected = null
                    body = null
                    message = uiString(R.string.ui_connector_chat_no_matching_number_check_recent)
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

    fun select(selected: List<MailAccount>) {
        val request = lookup ?: return
        if (busy || selected.size !in 1..3 || !choices.containsAll(selected)) return
        if (writing && (selected.size != 1 || !captureAllowed())) return
        choices = emptyList()
        message = ""
        run { load(request, selected) }
    }

    private suspend fun load(request: HomeMailRequest, selected: List<MailAccount>) {
        stage = if (writing) uiString(R.string.ui_connector_chat_reading_local_draft) else when (selected.singleOrNull()?.address?.substringAfterLast('@')?.lowercase()) {
            "qq.com" -> uiString(R.string.ui_connector_chat_checking_qq_mail)
            "163.com" -> uiString(R.string.ui_connector_chat_checking_163_mail)
            else -> uiString(R.string.ui_connector_chat_checking_mail)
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
                message = uiString(R.string.ui_connector_chat_no_restorable_draft_another_draft)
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
                restoring -> uiString(R.string.ui_connector_chat_encrypted_draft_restored)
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
        if (request.replyText != null) message = uiString(R.string.ui_connector_chat_choose_email_reply)
        suggested = request.replyText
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
                        summary = uiString(R.string.ui_connector_chat_no_readable_mailbox_linked_check)
                        if (briefTasks != null) message = briefTasks
                    } else {
                        handoffFeedback(if (writingNow) uiString(R.string.ui_connector_chat_no_sending_account_linked_check)
                            else uiString(R.string.ui_connector_chat_no_readable_mailbox_linked_check))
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
                if (available.size > 3 || directory.unavailable > 0) summary += uiString(R.string.ui_connector_chat_nsome_accounts_were_skipped)
            } else if (request != null && wasMissing && (directory.unavailable == 0 && available.size <= 3 &&
                    (!writingNow || available.size == 1))) {
                load(request, available)
            } else if (request != null && wasMissing) {
                choices = available
                message = if (writingNow) uiString(R.string.ui_connector_chat_which_account_should_send) else uiString(R.string.ui_connector_chat_which_inbox_should_i_check)
            } else if (explicit || wasMissing) {
                handoffFeedback(if (writingNow) uiString(R.string.ui_connector_chat_mail_connected_continue_composing) else uiString(R.string.ui_connector_chat_mail_connected_check_mail_write))
            }
        }
    }

    private suspend fun briefToday(tasks: String) {
        stage = uiString(R.string.ui_connector_chat_organizing_calendar_tasks_mail)
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val end = LocalDate.now(zone).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val day = CalendarWindow(uiString(R.string.ui_connector_chat_today), now, end, zone = zone)
        message = tasks
        if (permitted()) readDay(day) else pending = day
        val directory = accounts.directory()
        ensureActiveJob()
        val query = HomeMailRequest.inbox(MailPeriod.TODAY)
        lookup = query
        val available = directory.accounts.filter { !it.paused && it.incoming == MailCheck.OK }
        if (available.isEmpty()) {
            missingAccount = true
            summary = if (directory.unavailable == 0) uiString(R.string.ui_connector_chat_no_readable_mailbox_yet) else uiString(R.string.ui_connector_chat_mail_temporarily_unavailable)
            manage = true
        } else {
            load(query, available.take(3))
            briefSummary?.let { formatter ->
                message = formatter(rows.map { it.header.subject })
            }
            if (available.size > 3 || directory.unavailable > 0) summary += uiString(R.string.ui_connector_chat_nsome_accounts_were_skipped)
        }
    }

    fun save(expected: MailDraft? = reply) {
        val allowed = captureAllowed
        val account = sender ?: return
        val mail = reply ?: return
        if (!allowed() || expected !== mail || manage) return
        val before = slot ?: return
        run {
            stage = uiString(R.string.ui_connector_chat_save_local_draft)
            val saved = accounts.saveLetter(account, before, mail, allowed)
            ensureActiveJob()
            if (!allowed() || reply !== mail) return@run
            if (saved == null) {
                manage = true
                message = uiString(R.string.ui_connector_chat_could_not_save_check_account)
            } else {
                slot = saved
                message = uiString(R.string.ui_connector_chat_saved_encrypted_device_you_can)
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
        message = uiString(R.string.ui_connector_chat_checking_sending)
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
                Delivery.ACCEPTED, Delivery.CHECKED_SENT -> uiString(R.string.ui_connector_chat_accepted_by_mail_service_delivery)
                Delivery.UNKNOWN -> uiString(R.string.ui_connector_chat_send_status_unknown_check_sent)
                null -> if (!allowed()) uiString(R.string.ui_connector_chat_nim_paused_nothing_sent) else uiString(R.string.ui_connector_chat_email_account_changed_another_draft)
                else -> uiString(R.string.ui_connector_chat_sending_failed_check_account_drafts)
            }
            manage = result != Delivery.ACCEPTED && (result != null || allowed())
        }
    }
}
