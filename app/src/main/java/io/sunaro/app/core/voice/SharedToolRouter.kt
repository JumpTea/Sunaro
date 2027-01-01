// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

import io.sunaro.app.R
import io.sunaro.app.core.connectors.*
import io.sunaro.app.core.connectors.oauth.ConnectorCatalog
import io.sunaro.app.core.connectors.providers.*
import io.sunaro.app.core.digest.*
import io.sunaro.app.core.hub.NoticePrivacy
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.mail.*
import io.sunaro.app.core.mail.DirectToolIntent as Intent
import io.sunaro.app.core.notebook.NoteRepository
import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import io.sunaro.app.core.voice.LiveCallToolKind.*
import io.sunaro.app.uiString
import kotlinx.coroutines.*
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** One-shot authority for a single final user message. Only the stable ID stays in the session. */
internal class ToolTurn(
    val cache: LiveCallSessionCache,
    val surface: ToolSurface,
    val valid: () -> Boolean
) {
    val operation = UUID.randomUUID().toString()
    var committing = false
        private set

    fun commit(): Boolean {
        if (committing || !valid()) return false
        committing = true
        return true
    }
}

internal fun toolNotice(message: Int, vararg args: Any): LiveCallActionCard {
    val text = callPreview(uiString(message, *args))
    return LiveCallActionCard(UUID.randomUUID().toString(), TOOL_NOTICE,
        uiString(R.string.ui_call_tools), body = text, spokenSummary = callSpeech(text))
}

internal fun ToolTurn.receipt(outcome: ToolOutcome, text: String, resourceId: String? = null) =
    LiveCallActionCard(operation, TOOL_RECEIPT, uiString(R.string.ui_call_tools), body = callPreview(text),
        spokenSummary = callSpeech(text), receipt = ToolReceipt(operation, outcome, resourceId))

internal fun ToolTurn.unknown() = receipt(ToolOutcome.UNKNOWN, uiString(R.string.tool_unknown))

internal class SharedToolRouter(
    private val tools: LiveCallCapabilityRouter,
    private val accounts: MailAccounts?,
    private val hub: NimConnectorHub?,
    notes: NoteRepository?,
    tasks: TaskBoard?,
    private val mailbox: () -> Mailbox,
    private val notices: () -> List<InfoItem>,
    private val noticeAccess: () -> InboxAccess,
    private val prepareReply: (InfoItem) -> MailReply?,
    private val clock: () -> Long,
    private val zone: ZoneId,
    private val canAct: (Long) -> Boolean
) {
    private val captures = ToolCaptures(tools, accounts, notes, tasks, mailbox, clock, zone)
    private val gmail = Regex("""(?i)(?<![a-z0-9@])gmail(?![a-z0-9.])|谷歌邮箱|google +mail""")
    private val readNotice = Regex(
        """(?i)(?:请)?(?:帮我)?(?:读一下|查一下|查看|查|看一下|看|读|念一下)?(?:最近的?|刚才那条|这条|最新的?)?(微信|短信|Slack)(?:消息|通知)?""" +
            """|(?:please +)?(?:read|show) +(?:my +|the +)?(?:last +|latest +)?(wechat|sms|slack)(?: +messages?)?"""
    )
    private val outbound = Regex(
        """回复|回信|回这|回第|回刚才|回一句|发给|回微信|回短信|回消息|回一下|帮我回|发消息|发短信|发邮件|发送|写邮件|写信|""" +
            """(?i)\b(?:reply|send|write|draft|compose)\b"""
    )
    private val local = Regex(
        """(?:还剩什么|今天有哪些待办|查看待办|查看家居设备|查看智能家居|查看晨报|待办与晨报|查看最近笔记|查笔记|最近笔记|""" +
            """选择照片|从相册选照片|打开相册|选择文件|打开文件|选择文档|打开文档|连接器总览|记忆审计|""" +
            """(?i:recent notes|show recent notes|tasks and morning brief|memory audit|smart home|""" +
            """(?:list|show)(?: my)? smart home devices|smart home status|calendar|find free time))"""
    )
    private val outbox = setOf("确认发送", "发吧", "发送", "发出去", "继续写邮件", "确认发送这封邮件", "send it")
    private val cancel = Regex("""(?i)(?:先|请|还是|暂时)?(?:别|不要|不用|不|停止|取消)(?:再)?(?:发|回|写|发送|回复)(?:了|出去|信|这封|这条|邮件|消息|短信)*|取消|算了|撤销|(?:please +)?(?:cancel|abort|do not send|don['’]?t send)(?: +it)?""")
    private val correction = Regex("""(?:等等|改成|换成|换到|不对|哦不|重来)(?:[，, ]*(?:改成|换成)?第[一二三四五六七八九十0-9]+封)?""")
    private val localSearch = Regex("""(?:本地搜索|本机搜索).*""")
    private val comparison = Regex("""一样|一致|对得上|相同|核对|同一时间""")
    private val seeTime = Regex("""邀请函|镜头|画面|屏幕|这上面|时间对得上""")
    private val openChatApp = Regex("""(?:请)?(?:帮我)?打开微信|(?i:(?:please +)?open +wechat)""")

    fun handles(words: String): Boolean {
        if (openChatApp.matches(words.trim().trimEnd('。', '！', '!', '.'))) return true
        val text = words.trim().trimEnd('。', '！', '!', '.', '？', '?')
        if (cancel.matches(text) || correction.matches(text) || text.lowercase() in outbox ||
            Intent.business(words) || local.matches(text) || localSearch.matches(text) ||
            captures.handles(text) || readNotice.matches(text)) return true
        if (text.length !in 1..256) return false
        val command = NimConnectorCommands.parseDirect(text)
        return HomeMailRequest.nim(words) != null || NimAgenda.requested(words) ||
            NimConnectors.directWindow(words, Instant.ofEpochMilli(clock()).atZone(zone).toLocalDate(), zone) != null ||
            command == NimConnectorCommands.ConnectorCommand.MorningBrief ||
            command == NimConnectorCommands.ConnectorCommand.ProactiveCheck ||
            command == NimConnectorCommands.ConnectorCommand.WorkflowStatus ||
            command == NimConnectorCommands.ConnectorCommand.Overview ||
            command == NimConnectorCommands.ConnectorCommand.McpList || tools.workspaceApp(text, command) != null ||
            WorkspaceActionParser.parse(words, clock(), zone) != null
    }

    fun clarify() = toolNotice(R.string.tool_clarify)

    fun interceptUnsafe(words: String, cache: LiveCallSessionCache): LiveCallActionCard? {
        val line = words.trim().trimEnd('。', '！', '!', '.')
        if (cancel.matches(line.trimEnd('？', '?').replace(" ", "")) || cancel.matches(line)) {
            cache.clear()
            return toolNotice(R.string.live_precommit_cancelled)
        }
        if (correction.matches(line) || Intent.business(words) && Intent.corrected(words)) {
            cache.clear()
            return toolNotice(R.string.tool_revise)
        }
        if (!Intent.business(words) && !outbound.containsMatchIn(line)) return null
        if (Intent.cancelled(words)) {
            cache.clear()
            return toolNotice(R.string.live_precommit_cancelled)
        }
        if (line.lowercase() in outbox) return toolNotice(R.string.tool_not_outbox)
        if (!words.isDirectRequest()) return toolNotice(R.string.tool_discuss)
        if (Intent.writing(words)) {
            val suggestion = line.substringAfter("说", "").trimStart('，', ':', '：', ' ')
            return wording(suggestion)
        }
        if (outbound.containsMatchIn(line) && !Intent.executable(words) &&
            HomeMailRequest.nim(words)?.let { !it.invalid && it.compose == null && it.replyText == null } != true)
            return toolNotice(R.string.tool_discuss)
        return null
    }

    private fun wording(content: String) = if (Intent.literal(content))
        toolNotice(R.string.tool_wording, content) else toolNotice(R.string.tool_writing)

    suspend fun route(
        words: String, cache: LiveCallSessionCache, surface: ToolSurface, turnId: String,
        unlocked: () -> Boolean, current: () -> Boolean, observation: String?, finalUserInput: Boolean,
        readFrame: (suspend (VisualField) -> String?)?
    ): LiveCallActionCard? {
        if (!finalUserInput) return toolNotice(R.string.tool_ignored)
        val initial = mailbox()
        val version = cache.beginTurn(turnId, surface, initial) ?: return toolNotice(R.string.tool_duplicate)
        val job = currentCoroutineContext().job
        val turn = ToolTurn(cache, surface) {
            job.isActive && cache.currentTurn(version) && unlocked() && current() &&
                mailbox().let { !it.paused && it.pauseRevision == initial.pauseRevision &&
                    it.grants == initial.grants && it.grantEnds == initial.grantEnds } &&
                canAct(initial.pauseRevision)
        }
        return try {
            if (!current() || !unlocked() || !cache.currentTurn(version)) {
                cache.clearIfCurrent(version)
                return toolNotice(R.string.tool_stale)
            }
            interceptUnsafe(words, cache)?.let { return it }
            if (!turn.valid()) {
                cache.clearIfCurrent(version)
                return if (handles(words)) toolNotice(R.string.ui_call_paused) else null
            }
            val result = resolve(words, turn, observation, readFrame)
            if (turn.valid()) result else {
                cache.clearIfCurrent(version)
                result?.takeIf { it.receipt != null } ?: toolNotice(R.string.tool_stale)
            }
        } catch (cancel: CancellationException) {
            cache.clearIfCurrent(version)
            currentCoroutineContext().ensureActive()
            if (turn.committing) turn.unknown() else toolNotice(R.string.tool_stale)
        } catch (_: Exception) {
            cache.clearIfCurrent(version)
            if (turn.committing) turn.unknown() else clarify()
        }
    }

    private suspend fun resolve(raw: String, turn: ToolTurn, observation: String?,
        readFrame: (suspend (VisualField) -> String?)?): LiveCallActionCard? {
        val cache = turn.cache
        val line = raw.trim().trimEnd('。', '！', '!', '.')
        val text = line.trimEnd('？', '?')
        val clear = VoiceContinuity.assess(raw).let {
            !it.corrected && it.quality == TranscriptQuality.CLEAR
        }
        val direct = clear && Intent.executable(raw)
        suspend fun view(field: VisualField?): String? {
            if (field == null || turn.surface.modality != LiveCallModality.VIDEO || !turn.valid()) return null
            return observation ?: readFrame?.invoke(field)?.trim()?.takeIf {
                it.isNotBlank() && !it.equals("NONE", true) && turn.valid()
            }
        }
        if (openChatApp.matches(line) && raw.isDirectRequest() && raw.none(Char::isISOControl)) {
            cache.selectNotice(null)
            return toolNotice(if (turn.valid() && tools.openWeChat()) R.string.tool_wechat_requested
                else R.string.tool_wechat_unavailable)
        }
        if (localSearch.matches(text)) {
            if (!turn.surface.nim) return toolNotice(R.string.tool_role)
            val action = NimRegistry.default.resolve(NimInput(text, null, -1, 0, false, zone, raw))
                as? NimPlan.Search ?: return clarify()
            val result = callPreview(action.localResult(mailbox()) { emptyList() })
            return LiveCallActionCard(turn.operation, MESSAGE_READ, uiString(R.string.ui_call_tools),
                body = result, spokenSummary = callSpeech(result))
        }
        if (!turn.surface.nim && (text == "记忆审计" || text.equals("memory audit", true) ||
            NimMemoryCommand.parse(text) == NimMemoryCommand.EXPLAIN ||
            ProjectContinuity.parse(text) == ContinuityCommand.ProjectUpdates ||
            NimRoutines.parse(text) is RoutineCommand.DryRun)) return toolNotice(R.string.tool_role)
        if (text in setOf("选择照片", "从相册选照片", "打开相册", "选择文件", "打开文件", "选择文档", "打开文档"))
            return toolNotice(R.string.tool_attachments)
        if (raw.isDirectRequest() && ("邮件" in text || "来信" in text) &&
            comparison.containsMatchIn(text) && seeTime.containsMatchIn(text) &&
            !outbound.containsMatchIn(text) && !Intent.cancelled(raw))
            return captures.compare(text, view(VisualField.TIME), turn)
        val proposal = WorkspaceActionParser.parse(raw, clock(), zone)
        if (proposal != null) {
            when (val action = proposal.action) {
                is WorkspaceWriteAction.GoogleGmailDraft -> return wording(action.body)
                is WorkspaceWriteAction.GoogleGmailSend, is WorkspaceWriteAction.FeishuMessage ->
                    return if (direct) workspace(action, turn) else clarify()
                else -> Unit // Other operations retain the existing review and permission flow.
            }
        }
        if (proposal == null && captures.handles(text)) {
            // “屏幕上” is a quotation cue for outbound messages, but also a
            // literal source in a closed, whole-sentence local note command.
            // Keep the question mark for this match. Never relax mail authority.
            val field = if (clear && raw.isDirectRequest()) captures.requestedField(line) else null
            captures.resolve(raw, text, turn, view(field), direct || field != null)?.let { return it }
        }
        if (direct) {
            Intent.message(raw.trim())?.let { request -> return withContext(Dispatchers.IO) { replyToNotice(request, turn) } }
            Intent.mail(raw.trim())?.let { return submit(it, turn) }
        }
        if ("微信" in text && "企业微信" !in text && "微信开放平台" !in text ||
            text.contains("wechat", true) && !text.contains("open platform", true)) {
            if (readNotice.matches(text)) return summaries(null, turn)
            cache.selectNotice(null)
            return toolNotice(R.string.tool_wechat)
        }
        if ("短信" in text || text.contains("sms", true)) {
            if (readNotice.matches(text)) return summaries(NimTool.SMS, turn)
            cache.selectNotice(null)
            return toolNotice(R.string.tool_sms)
        }
        if (readNotice.matches(text) && text.contains("slack", true) &&
            ("条" in text || text.startsWith("read", true))) return summaries(NimTool.SLACK, turn)
        if (gmail.containsMatchIn(text)) cache.selectWorkspaceMail()
        if (outbound.containsMatchIn(line) && proposal == null && Intent.business(raw)) {
            if (cache.workspaceMail) return toolNotice(R.string.live_workspace_thread_unavailable)
            return if (line.matches(Regex("""(?:回复?|发邮件给).{1,30}""")) && !line.contains("说"))
                toolNotice(R.string.tool_missing_body) else clarify()
        }
        if (cache.workspaceMail && ("这封" in text || "刚才那封" in text))
            return toolNotice(R.string.live_workspace_thread_unavailable)
        val routed = tools.routeInCall(raw, cache, turn.surface.modality ?: LiveCallModality.VOICE,
            observation.takeIf { turn.surface.modality == LiveCallModality.VIDEO && !handles(raw) })
        if (routed == null) return if (handles(raw)) clarify() else null
        // The old preview path only has a text observation. A live visual
        // question belongs to the current multimodal response, never its cache.
        if (routed.kind == VISION_EXTRACT && observation == null && readFrame != null) return null
        if (routed.kind == MAIL_DRAFT || routed.workspaceProposal?.action is WorkspaceWriteAction.GoogleGmailDraft ||
            routed.workspaceProposal?.action is WorkspaceWriteAction.GoogleGmailSend ||
            routed.workspaceProposal?.action is WorkspaceWriteAction.FeishuMessage) return clarify()
        if (!turn.surface.nim && routed.kind in setOf(MEMORY_AUDIT, PROJECT_UPDATES, ROUTINE_DRY_RUN))
            return toolNotice(R.string.tool_role)
        if (routed.kind == PHONE_ACTION && Intent.business(raw)) return clarify()
        if (routed.requiresConfirmation && routed.workspaceProposal == null && routed.homeCommand == null &&
            routed.phoneAction == null && routed.errand == null && routed.noteAppend == null) return clarify()
        return if (routed.requiresConfirmation) routed else routed.copy(pendingCommand = null)
    }

    private suspend fun submit(intent: Intent.Mail, turn: ToolTurn): LiveCallActionCard {
        val cache = turn.cache
        if (cache.workspaceMail) return toolNotice(R.string.live_workspace_thread_unavailable)
        if (!Intent.literal(intent.body)) return toolNotice(R.string.tool_missing_body)
        val service = accounts ?: return toolNotice(R.string.ui_call_link_mail)
        val binding = cache.binding()
        val rows = cache.rows
        val directory = service.directory()
        val name = intent.person
        val addressed = name != null && MailDraft.validAddress(name)
        val row = when {
            name != null && !addressed -> rows.singleOrNull { it.fromName(name) }
                ?: return toolNotice(R.string.tool_missing_target)
            !intent.reply -> null
            intent.index != null -> rows.getOrNull(intent.index) ?: return toolNotice(R.string.tool_missing_target)
            else -> cache.lastMailBody?.first ?: return toolNotice(R.string.tool_missing_target)
        }
        val account = row?.account ?: directory.accounts.singleOrNull { !it.paused && it.outgoing == MailCheck.OK }
        if (row == null && rows.any { it.account !in directory.accounts }) return toolNotice(R.string.tool_stale)
        if (directory.unavailable != 0 || account == null || account !in directory.accounts ||
            account.paused || account.outgoing != MailCheck.OK) return toolNotice(R.string.tool_multiple_accounts)
        fun valid() = turn.valid() && cache.matches(binding, row)
        if (!valid()) return toolNotice(R.string.tool_stale)
        val origin = if (row == null) null else {
            val body = tools.loadBody(row, cache, false, remember = false)
            val original = row.replyOrigin(body) ?: return toolNotice(R.string.tool_no_reply)
            if (NimConnectors.likelyNotification(row.header) ||
                row.header.thread?.let { it.id != original.messageId || it.ancestors + it.id != original.references } == true ||
                !MailDraft.addressFrom(row.header.from).equals(original.replyTo, true))
                return toolNotice(R.string.tool_no_reply)
            original
        }
        val to = origin?.replyTo ?: name ?: return toolNotice(R.string.tool_missing_target)
        val subject = intent.subject ?: if (!intent.reply || row == null) uiString(R.string.ui_call_letter) else {
            val source = row.header.subject
            if (source.isBlank() || source.length > MailDraft.SUBJECT_LIMIT - 4 ||
                OutboundPrivacyGateway.redact(source).modified || quickBlocked(source) != null)
                uiString(R.string.ui_call_letter)
            else if (source.startsWith("Re:", true)) source else "Re: $source"
        }
        val letter = MailDraft(to, subject, intent.body)
        if (!letter.validTo || !letter.validSubject || !letter.validBody ||
            OutboundPrivacyGateway.redact(to).modified || !valid()) return toolNotice(R.string.tool_no_reply)
        val result = service.submitDirect(account, letter, turn.operation, clock(), row, origin, intent.reply,
            turn::commit, ::valid)
        return when (result) {
            Delivery.ACCEPTED -> turn.receipt(ToolOutcome.SERVER_ACCEPTED,
                uiString(R.string.tool_accepted, name ?: to))
            Delivery.CHECKED_SENT -> turn.receipt(ToolOutcome.SENT_COPY, uiString(R.string.tool_sent_copy))
            Delivery.UNKNOWN -> turn.unknown()
            else -> turn.receipt(ToolOutcome.NOT_SENT, uiString(R.string.tool_rejected))
        }
    }

    private suspend fun workspace(action: WorkspaceWriteAction, turn: ToolTurn): LiveCallActionCard {
        when (action) {
            is WorkspaceWriteAction.GoogleGmailSend -> {
                turn.cache.selectWorkspaceMail()
                if (!Intent.literal(action.body) || !Intent.literal(action.subject) ||
                    OutboundPrivacyGateway.redact(action.to).modified) return clarify()
            }
            is WorkspaceWriteAction.FeishuMessage -> {
                if (!Regex("""(?:oc|ou|on)_[a-zA-Z0-9_-]+""").matches(action.receiveId) ||
                    !Intent.literal(action.text)) return clarify()
            }
            else -> return clarify()
        }
        val id = action.provider.id
        val title = uiString(HubApp.entries.single { it.oauthId == id }.title)
        fun denied() = toolNotice(R.string.tool_workspace_grant, title)
        val service = hub ?: return denied()
        val revision = service.oauth.sessionRevision(id)
        val scopes = ConnectorCatalog.require(id).workspaceScopes(action)
        fun allowed() = turn.valid() && service.oauth.snapshot(id).let {
            it.connected && it.scopes.containsAll(scopes) && service.oauth.sessionRevision(id) == revision
        }
        if (!allowed()) return denied()
        val now = clock()
        val approval = WriteApproval.issue(action.provider, action, "user", now, now + 60_000, turn.operation)
        if (!turn.commit()) return toolNotice(R.string.tool_stale)
        val submitted = withContext(WorkspaceDispatchGuard(::allowed)) {
            service.executeApprovedWorkspaceWrite(id, action, approval)
        }
        if (submitted.exceptionOrNull() is ConnectorApprovalException)
            return turn.receipt(ToolOutcome.NOT_SENT, uiString(R.string.tool_rejected))
        val receipt = submitted.getOrNull() ?: return turn.unknown()
        if (receipt.provider != action.provider || receipt.kind != action.kind || receipt.target != action.target ||
            receipt.approvalId != turn.operation || receipt.resourceId.isBlank()) return turn.unknown()
        return turn.receipt(ToolOutcome.SERVER_ACCEPTED, uiString(R.string.tool_workspace_sent, title), receipt.resourceId)
    }

    private fun visible(tool: NimTool?, access: InboxAccess): List<InfoItem> {
        if (!access.notifications || tool != null && !mailbox().permits(tool, clock())) return emptyList()
        return notices().filter { item ->
            item.kind == InfoSourceKind.NOTIFICATION && !item.handled &&
                (if (tool == null) item.sourcePkg == "com.tencent.mm" else MailReply.channel(item) == tool) &&
                access.allows(item) && item.title.isNotBlank() && item.body.isNotBlank()
        }
    }

    private suspend fun summaries(tool: NimTool?, turn: ToolTurn): LiveCallActionCard = withContext(Dispatchers.IO) {
        turn.cache.selectNotice(null)
        val access = noticeAccess()
        val sources = visible(tool, access).filter { NoticePrivacy.safe(it.title, it.body) }
            .sortedByDescending { it.timestamp }.take(5)
        if (sources.isEmpty() || !turn.valid() || noticeAccess() != access)
            return@withContext toolNotice(R.string.tool_no_messages)
        turn.cache.selectNotice(sources.singleOrNull())
        val lines = sources.joinToString("\n") {
            uiString(R.string.tool_summary_only) + callPreview(it.title + " · " + it.body, 200)
        }
        LiveCallActionCard(turn.operation, MESSAGE_READ, uiString(R.string.ui_call_tools),
            body = lines, spokenSummary = callSpeech(lines))
    }

    private fun replyToNotice(request: Intent.Message, turn: ToolTurn): LiveCallActionCard {
        val selected = turn.cache.selectedNotice
        turn.cache.selectNotice(null)
        val tool = request.tool ?: return toolNotice(R.string.tool_wechat)
        val access = noticeAccess()
        fun unavailable() = toolNotice(R.string.tool_message_unavailable)
        fun target() = visible(tool, access).singleOrNull {
            request.person.isEmpty() || it.title.equals(request.person, ignoreCase = true)
        }
        if (!Intent.literal(request.body)) return clarify()
        val item = target() ?: return unavailable()
        if (request.person.isEmpty() && item != selected) return unavailable()
        if (!NoticePrivacy.safe(item.title, item.body) || !MailReply.eligible(item, access, tool)) return unavailable()
        val reply = prepareReply(item) ?: return unavailable()
        fun allowed() = turn.valid() && access == noticeAccess() && target() == item
        if (!allowed() || !turn.commit()) return unavailable()
        return when (reply.confirm(item, request.body, request.body, access, ::allowed)) {
            MailReplyResult.HANDED_OFF -> turn.receipt(ToolOutcome.APP_HANDOFF, uiString(R.string.tool_handed_off))
            MailReplyResult.EXPIRED -> turn.receipt(ToolOutcome.NOT_SENT, uiString(R.string.tool_message_unavailable))
            MailReplyResult.UNKNOWN -> turn.unknown()
        }
    }
}
