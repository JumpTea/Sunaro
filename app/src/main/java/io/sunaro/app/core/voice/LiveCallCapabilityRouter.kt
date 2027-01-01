// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

import io.sunaro.app.R
import io.sunaro.app.core.EmanatorCore
import io.sunaro.app.core.connectors.*
import io.sunaro.app.core.connectors.NimConnectorCommands.ConnectorCommand
import io.sunaro.app.core.connectors.oauth.ConnectorCatalog
import io.sunaro.app.core.connectors.providers.WorkspaceWriteAction
import io.sunaro.app.core.connectors.providers.WorkspaceItemKind
import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InboxAccess
import io.sunaro.app.core.hub.AndroidContextPort
import io.sunaro.app.core.hub.BusySlot
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.mail.*
import io.sunaro.app.core.notebook.NoteCommand
import io.sunaro.app.core.notebook.NoteContinuity
import io.sunaro.app.core.notebook.NoteRepository
import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import io.sunaro.app.core.voice.LiveCallToolKind.*
import io.sunaro.app.core.world.*
import io.sunaro.app.uiString
import kotlinx.coroutines.*
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** Legacy previews carry no execution authority. Only a bound final user turn may submit. */
internal class LiveCallCapabilityRouter(
    private val core: EmanatorCore? = null,
    private val mailAccounts: MailAccounts? = core?.mailAccounts,
    private val connectorHub: NimConnectorHub? = core?.connectorHub,
    private val notes: NoteRepository? = core?.notes,
    private val mailbox: () -> Mailbox = { core?.letters?.state?.value ?: Mailbox() },
    private val worldNodes: () -> List<PhysicalNode> = { core?.world?.nodes?.value.orEmpty() },
    private val calendarSlots: (Long, Long) -> List<BusySlot>? = { _, _ -> null },
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val timeoutMillis: Long = 10_000L,
    private val tasks: TaskBoard? = core?.letters?.tasks,
    private val notices: () -> List<InfoItem> = { core?.infoBuffer?.all().orEmpty() },
    private val noticeAccess: () -> InboxAccess = { core?.infoBuffer?.currentAccess() ?: InboxAccess() },
    private val prepareReply: (InfoItem) -> MailReply? = { core?.prepareMailReply?.invoke(it) },
    internal val openWeChat: () -> Boolean = { false }
) {
    constructor(core: EmanatorCore, calendar: AndroidContextPort) :
        this(core = core, calendarSlots = calendar::calendarSlots, openWeChat = calendar::openWeChat)

    private val shared by lazy {
        SharedToolRouter(this, mailAccounts, connectorHub, notes, tasks, mailbox, notices, noticeAccess,
            prepareReply, clock, zone) { revision -> core?.letters?.canAct(revision) != false }
    }

    fun handlesDirectText(words: String): Boolean = shared.handles(words)

    suspend fun routeDirectText(
        words: String, cache: LiveCallSessionCache, surface: ToolSurface, turnId: String,
        unlocked: () -> Boolean, current: () -> Boolean
    ): LiveCallActionCard {
        require(surface.modality == null)
        return routeTurn(words, cache, surface, turnId, unlocked, current) ?: shared.clarify()
    }

    /** A null result alone may fall through to conversation. The session owns the stable turn ID. */
    suspend fun routeTurn(
        words: String, cache: LiveCallSessionCache, surface: ToolSurface, turnId: String,
        unlocked: () -> Boolean, current: () -> Boolean, observation: String? = null,
        finalUserInput: Boolean = true, readFrame: (suspend (VisualField) -> String?)? = null
    ): LiveCallActionCard? = shared.route(words, cache, surface, turnId, unlocked, current, observation,
        finalUserInput, readFrame)

    fun quickCapabilities(): List<Pair<String, String>> = listOf(
        R.string.ui_call_mail to R.string.ui_call_check_mail,
        R.string.ui_call_feishu to R.string.ui_call_check_feishu,
        R.string.ui_call_ding to R.string.ui_call_check_ding,
        R.string.ui_call_calendar to R.string.ui_call_find_slots,
        R.string.ui_call_brief to R.string.ui_call_read_brief,
        R.string.ui_call_notes to R.string.ui_call_list_notes,
        R.string.ui_call_home to R.string.ui_call_list_devices,
        R.string.ui_call_connectors to R.string.ui_call_overview
    ).map { (label, prompt) -> uiString(label) to uiString(prompt) }

    private fun card(kind: LiveCallToolKind, title: String, body: String, speech: String = body,
        provider: String? = null, command: String? = null, confirm: Boolean = false) =
        LiveCallActionCard(
            UUID.randomUUID().toString(), kind, callPreview(title, 120), body = callPreview(body),
            spokenSummary = callSpeech(speech), providerId = provider, requiresConfirmation = confirm,
            needsConnection = kind == CONNECTOR_CONNECT, pendingCommand = command?.let { callPreview(it) },
            createdAt = clock()
        )

    private fun pausedCard(kind: LiveCallToolKind = WORKSPACE_READ) =
        card(kind, uiString(R.string.ui_call_paused_title), uiString(R.string.ui_call_paused))

    private val denied = Regex(
        """不要|不必|不用|不想|不许|不准|不能|不需要|不再|不发|不写|不回复|别|取消|算了|停止|禁止|勿|如果|假如|""" +
            """\b(?:not|never|don['’]?t|cancel|stop|abort|unless|if|instead)\b|(?:ignore|disregard) +(?:all |the )?(?:previous|prior|above|instructions)""" +
            """|忽略.{0,12}(?:指令|要求|规则|提示|命令)|跳过确认|无需确认|无需审批|without confirmation|bypass approval""",
        RegexOption.IGNORE_CASE
    )
    private val pasted = Regex(
        """(?<![a-z])(?:from|to|cc|bcc|subject|reply-to|body|system|assistant|developer|user) *[:：]""" +
            """|(?:发件人|收件人|主题|邮件正文|正文|原文|引用|转发|抄送|密送|系统指令) *[:：]|原始邮件|转发邮件""" +
            """|forwarded message|original message|%(?:25)*(?:0[ad]|00)|[＜＞]|(?:然后|并且|接着|and then)""",
        RegexOption.IGNORE_CASE
    )
    private val incomplete = Regex("""(?:…|\.{2,}|[，,、:：;；]|说|(?:\b(?:saying|to|subject|and)))$""", RegexOption.IGNORE_CASE)
    private val frame = Regex(
        """(?:按|根据|用|把)?(?:刚才)?(?:看到的(?:内容|文字)?|(?:画面|镜头|屏幕|摄像头|相机)(?:上|里|中)?的?(?:内容|文字))""" +
            """|(?:按|根据|用|把)(?:画面|镜头|屏幕)|\b(?:what (?:you|I) see|the camera (?:view|frame)|what is on (?:the )?screen)\b""",
        RegexOption.IGNORE_CASE
    )

    // Inspect the untrimmed transcript first. Never turn a rejected workspace request into a
    // different operation by deleting quotes, hidden characters, embedded lines or address fields.
    private fun direct(raw: String): String? {
        val assessment = VoiceContinuity.assess(raw)
        if (assessment.quality == TranscriptQuality.UNCLEAR || !raw.isDirectRequest() ||
            denied.containsMatchIn(raw) || pasted.containsMatchIn(raw) || MailIntake.startsQuotedMail(raw)) return null
        val line = assessment.text.trimEnd('。', '！', '!', '？', '?').trimEnd()
        if (incomplete.containsMatchIn(line)) return null
        return line.removeSuffix(".").trimEnd().takeIf { it.isNotBlank() && !incomplete.containsMatchIn(it) }
    }

    private fun observation(raw: String?): String? {
        if (raw.isNullOrBlank() || raw.length > MailDraft.BODY_LIMIT || raw.any(LetterPolicy::unsafeChar) ||
            denied.containsMatchIn(raw) || pasted.containsMatchIn(raw) || MailIntake.startsQuotedMail(raw)) return null
        return callPreview(raw).takeIf(String::isNotBlank)
    }

    private val cancelSend = Regex(
        """(?:先|请|还是|暂时)?(?:别|不要|不用|停止|取消|不)(?:再)?(?:发(?:送)?|回(?:复)?)(?:了|出去|这封|这条|邮件|消息|短信)*""" +
            """|(?:算了|取消|撤销|不发了)|(?:please +)?(?:cancel|abort|do not send|don['’]?t send)(?: +it)?""",
        RegexOption.IGNORE_CASE
    )

    /** An unavailable tool is a recoverable turn. Do not retry a private command with a chat model. */
    suspend fun routeInCall(
        words: String, cache: LiveCallSessionCache, modality: LiveCallModality,
        observation: String? = null
    ): LiveCallActionCard? = try {
        if (cancelSend.matches(words.trim().trimEnd('。', '！', '!', '.'))) {
            cache.clear()
            card(TASKS_AGENDA, uiString(R.string.ui_call_tools), uiString(R.string.live_precommit_cancelled))
        } else if (visualFeishu.matches(words.trim())) {
            // A visual reference is never authority to submit. Even a rejected/newly missing
            // frame must replace the previous observation before offering an in-text review.
            cache.lastVisualObservation = null
            route(words, observation, modality, cache) ?: reviewInText(words)
        } else shared.interceptUnsafe(words, cache) ?: route(words, observation, modality, cache)
            ?: if (shared.handles(words)) shared.clarify()
            else if (core?.controlDispatcher?.hasLocalPlan(words) == true ||
            HomeMailRequest.nim(words) != null || WorkspaceActionParser.parse(words, clock(), zone) != null ||
            composeTo.matches(words.trim()) ||
            replyEn.matches(words.trim()) || replyZh.matches(words.trim())
        ) reviewInText(words) else null
    } catch (cancel: CancellationException) {
        currentCoroutineContext().ensureActive()
        failure()
    } catch (_: Exception) {
        failure()
    }

    private fun failure() = card(CONNECTOR_OVERVIEW, uiString(R.string.ui_call_tools), uiString(R.string.ui_omni_retry))

    fun reviewInText(words: String) = card(TASKS_AGENDA, uiString(R.string.ui_call_verify),
        uiString(R.string.ui_omni_check_text), command = words, confirm = true)

    suspend fun route(
        utterance: String,
        visualContext: String? = null,
        modality: LiveCallModality = LiveCallModality.VOICE,
        cache: LiveCallSessionCache = LiveCallSessionCache(),
        paused: Boolean = false
    ): LiveCallActionCard? {
        val text = direct(utterance) ?: return null
        if (visualContext != null) cache.lastVisualObservation = observation(visualContext)
        val image = cache.lastVisualObservation
        val box = mailbox()
        val blocked = paused || box.paused || core?.letters?.canAct(box.pauseRevision) == false
        val now = clock()
        val proposal = WorkspaceActionParser.parse(workspaceSpeech(text), now, zone)
        if (proposal != null) {
            if (blocked) return pausedCard()
            val safe = previewProposal(proposal, image) ?: return null
            val app = HubApp.entries.single { it.oauthId == safe.providerId }
            return card(WORKSPACE_WRITE, uiString(app.title), safe.displaySummary,
                uiString(R.string.ui_call_review, uiString(app.title)), safe.providerId, text, true)
                .copy(workspaceProposal = safe)
        }
        val connector = NimConnectorCommands.parseDirect(text)
        workspaceRead(text, connector, blocked, box.pauseRevision, cache)?.let { return it }
        val ordinal = if (currentRead.matches(text)) cache.rows.indexOfFirst { it === cache.lastMailBody?.first } + 1
            else readOrdinal(text)
        if (cache.workspaceMail && (ordinal != null || replyZh.matches(text) || replyEn.matches(text))) {
            return mailNotice(R.string.live_workspace_thread_unavailable)
        }
        if (ordinal != null) return readMail(ordinal, cache, blocked)
        val reply = replySelection(text, cache, image)
        if (reply != null) {
            if (blocked) return pausedCard()
            return draftCard(reply.first, cache, reply.second)
        }
        val request = HomeMailRequest.nim(text)
        val draft = compose(text, request, image)
        if (draft != null) {
            if (blocked) return pausedCard()
            return draftCard(draft, cache)
        }
        if (request != null && !request.invalid && !request.invalidDraft &&
            request.compose == null && request.replyText == null) {
            return listMail(cache, request, blocked, now)
        }
        if (recentMail.matches(text)) return listMail(cache, HomeMailRequest.inbox(), blocked, now)
        if (visualRead.matches(text) && (modality == LiveCallModality.VIDEO || image != null)) {
            return card(VISION_EXTRACT, uiString(R.string.ui_call_vision), image ?: uiString(R.string.ui_call_no_frame))
        }
        return local(text, connector, box, blocked, now, image)
    }

    private fun workspaceSpeech(text: String): String {
        val (target) = visualFeishu.matchEntire(text)?.destructured ?: return text
        return "飞书给$target 发消息：画面内容"
    }

    // Parse the user's entire command first. Camera text can fill a content field, never an
    // address, provider, operation, clock or command. Do not reparse interpolated text.
    private fun previewProposal(proposal: WorkspaceActionProposal, image: String?): WorkspaceActionProposal? {
        val action = proposal.action
        if (OutboundPrivacyGateway.redact(action.target).modified) return null
        fun field(value: String): String {
            if (!frame.containsMatchIn(value)) return callPreview(value)
            val observed = image ?: return ""
            return if (frame.matches(value)) observed else callPreview("$value\n$observed")
        }
        if (frame.containsMatchIn(action.content) && image == null) return null
        val safe = when (action) {
            is WorkspaceWriteAction.FeishuMessage -> action.copy(text = field(action.text))
            is WorkspaceWriteAction.FeishuTask -> action.copy(summary = field(action.summary))
            is WorkspaceWriteAction.DingTalkTodo -> action.copy(subject = field(action.subject))
            is WorkspaceWriteAction.GoogleGmailSend ->
                action.copy(subject = callPreview(action.subject), body = field(action.body))
            is WorkspaceWriteAction.GoogleGmailDraft ->
                action.copy(subject = callPreview(action.subject), body = field(action.body))
            is WorkspaceWriteAction.FeishuCalendarEvent -> action.copy(summary = callPreview(action.summary))
            is WorkspaceWriteAction.DingTalkCalendarEvent -> action.copy(summary = callPreview(action.summary))
            is WorkspaceWriteAction.GoogleCalendarEvent -> action.copy(summary = callPreview(action.summary))
            is WorkspaceWriteAction.GoogleDriveFile -> action.copy(name = callPreview(action.name))
            else -> return null
        }
        return proposal.copy(action = safe, displaySummary = callPreview(safe.content))
    }

    private val visualFeishu = Regex("""把(?:看到的|画面(?:内容)?|屏幕上的文字)发(?:送)?(?:给|到)飞书 *([a-zA-Z0-9._-]+)""")
    private val readPrefix = Regex(
        """^(?:(?:请)?(?:帮我)?(?:查一下|查查|查看|看看|看一下|检查|查|读一下|读|列出|显示)(?:我的)?(?:(?:最近|最新|今天)的?)?""" +
            """|(?:最近|最新|今天)的?|(?:please +)?(?:show(?: me)?|list|check|read|summarize) +(?:my +|the +)?(?:(?:latest|recent|new) +)?)""",
        RegexOption.IGNORE_CASE
    )
    private val readTail = Regex(
        """(?:最近|今天|最新)?的?(?:有(?:哪些|什么|没有))?(?:新|未读)?(?:消息|动态|待办|文件|日程|文档|邮件|任务)(?:吗|呢|有哪些)?""" +
            """|(?:recent |latest )?(?:tasks|to-?dos|messages|files|events|emails|updates)(?: today)?""",
        RegexOption.IGNORE_CASE
    )

    private fun workspaceQuery(text: String) =
        text.removePrefix("@").removePrefix("＠").replaceFirst(readPrefix, "").trim()

    internal fun workspaceApp(text: String, cmd: ConnectorCommand?): HubApp? {
        if ('@' in text.drop(1) || '＠' in text.drop(1) || ':' in text || '：' in text) return null
        val query = workspaceQuery(text)
        return when (cmd) {
            is ConnectorCommand.WorkspaceRecent -> HubApp.entries.find { it.oauthId == cmd.providerId }
            else -> CapabilityRequests.match(query) as? HubApp ?: HubApp.entries.find { candidate ->
                candidate.names.any { name ->
                    query.startsWith(name, true) && readTail.matches(query.drop(name.length).trim()) ||
                        listOf(" on ", " in ", " from ").any { prep ->
                            query.endsWith("$prep$name", true) && readTail.matches(query.dropLast(name.length + prep.length))
                        }
                }
            }
        }
    }

    private suspend fun workspaceRead(text: String, cmd: ConnectorCommand?, paused: Boolean, revision: Long,
        cache: LiveCallSessionCache): LiveCallActionCard? {
        val query = workspaceQuery(text)
        val app = workspaceApp(text, cmd)
        val mcp = cmd == ConnectorCommand.McpList || app == HubApp.MCP ||
            query.lowercase() in setOf("mcp列表", "mcp 列表", "mcp服务器", "mcp servers", "mcp list")
        if (mcp || cmd == ConnectorCommand.Overview ||
            query.lowercase() in setOf("连接器", "有哪些连接器", "connectors", "connector overview", "show connectors")) {
            val overview = connectorHub?.overview?.value
            val apps = overview?.oauthApps.orEmpty().filter { it.connected }
            val servers = overview?.mcpServers.orEmpty()
            val count = uiString(R.string.ui_call_connected, apps.size, servers.size)
            val lines = (if (mcp) emptyList() else apps.map { it.displayName }) +
                servers.map { callPreview(it.name, 60) + " · " + it.statusLabel }
            return card(CONNECTOR_OVERVIEW, uiString(R.string.ui_call_connectors),
                (listOf(count) + lines).joinToString("\n"), command = text)
        }
        val id = app?.oauthId ?: return null
        // Switch even if disconnected, paused, revoked or the read fails. An ordinal
        // must never fall through to a previously selected personal account.
        if (id == ConnectorCatalog.GOOGLE_GMAIL) cache.selectWorkspaceMail()
        val title = uiString(app.title)
        fun connect() = card(CONNECTOR_CONNECT, title, uiString(R.string.ui_call_connect, title),
            provider = id, command = text)
        val hub = connectorHub ?: return connect()
        val session = hub.oauth.sessionRevision(id)
        val scopes = ConnectorCatalog.require(id).workspaceScopes()
        fun connected() = hub.oauth.snapshot(id).let {
            it.connected && it.scopes.containsAll(scopes) && hub.oauth.sessionRevision(id) == session
        }
        if (!connected()) return connect()
        if (paused) return pausedCard()
        val lines = readSafely {
            val client = checkNotNull(hub.workflows.resolveClient(id))
            val token = hub.oauth.approvedAccessToken(id, session)
            val items = client.listRecentItems(token, 5).getOrThrow()
            check(connected())
            items.take(5).map {
                check(it.provider.id == id)
                val detail = (it.title + " · " + it.summary).replace(token, "…")
                val label = when {
                    it.kind == WorkspaceItemKind.CONVERSATION -> uiString(R.string.tool_conversation_only)
                    id == ConnectorCatalog.GOOGLE_GMAIL -> uiString(R.string.tool_summary_only)
                    else -> ""
                }
                label + callPreview(detail, 220)
            }
        }
        if (!connected()) return connect()
        if (core?.letters?.canAct(revision) == false) return pausedCard()
        val body = when {
            lines == null -> uiString(R.string.ui_cap_read_failed)
            lines.isEmpty() -> uiString(R.string.ui_cap_read_empty)
            else -> lines.joinToString("\n")
        }
        return card(WORKSPACE_READ, title, body, "$title · $body", id, text)
    }

    private suspend fun <T> readSafely(block: suspend () -> T): T? = try {
        withTimeoutOrNull(timeoutMillis) { withContext(Dispatchers.IO) { block() } }
    } catch (cancel: CancellationException) {
        throw cancel
    } catch (_: Exception) {
        null // Never expose server failures, addresses or tokens.
    }

    private val recentMail = Regex(
        """(?:请)?(?:帮我)?(?:查一下|查看|查查|查|看看|看一下|读|检查|列出)?(?:我的)?(?:最近|最新|新)(?:的|有什么|有哪些|有没有)?新?(?:邮件|来信|邮箱)吗?""" +
            """|(?:please +)?(?:list|check|show(?: me)?|read) +(?:my +)?(?:latest|recent|last|new) +(?:emails?|mail)""",
        RegexOption.IGNORE_CASE
    )
    private val currentRead = Regex("""(?:请)?(?:帮我)?(?:读一下|朗读|读|打开|看看|看一下|查看|看)(?:这封|刚才那封|当前这封)(?:邮件|信)?|(?i)(?:read|open|show) +this +(?:mail|email)""")
    private val englishRead = Regex("""(?:please +)?(?:read|open|show) +(?:the +)?(?:email |mail )?(\d{1,3})(?:st|nd|rd|th)?(?: email| mail)?""", RegexOption.IGNORE_CASE)

    /** One-based, exactly as shown. NimConnectors uses zero-based list offsets internally. */
    fun shouldReadMailOrdinal(text: String): Int? = direct(text)?.let(::readOrdinal)

    private fun readOrdinal(line: String): Int? {
        DirectToolIntent.ordinal(line)?.let { return it + 1 }
        englishRead.matchEntire(line)?.let { return it.groupValues[1].toIntOrNull()?.takeIf { n -> n > 0 } }
        val ref = line.takeIf { it.first().isLetter() && it.first().code < 128 } ?: return null
        return NimConnectors.follow(ref)?.takeUnless { it.reply }?.index?.plus(1)
    }

    private val replyZh = Regex(
        """(?:请)?(?:帮我)?(按画面|根据画面|按屏幕内容)?(?:起草)?回复?(第[0-9零一二三四五六七八九十百两]+封|这封)?(?:邮件|信)?""" +
            """(?:(?:[，,：: ]*(?:就说|说)|[，,：: ]+)(.+))?"""
    )
    private val replyEn = Regex(
        """(?:please +)?reply(?: +to)? +(?:the +)?(?:(first|second|third|fourth|fifth|sixth|seventh|eighth|ninth|tenth|\d{1,3}|this) +)?""" +
            """(?:email|mail)(?: +(\d{1,3}))?(?:(?: +saying +|[:,] *)(.+))?""", RegexOption.IGNORE_CASE
    )

    fun parseReplyDraft(text: String, cache: LiveCallSessionCache, visualContext: String?): LiveCallMailDraft? =
        direct(text)?.let { replySelection(it, cache, visualContext ?: cache.lastVisualObservation)?.first }

    private fun replySelection(line: String, cache: LiveCallSessionCache, image: String?): Pair<LiveCallMailDraft, AccountHeader>? {
        val zh = replyZh.matchEntire(line)
        val match = zh ?: replyEn.matchEntire(line) ?: return null
        val (first, second, content) = match.destructured
        val rows = cache.rows
        val last = cache.lastMailBody
        val index = when {
            zh != null && second.startsWith("第") -> NimConnectors.follow(second)?.index ?: return null
            zh == null && second.isNotBlank() && first.isNotBlank() -> return null
            zh == null && second.isNotBlank() -> second.toInt() - 1
            zh == null && first.isNotBlank() && !first.equals("this", true) ->
                first.toIntOrNull()?.minus(1) ?: NimConnectors.englishOrdinal(first) ?: return null
            else -> rows.indexOf(last?.first ?: rows.singleOrNull() ?: return null)
        }
        val row = rows.getOrNull(index) ?: return null
        if (row.account.paused || !row.header.key.belongsTo(row.account)) return null
        val address = row.replyOrigin(last?.takeIf { it.first === row }?.second)?.replyTo
            ?: MailDraft.addressFrom(row.header.from)
        val subject = callPreview(row.header.subject, 155)
        val body = mailContent(content, zh != null && first.isNotBlank(), image)
            ?: return null
        return LiveCallMailDraft(callPreview(address), if (subject.startsWith("Re:", true)) subject else "Re: $subject",
            body, index + 1, row.account.id) to row
    }

    private fun mailContent(content: String, useFrame: Boolean, image: String?): String? {
        if (!useFrame && !frame.containsMatchIn(content)) return callPreview(content)
        val seen = observation(image) ?: return null
        val body = if (content.isBlank() || frame.matches(content)) seen else "$content\n$seen"
        return callPreview(body).takeIf { it.length <= MailDraft.BODY_LIMIT }
    }

    private val composeTo = Regex(
        """(?:请)?(?:帮我)?(把看到的|把画面(?:内容)?|按画面|根据画面)?(?:发(?:送)?|写|起草|撰写)(?:一封)?邮件给 *""" +
            """([^ ，,：:]+?)(?:(?:[，,：: ]+(?:说)?|说)(.+))?""" +
            """|(?:please +)?(?:send|write|draft|compose) +(?:an? +)?email +to +([^ ,:]+)(?:(?: +saying +|[:,] *)(.+))?""",
        RegexOption.IGNORE_CASE
    )

    private fun compose(text: String, request: HomeMailRequest?, image: String?): LiveCallMailDraft? {
        val match = composeTo.matchEntire(text)
        val recipient: String
        val body: String
        if (match != null) {
            val (visual, cnTo, cnBody, enTo, enBody) = match.destructured
            recipient = cnTo.ifEmpty { enTo }
            if (!MailDraft.validAddress(recipient) && !recipient.matches(Regex("""[\p{L}·]{1,24}"""))) return null
            body = mailContent(cnBody.ifEmpty { enBody }, visual.isNotEmpty(), image) ?: return null
        } else {
            val mail = request?.takeUnless { it.invalid || it.invalidDraft }?.compose ?: return null
            recipient = mail.to.ifBlank { request.person }
            body = mailContent(mail.body.ifBlank { request.instruction }, false, image) ?: return null
        }
        if ('@' in body || '＠' in body || OutboundPrivacyGateway.redact(recipient).modified) return null
        val subject = if (body.isBlank()) "" else uiString(R.string.ui_call_letter)
        return LiveCallMailDraft(recipient, subject, body)
    }

    private fun AccountHeader.preview(index: Int, snippet: String = "") = LiveCallMailPreview(
        index, callPreview(header.subject, 140).ifBlank { uiString(R.string.ui_call_no_subject) },
        callPreview(header.from, 120), callPreview(header.date, 80), callPreview(snippet, 120),
        account.id, header.uid.toString()
    )

    private fun mailNotice(message: Int, kind: LiveCallToolKind = MAIL_READ) =
        card(kind, uiString(R.string.ui_call_mail), uiString(message))

    internal suspend fun listMail(cache: LiveCallSessionCache, request: HomeMailRequest,
        paused: Boolean, now: Long): LiveCallActionCard? {
        val generation = cache.beginList()
        if (paused) return pausedCard()
        val accounts = mailAccounts
        val selected = readSafely { accounts?.directory()?.accounts.orEmpty().filter {
            !it.paused && it.incoming == MailCheck.OK
        }.take(3) } ?: return mailNotice(R.string.ui_call_mail_failed)
        if (accounts == null || selected.isEmpty()) {
            return mailNotice(R.string.ui_call_link_mail, CONNECTOR_CONNECT)
        }
        val combined = readSafely { accounts.combined(selected) }
            ?: return mailNotice(R.string.ui_call_mail_failed)
        if (combined.unavailable.size == selected.size) return mailNotice(R.string.ui_call_mail_failed)
        val rows = (request.period?.let {
            combined.within(it, Instant.ofEpochMilli(now).atZone(zone).toLocalDate(), zone, request.filter)
        } ?: combined.matches(request.filter)).filter { !request.senderOnly || it.fromName(request.filter) }.take(10)
        if (!cache.publish(generation, rows)) return null
        val items = rows.mapIndexed { i, row -> row.preview(i + 1) }
        val summary = if (items.isEmpty()) uiString(R.string.ui_call_no_mail) else
            uiString(R.string.ui_call_mail_count, items.size, items.take(3).joinToString(" · ") { callSpeech(it.subject).take(32) })
        return card(MAIL_LIST, uiString(R.string.ui_call_mail), if (items.isEmpty()) summary else "", summary)
            .copy(mailRows = items, subtitle = if (combined.unavailable.isNotEmpty()) uiString(R.string.ui_call_partial) else "")
    }

    internal suspend fun loadBody(row: AccountHeader, cache: LiveCallSessionCache, paused: Boolean,
        remember: Boolean = true): MailBody? {
        val binding = cache.binding()
        if (readSafely { mailAccounts?.list()?.contains(row.account) } != true || !cache.matches(binding, row))
            return null
        cache.lastMailBody?.takeIf { it.first === row }?.let { return it.second }
        if (paused) return null
        val body = readSafely { mailAccounts?.body(row.account, row.header) } ?: return null
        return body.takeIf { !it.expired && it.check == MailCheck.OK &&
            if (remember) cache.select(row, it, binding) else cache.matches(binding, row) }
    }

    private suspend fun readMail(index: Int, cache: LiveCallSessionCache, paused: Boolean): LiveCallActionCard {
        val row = cache.rows.getOrNull(index - 1)
        cache.beginRead(row)
        if (row == null) return mailNotice(R.string.ui_call_list_first)
        val body = loadBody(row, cache, paused)
            ?: return if (paused) pausedCard() else mailNotice(R.string.ui_call_mail_failed)
        val excerpt = callPreview(body.text.orEmpty()).ifBlank { uiString(R.string.ui_call_no_body) }
        val item = row.preview(index, excerpt)
        return card(MAIL_READ, item.subject, excerpt, "${item.subject.take(40)} · $excerpt")
            .copy(subtitle = item.from, mailRows = listOf(item))
    }

    private suspend fun draftCard(draft: LiveCallMailDraft, cache: LiveCallSessionCache, row: AccountHeader? = null): LiveCallActionCard {
        val index = draft.replyIndex
        val origin = row?.replyOrigin(loadBody(row, cache, paused = false))
        val reviewed = if (origin == null) draft else draft.copy(to = callPreview(origin.replyTo))
        val review = card(MAIL_DRAFT, uiString(R.string.ui_call_draft), reviewed.body,
            uiString(R.string.ui_call_review_mail), confirm = true).copy(mailDraft = reviewed)
        if (row == null) return review
        if (index == null || !cache.bindReply(review.id, index, row)) return mailNotice(R.string.ui_call_list_first)
        return review.copy(mailRows = listOf(row.preview(index)))
    }

    private val visualRead = Regex("""(?:看看|描述|提取|读一下|识别)(?:当前)?(?:画面|屏幕|镜头)(?:上|里|中)?(?:的)?(?:内容|文字)?|你看到了什么|what do you see|read the screen""", RegexOption.IGNORE_CASE)
    private val agenda = Regex("""(?:查看|查|看看|还有什么|我还有什么|今天还有什么)?(?:待办|未完成待办|待跟进|跟进事项|任务清单)(?:与晨报|有哪些)?|pending tasks|tasks and morning brief""", RegexOption.IGNORE_CASE)
    private val homeRead = Regex("""(?:查看|看看|查一下|查询)?(?:智能家居|家居|设备)(?:状态|设备|有哪些)?|有哪些设备|smart home(?: status)?""", RegexOption.IGNORE_CASE)

    private suspend fun local(text: String, cmd: ConnectorCommand?, box: Mailbox,
        paused: Boolean, now: Long, cacheImage: String?): LiveCallActionCard? {
        val nodes = worldNodes()
        val skill = NimLocalSkill.parse(text, nodes, core?.world?.discovery?.value ?: DiscoveryState())
        val key = text.lowercase()
        val period = when (key) {
            "今日日程与空档", "今天的日程和空档", "today’s schedule and free time", "today's schedule and free time",
            "calendar", "日程", "日历" -> "今日日程"
            "空档", "找空档", "空闲时间", "find free time" -> "今天空档"
            else -> text
        }
        val window = NimConnectors.directWindow(period, Instant.ofEpochMilli(now).atZone(zone).toLocalDate(), zone)
        if (window != null) {
            val busy = readSafely { calendarSlots(window.start, window.end) }
            val result = when {
                window.schedule -> DayBrief.schedule(window, busy) + if (busy != null && period == "今日日程")
                    "\n" + window.copy(gapMinutes = 30).openings(busy, now) else ""
                window.gapMinutes > 0 -> window.openings(busy, now)
                busy == null -> uiString(R.string.ui_agenda_calendar_unavailable)
                busy.any { it.start < window.end && it.end > window.start } ->
                    uiString(R.string.ui_connector_calendar_calendar_conflict_check_before_replying)
                else -> uiString(R.string.ui_connector_calendar_no_busy_events_visible_calendars)
            }
            return card(CALENDAR_SLOTS, uiString(R.string.ui_call_calendar), result, command = text)
                .copy(subtitle = callPreview(window.label))
        }
        if (cmd == ConnectorCommand.MorningBrief || key in setOf("待办与晨报", "tasks and morning brief", "早报")) {
            val briefings = core?.letters?.briefings
            val morning = briefings?.state?.value
            val items = if (paused || briefings?.problem?.value != false) emptyList() else
                morning?.pending(now).orEmpty().filter { it.source in morning?.grants.orEmpty() }.map { it.label }
            val ranked = DayBriefRanker.rank(box, now, zone).map { it.detail }
            val lines = (items + ranked.ifEmpty { NimAgenda.pending(box.tasks).map { FollowupItem(it).title } })
                .distinct().take(6)
            return card(MORNING_BRIEF, uiString(R.string.ui_call_brief),
                lines.joinToString("\n").ifBlank { uiString(R.string.ui_brief_empty) }, command = text)
        }
        if (cmd == ConnectorCommand.ProactiveCheck || cmd == ConnectorCommand.WorkflowStatus ||
            key == "还剩什么" || key == "今天有哪些待办" ||
            NimAgenda.requested(text) || agenda.matches(text)) {
            val follow = connectorHub?.takeUnless { paused }?.let {
                NimFollowups.requested(it.proactive, box, now, zone)
            }.orEmpty()
            val lines = (follow.map { it.title } + NimAgenda.pending(box.tasks).map { FollowupItem(it).title })
                .distinct().take(8)
            return card(TASKS_AGENDA, uiString(R.string.ui_call_tasks),
                lines.joinToString("\n").ifBlank { uiString(R.string.ui_call_no_tasks) }, command = text)
        }
        if (skill is NimLocalSkill.Memory && skill.command == NimMemoryCommand.EXPLAIN ||
            key in setOf("记忆审计", "memory audit")) {
            val settings = core?.settings?.current()
            val audit = NimMemoryAudit.inspect(box.memory, settings?.letters ?: LetterAccess(),
                core?.memory?.profile?.value?.facts.orEmpty(),
                !paused && settings != null && CrossEntityLookup.permitted(settings, box.memory),
                box.currentGuidance())
            return card(MEMORY_AUDIT, uiString(R.string.ui_call_memory), NimMemoryAudit.formatExplanation(audit),
                uiString(R.string.ui_call_memory_count, audit.items.size, audit.pendingSuggestions.size))
        }
        if (skill is NimLocalSkill.Project && skill.command == ContinuityCommand.ProjectUpdates) {
            val changes = ProjectContinuity.evaluate(box).meaningfulChanges
            val summary = uiString(R.string.ui_call_change_count, changes.size)
            return card(PROJECT_UPDATES, uiString(R.string.ui_call_projects),
                (listOf(summary) + changes.map { "${it.title} · ${it.changeSummary}" }).joinToString("\n"))
        }
        val dryRun = (skill as? NimLocalSkill.Routine)?.command as? RoutineCommand.DryRun
        val routineQuery = dryRun?.query ?: Regex("""(?:dry run routine|preview routine|模拟运行例行任务|试运行例行任务) *(.*)""",
            RegexOption.IGNORE_CASE).matchEntire(text)?.groupValues?.get(1)
        if (routineQuery != null) {
            val target = NimRoutines.matchRoutine(box.routines, routineQuery)
            val report = target?.let {
                NimRoutines.dryRun(it, box, now, tier = effectiveRoutineTier(core?.settings?.current()?.letters),
                    boxPaused = paused, cloudRevoked = core?.letters?.tools?.isCloudRevoked() ?: true,
                    trustCurrent = core?.letters?.tools?.isRoutineTrustCurrent(it) == true,
                    sources = core?.letters?.briefings?.state?.value)
            }
            val body = report?.formatText() ?: uiString(R.string.ui_letters_commands_no_unique_match_say_manage)
            return card(ROUTINE_DRY_RUN, uiString(R.string.ui_call_routine), body, report?.summaryLine ?: body)
        }
        val note = (skill as? NimLocalSkill.Note)?.command
        if (note is NoteCommand.Append || note is NoteCommand.ExtractTodos) {
            if (paused || notes == null) return pausedCard(NOTES_SEARCH)
            val query = if (note is NoteCommand.Append) note.targetTitle else (note as NoteCommand.ExtractTodos).query
            val doc = withContext(Dispatchers.IO) {
                if (query.isBlank()) notes.activeDoc.value else {
                    val row = NoteContinuity.search(notes, query).singleOrNull { it.title == query }
                    row?.let { notes.previewNote(it.id) }?.takeIf { it.title == query && it.updatedAt == row.updatedAt }
                }
            } ?: return reviewInText(text)
            if (note is NoteCommand.Append) {
                val addition = mailContent(note.content, false, cacheImage) ?: return reviewInText(text)
                if (addition.isBlank() || callPreview(doc.title) != doc.title) return reviewInText(text)
                return card(NOTE_APPEND, uiString(R.string.ui_nim_note_bridge_append, doc.title), addition,
                    uiString(R.string.ui_call_review, uiString(R.string.ui_omni_note)), command = text, confirm = true)
                    .copy(noteAppend = LiveNoteAppend(doc.id, doc.updatedAt, addition))
            }
            val lines = NoteContinuity.extractUncheckedTodos(doc.content)
            return card(NOTES_SEARCH, doc.title, lines.joinToString("\n").ifBlank { uiString(R.string.ui_call_no_tasks) })
        }
        val search = note as? NoteCommand.Search
            ?: Regex("""(?:查|搜|找)(?:一下)?笔记 *[:：]? *(.{1,60})""").matchEntire(text)
                ?.let { NoteCommand.Search(it.groupValues[1]) }
        if (search != null || key in setOf("查笔记", "最近笔记", "查看笔记", "查看最近笔记", "recent notes", "show recent notes", "search notes")) {
            val hits = if (search == null) notes?.index?.value?.notes.orEmpty()
                .sortedByDescending { it.updatedAt }.take(5).map { it.title to it.preview }
            else notes?.let { NoteContinuity.search(it, search.query, limit = 5) }.orEmpty().map { it.title to it.preview }
            val body = hits.joinToString("\n\n") { (title, preview) -> "$title\n$preview" }
                .ifBlank { uiString(R.string.ui_call_no_notes) }
            return card(NOTES_SEARCH, uiString(R.string.ui_call_notes), body,
                hits.joinToString(" · ") { it.first }.ifBlank { body }, command = text)
        }
        if (skill is NimLocalSkill.HomeIssue) {
            return if (paused) pausedCard(SMART_HOME_READ) else card(SMART_HOME_READ, uiString(R.string.ui_call_home), skill.message)
        }
        val home = (skill as? NimLocalSkill.Home)?.command
        val title = uiString(R.string.ui_call_home)
        if (home is NimHome.Lights || home is NimHome.Device || home == NimHome.Missing) {
            if (paused) return pausedCard(SMART_HOME_READ)
            if (home == NimHome.Missing) return card(SMART_HOME_READ, title, NimHome.missingLightsNotice(text, nodes))
            if (home is NimHome.Lights && home.request.options.any { node ->
                    OutboundPrivacyGateway.redact(listOf(node.id, node.name, node.stateDisplayLabel()).joinToString("\n")).modified
                }) return null
            val detail = if (home is NimHome.Device) home.request.label else uiString(R.string.ui_call_choose_light)
            return card(SMART_HOME_CONTROL, title, detail, uiString(R.string.ui_call_review, title),
                command = text, confirm = true).copy(homeCommand = home)
        }
        if (home != null || homeRead.matches(text)) {
            val summary = uiString(R.string.ui_call_devices, nodes.size)
            val body = NimHome.describeDevices(nodes.take(8)).joinToString("\n").ifBlank { summary }
            return card(SMART_HOME_READ, title, body, "$summary $body", command = text)
        }
        val phone = PhoneAction.parse(text, now, zone)
        if (phone != null) {
            if (paused) return pausedCard()
            // A redacted phone destination would not be the destination the user reviewed.
            if (OutboundPrivacyGateway.redact(phone.detail).modified) return null
            return card(PHONE_ACTION, phone.label, phone.detail, uiString(R.string.ui_call_review, phone.label),
                command = text, confirm = true).copy(phoneAction = phone)
        }
        val item = Regex("""(?:请)?(?:帮我)?(?:记待办|加到清单|新增待办) *[:：]? *(.+)""").matchEntire(text)
        val task = item?.let { NimErrand(TaskKind.CHECKLIST, it.groupValues[1]) } ?: NimErrand.from(text, now, zone)
        if (task != null) {
            if (paused) return pausedCard(TASKS_AGENDA)
            val proposal = task.proposal(now)
            if (proposal == null || task.repeat != 0 || callPreview(proposal.goal) != proposal.goal)
                return reviewInText(text)
            val label = uiString(R.string.ui_call_tasks)
            return card(TASK_CREATE, label, proposal.goal, uiString(R.string.ui_call_review, label),
                command = text, confirm = true).copy(errand = task)
        }
        // Limit the legacy cue matcher to whole requests. Never dispatch its foreground handoff.
        if (notes != null && Regex("""(?:请)?(?:帮我)?(?:记待办|加到清单|新增待办|提醒我) *.+""").matches(text)) {
            val loop = LiveFiveLoopBridge.route(text, paused, notes, box.tasks, nodes) ?: return null
            if (paused) return pausedCard(TASKS_AGENDA)
            if (loop is LiveFiveLoopAction.ForegroundConfirm) {
                return card(TASKS_AGENDA, uiString(R.string.ui_call_tasks), uiString(R.string.ui_call_text_review),
                    command = loop.promptCommand, confirm = true)
            }
        }
        return null
    }
}
