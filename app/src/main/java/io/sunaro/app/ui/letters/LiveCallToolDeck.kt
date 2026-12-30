// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.connectors.HubApp
import io.sunaro.app.core.connectors.NimHome
import io.sunaro.app.core.mail.*
import io.sunaro.app.core.privacy.OutboundPrivacyGateway
import io.sunaro.app.core.voice.*
import io.sunaro.app.core.voice.LiveCallToolKind.*
import io.sunaro.app.ui.home.LightChoices
import io.sunaro.app.ui.mail.MailAccountScreen
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.uiString
import kotlinx.coroutines.*

private val Amber = Color(0xFFFFCF8D)
private val Ink = Color(0xFF191714)
private val Paper = Color(0xFFFFF8EF)
private val Quiet = Color(0xFFCEC6BB)
private val DeckColors = darkColorScheme(
    primary = Amber, onPrimary = Ink, secondary = Paper, onSecondary = Ink,
    secondaryContainer = Color(0xFF42382D), onSecondaryContainer = Amber,
    surface = Ink, onSurface = Paper, onSurfaceVariant = Quiet, outline = Color(0xFF928A80),
    surfaceContainer = Color(0xFF282624), surfaceContainerHigh = Color(0xFF312E2A)
)
private val glass = RoundedCornerShape(26.dp)

@Composable
private fun CallTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = DeckColors) {
        CompositionLocalProvider(LocalContentColor provides Paper, content = content)
    }
}

private fun Modifier.obsidian() = clip(glass)
    .background(Brush.linearGradient(listOf(Color(0xF334302C), Color(0xF0131314), Color(0xF51E1B18))))
    .border(1.dp, Brush.linearGradient(listOf(Amber.copy(alpha = .48f), Color.White.copy(alpha = .08f),
        Amber.copy(alpha = .18f))), glass)

private fun LiveCallToolKind.icon() = when (this) {
    MAIL_LIST, MAIL_READ, MAIL_DRAFT -> SunaroIcons.Envelope
    WORKSPACE_READ, WORKSPACE_WRITE -> SunaroIcons.Chat
    CALENDAR_SLOTS, TASKS_AGENDA, TASK_CREATE, ROUTINE_DRY_RUN -> SunaroIcons.Plans
    SMART_HOME_READ, SMART_HOME_CONTROL -> SunaroIcons.Home
    NOTES_SEARCH, NOTE_APPEND -> SunaroIcons.Note
    MORNING_BRIEF -> SunaroIcons.Sun
    MEMORY_AUDIT -> SunaroIcons.Memory
    PROJECT_UPDATES -> SunaroIcons.Folder
    PHONE_ACTION -> SunaroIcons.Device
    VISION_EXTRACT -> SunaroIcons.Camera
    else -> SunaroIcons.Link
}

@Composable
private fun DeckChip(label: Int, enabled: Boolean = true, action: () -> Unit) {
    FilledTonalButton(action, Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
        enabled = enabled, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
        Text(stringResource(label))
    }
}

/** A new turn gets a new editor, scroll position and foreground authority. No saveable drafts. */
@Composable
internal fun LiveCallCardOverlay(
    vm: SunaroViewModel,
    card: LiveCallActionCard,
    mailAccounts: MailAccounts,
    cache: LiveCallSessionCache,
    onDismiss: () -> Unit,
    onTrigger: (String) -> Unit,
    onEditInText: (String) -> Unit,
    onSpokenFeedback: (String) -> Unit,
    modifier: Modifier = Modifier
) = key(card.id) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val letters = vm.core.letters
    val box by letters.state.collectAsStateWithLifecycle()
    val revision = remember { box.pauseRevision }
    val scope = rememberCoroutineScope()
    var closed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var receipt by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf(card.mailDraft) }
    val workspace = remember { card.workspaceProposal?.let { WorkspaceWriteState(it, scope) } }
    val context = LocalContext.current
    val window = LocalWindowInfo.current
    fun active() = !closed && window.isWindowFocused &&
        lifecycle.currentStateFlow.value == Lifecycle.State.RESUMED && letters.canAct(revision)
    fun clear() {
        closed = true
        draft = null
        workspace?.clear()
    }
    fun close() {
        clear()
        onDismiss()
    }
    fun feedback(raw: String) {
        if (closed) return
        receipt = callPreview(raw)
        onSpokenFeedback(callSpeech(raw))
    }
    fun perform(failure: Int, action: suspend () -> String) {
        if (busy || receipt != null || !active()) return
        busy = true
        scope.launch {
            try {
                val message = if (active()) action() else uiString(R.string.ui_call_paused)
                ensureActive()
                draft = null
                feedback(message)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                draft = null
                feedback(uiString(failure))
            } finally {
                busy = false
            }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { close() }
    DisposableEffect(Unit) { onDispose { clear() } }
    val protected = card.requiresConfirmation || card.needsConnection
    val blocked = protected && (box.paused || box.pauseRevision != revision || !letters.canAct(revision))
    LaunchedEffect(blocked) {
        if (blocked) {
            workspace?.clear()
            draft = null
            feedback(uiString(R.string.ui_call_paused))
        }
    }
    if (!closed) CallTheme {
        Column(modifier.widthIn(max = 560.dp).fillMaxWidth().imePadding().obsidian()
            .verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(13.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(40.dp).background(Amber.copy(alpha = .11f), RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center) { SunaroIcon(card.kind.icon(), null, tint = Amber) }
                Column(Modifier.weight(1f)) {
                    val badge = when {
                        protected -> R.string.ui_call_verify
                        else -> R.string.ui_call_read_only
                    }
                    Text(stringResource(badge), color = Amber, style = MaterialTheme.typography.labelMedium)
                    Text(card.title, color = Paper, style = MaterialTheme.typography.titleMedium)
                }
                IconButton(::close, Modifier.size(48.dp), enabled = !busy && workspace?.job == null) {
                    SunaroIcon(SunaroIcons.Close, stringResource(R.string.action_close), tint = Quiet)
                }
            }
            HorizontalDivider(color = Color.White.copy(alpha = .11f))
            if (card.subtitle.isNotBlank()) Text(card.subtitle, color = Quiet, style = MaterialTheme.typography.bodySmall)
            val message = receipt
            if (message != null || blocked) {
                Text(message ?: stringResource(R.string.ui_call_paused), color = Amber)
                return@Column
            }
            if (card.body.isNotBlank() && card.kind != MAIL_DRAFT && card.kind != WORKSPACE_WRITE) {
                Text(card.body, color = Paper, style = MaterialTheme.typography.bodyLarge)
            }
            when (card.kind) {
                MAIL_LIST -> MailRows(card.mailRows, cache, onTrigger)
                MAIL_READ -> card.mailRows.singleOrNull()?.let { row ->
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DeckChip(R.string.ui_call_read) { onSpokenFeedback(callSpeech(card.spokenSummary)) }
                        DeckChip(R.string.ui_call_draft_reply) {
                            if (row.current(cache)) onTrigger(uiString(R.string.ui_call_reply_n, row.index))
                        }
                    }
                }
                MAIL_DRAFT -> draft?.let { edit ->
                    CallMailEditor(edit, card.id, mailAccounts, cache, busy,
                        change = { draft = it }) { account, mail, row, origin ->
                        if (draft == edit) perform(R.string.ui_call_unknown) {
                            val delivery = sendCallMail(mailAccounts, account, mail, row, origin) {
                                active() && draft == edit && (edit.replyIndex == null ||
                                    row != null && cache.replyRow(card.id) === row)
                            }
                            uiString(when (delivery) {
                                Delivery.ACCEPTED, Delivery.CHECKED_SENT -> R.string.ui_call_accepted
                                Delivery.UNKNOWN -> R.string.ui_call_unknown
                                else -> R.string.ui_call_failed
                            })
                        }
                    }
                }
                WORKSPACE_WRITE -> if (workspace != null) {
                    val app = HubApp.entries.single { it.oauthId == workspace.providerId }
                    if (!vm.core.connectorHub.oauth.snapshot(workspace.providerId).connected) {
                        Text(stringResource(R.string.ui_call_work_again), color = Quiet)
                        ConnectInCall(vm, workspace.providerId, setOf(workspace.requiredApprovalActionId),
                            ::active, onSpokenFeedback)
                    } else {
                        WorkspaceWriteCard(vm, app, workspace, ::close)
                        LaunchedEffect(workspace.resourceId, workspace.error) {
                            if (workspace.resourceId != null) feedback(uiString(R.string.ui_call_receipt))
                            else workspace.error?.let { onSpokenFeedback(callSpeech(uiString(it))) }
                        }
                    }
                }
                CONNECTOR_CONNECT -> if (card.providerId != null) {
                    ConnectInCall(vm, card.providerId, emptySet(), ::active, onSpokenFeedback)
                } else {
                    MailSetupInCall(vm, mailAccounts, ::active)
                }
                SMART_HOME_CONTROL -> when (val command = card.homeCommand) {
                    is NimHome.Lights -> {
                        val nodes by vm.worldNodes.collectAsStateWithLifecycle()
                        val discovery by vm.discovery.collectAsStateWithLifecycle()
                        LightChoices(command.request, nodes, discovery.loading || busy,
                            connect = { onEditInText(uiString(R.string.ui_call_home)) }) { node, _ ->
                            if (node == null) close() else perform(R.string.ui_call_control_unknown) {
                                vm.core.controlDispatcher.confirmLamp(command.request, node)
                            }
                        }
                    }
                    is NimHome.Device -> DeckChip(R.string.ui_call_confirm_control, !busy) {
                        perform(R.string.ui_call_control_unknown) { vm.core.controlDispatcher.confirm(command.request) }
                    }
                    else -> Unit
                }
                NOTE_APPEND -> card.noteAppend?.let { note ->
                    DeckChip(R.string.ui_nim_note_bridge_confirm_append, !busy) {
                        perform(R.string.ui_omni_retry) {
                            val updated = withContext(Dispatchers.IO) {
                                if (active()) vm.core.notes.appendReviewed(note.id, note.updatedAt, note.addition) else null
                            }
                            if (updated == null) uiString(R.string.ui_nim_note_bridge_note_changed_write_failed_original)
                            else uiString(R.string.ui_nim_note_bridge_added_undo_notebook, updated.title)
                        }
                    }
                }
                TASK_CREATE -> card.errand?.let { task ->
                    task.whenAt?.let { Text(errandTime(it), color = Amber) }
                    DeckChip(R.string.ui_vision_conversions_confirm_save, !busy) {
                        perform(R.string.ui_omni_retry) {
                            if (letters.tasks.createErrand(task)) uiString(R.string.ui_call_receipt)
                            else uiString(R.string.ui_omni_retry)
                        }
                    }
                }
                PHONE_ACTION -> card.phoneAction?.let { action ->
                    DeckChip(R.string.ui_call_phone, !busy) {
                        if (active() && receipt == null) feedback(action.open(context::startActivity).message)
                    }
                }
                else -> {
                    if (card.kind == NOTES_SEARCH) SearchNotesInCall(onTrigger)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        DeckChip(R.string.ui_call_read) { onSpokenFeedback(callSpeech(card.spokenSummary)) }
                        if (!card.requiresConfirmation && card.pendingCommand != null) {
                            DeckChip(R.string.ui_call_refresh) { onTrigger(card.pendingCommand) }
                        }
                    }
                }
            }
            if (busy || workspace?.job != null) LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick = {
                val mail = draft
                val content = when {
                    mail != null -> uiString(R.string.ui_call_edit_mail, mail.to, mail.subject, mail.body)
                    workspace?.draft != null -> workspace.draft?.let {
                        uiString(R.string.ui_call_edit_workspace, card.title, it.target, it.content)
                    }.orEmpty()
                    else -> card.pendingCommand ?: card.body.ifBlank { card.title }
                }
                onEditInText(callPreview(content))
            }, enabled = !busy && workspace?.job == null, modifier = Modifier.heightIn(min = 48.dp)) {
                SunaroIcon(SunaroIcons.Keyboard, null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.ui_call_edit))
            }
        }
    }
}

@Composable
private fun MailSetupInCall(vm: SunaroViewModel, accounts: MailAccounts, active: () -> Boolean) {
    var setup by remember { mutableStateOf(false) }
    BackHandler(setup) { setup = false }
    DeckChip(if (setup) R.string.action_close else R.string.ui_call_mail_settings) {
        if (active()) setup = !setup
    }
    if (setup) Box(Modifier.fillMaxWidth().heightIn(max = 420.dp)) {
        MailAccountScreen(accounts, vm.core.letters)
    }
}

@Composable
private fun ConnectInCall(vm: SunaroViewModel, id: String, approvals: Set<String>,
    active: () -> Boolean, speak: (String) -> Unit) {
    val browser = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    var launching by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    DeckChip(R.string.ui_call_connect_now, !launching) {
        if (!launching && active()) {
            launching = true
            scope.launch {
                try {
                    val issue = launchConnectorAuthorization(vm.core.connectorHub, id, approvals) { url ->
                        check(active())
                        browser.openUri(url)
                    }
                    error = issue?.let { callPreview(it) }
                    if (issue != null) speak(callSpeech(issue))
                } finally {
                    launching = false
                }
            }
        }
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
}

@Composable
private fun SearchNotesInCall(trigger: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    OutlinedTextField(query, { if (it.length <= 60) query = it }, Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.ui_call_search_notes)) }, singleLine = true)
    DeckChip(R.string.ui_call_search_notes, query.isNotBlank()) {
        trigger(uiString(R.string.ui_call_notes_query, callPreview(query)))
    }
}

private fun LiveCallMailPreview.current(cache: LiveCallSessionCache): Boolean {
    val row = cache.rows.getOrNull(index - 1) ?: return false
    return row.account.id == accountId && row.header.uid.toString() == headerUid
}

@Composable
private fun MailRows(rows: List<LiveCallMailPreview>, cache: LiveCallSessionCache, trigger: (String) -> Unit) {
    rows.forEach { item ->
        fun request(prompt: Int) {
            if (item.current(cache)) trigger(uiString(prompt, item.index))
        }
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(Color.White.copy(alpha = .055f))
            .clickable(role = Role.Button) { request(R.string.ui_call_read_n) }.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("${item.index}  ·  ${item.subject}", color = Paper, style = MaterialTheme.typography.titleSmall)
            Text(item.from, color = Quiet, style = MaterialTheme.typography.bodyMedium)
            Text(item.date, color = Quiet, style = MaterialTheme.typography.labelSmall)
            if (item.snippet.isNotBlank()) Text(item.snippet, color = Quiet)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DeckChip(R.string.ui_call_read) { request(R.string.ui_call_read_n) }
                DeckChip(R.string.ui_call_reply) { request(R.string.ui_call_reply_n) }
            }
        }
    }
}

@Composable
private fun CallMailEditor(
    edit: LiveCallMailDraft, cardId: String, accounts: MailAccounts, cache: LiveCallSessionCache,
    busy: Boolean, change: (LiveCallMailDraft) -> Unit,
    send: (MailAccount, MailDraft, AccountHeader?, ReplyOrigin?) -> Unit
) {
    var senders by remember { mutableStateOf<List<MailAccount>?>(null) }
    var selected by remember { mutableStateOf<MailAccount?>(null) }
    val row = remember { cache.replyRow(cardId) }
    val origin = remember { row?.replyOrigin(cache.lastMailBody?.takeIf { it.first === row }?.second) }
    LaunchedEffect(accounts) {
        val available = try {
            accounts.directory().accounts.filter { !it.paused && it.outgoing == MailCheck.OK &&
                (edit.accountId == null || it.id == edit.accountId) && (row == null || row.account == it) }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            emptyList()
        }
        senders = available
        selected = available.singleOrNull()
    }
    Text(stringResource(R.string.ui_call_from), color = Quiet, style = MaterialTheme.typography.labelMedium)
    if (senders?.isEmpty() == true) Text(stringResource(R.string.ui_call_link_mail), color = Amber)
    senders.orEmpty().forEach { account ->
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(enabled = !busy,
            role = Role.RadioButton) { selected = account }, verticalAlignment = Alignment.CenterVertically) {
            RadioButton(account == selected, onClick = null, enabled = !busy)
            Spacer(Modifier.width(10.dp))
            Text(callPreview(account.address), color = Paper)
        }
    }
    OutlinedTextField(edit.to, { if (it.length <= 254) change(edit.copy(to = it)) },
        Modifier.fillMaxWidth(), enabled = !busy, singleLine = true, label = { Text(stringResource(R.string.ui_call_to)) })
    OutlinedTextField(edit.subject, { if (it.length <= MailDraft.SUBJECT_LIMIT) change(edit.copy(subject = it)) },
        Modifier.fillMaxWidth(), enabled = !busy, singleLine = true, label = { Text(stringResource(R.string.ui_call_subject)) })
    OutlinedTextField(edit.body, { if (it.length <= MailDraft.BODY_LIMIT) change(edit.copy(body = it)) },
        Modifier.fillMaxWidth(), enabled = !busy, minLines = 3, maxLines = 8, label = { Text(stringResource(R.string.ui_call_body)) })
    val mail = MailDraft(edit.to, edit.subject, edit.body)
    val safe = remember(edit) { mail.safeForCall() }
    val verified = edit.replyIndex == null || (row != null && origin?.replyTo == edit.to && row.account == selected)
    if (!verified) Text(stringResource(R.string.ui_call_reply_changed), color = Amber)
    if (!safe) Text(stringResource(R.string.ui_call_protected), color = Amber)
    Button(onClick = { selected?.let { send(it, mail, row, origin) } },
        enabled = !busy && selected != null && safe && verified && mail.validTo && mail.validSubject &&
            mail.validBody && mail.body.isNotBlank(),
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp)) {
        SunaroIcon(SunaroIcons.ArrowUp, null)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.ui_call_confirm_send))
    }
}

private fun MailDraft.safeForCall() =
    listOf(to, subject, body).none { OutboundPrivacyGateway.redact(it).modified ||
        MailIntake.blocked(it) == MailBlock.SENSITIVE }

/** The only entry point for the send button. Never overwrite another draft or detach a reply. */
internal suspend fun sendCallMail(
    accounts: MailAccounts, account: MailAccount, mail: MailDraft, row: AccountHeader?, origin: ReplyOrigin?,
    allowed: () -> Boolean
): Delivery? {
    if (!allowed() || !mail.safeForCall() || mail.body.isBlank() || !mail.validTo ||
        !mail.validSubject || !mail.validBody || mail.multiple || mail.attachment != null) return null
    if (row != null || origin != null) {
        if (row == null || origin == null || row.account != account || mail.to != origin.replyTo) return null
        return accounts.submitReply(row, origin, mail, allowed)
    }
    val before = accounts.draft(account) ?: return null
    if (!allowed() || before.raw != null && !before.completedSend) return null
    val saved = accounts.saveLetter(account, before, mail, allowed) ?: return null
    if (!allowed()) return null
    return accounts.sendConfirmed(account, saved, allowed)
}

@Composable
internal fun LiveCallToolDrawer(onDismiss: () -> Unit, onSelectCommand: (String) -> Unit) {
    val commands = remember { LiveCallCapabilityRouter().quickCapabilities() }
    val icons = listOf(SunaroIcons.Envelope, SunaroIcons.Chat, SunaroIcons.Check, SunaroIcons.Plans,
        SunaroIcons.Sun, SunaroIcons.Note, SunaroIcons.Home, SunaroIcons.Link)
    // Stay in the call window: a modal dialog would take focus away from the foreground mic.
    BackHandler(onBack = onDismiss)
    CallTheme {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = .45f))
                .clickable(onClickLabel = stringResource(R.string.action_close), onClick = onDismiss))
            Column(Modifier.safeDrawingPadding().widthIn(max = 560.dp).fillMaxWidth().padding(10.dp)
                .obsidian().verticalScroll(rememberScrollState()).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.align(Alignment.CenterHorizontally).size(36.dp, 4.dp)
                    .background(Quiet.copy(alpha = .45f), RoundedCornerShape(50)))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.ui_call_tools), Modifier.weight(1f),
                        color = Paper, style = MaterialTheme.typography.titleLarge)
                    IconButton(onDismiss, Modifier.size(48.dp)) {
                        SunaroIcon(SunaroIcons.Close, stringResource(R.string.action_close), tint = Quiet)
                    }
                }
                Text(stringResource(R.string.ui_call_tools_hint), color = Quiet, style = MaterialTheme.typography.bodyMedium)
                commands.forEachIndexed { index, (label, prompt) ->
                    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).clip(RoundedCornerShape(16.dp))
                        .background(Color.White.copy(alpha = .06f)).clickable(role = Role.Button) {
                            onDismiss()
                            onSelectCommand(prompt)
                        }.padding(horizontal = 15.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        SunaroIcon(icons[index], null, tint = Amber)
                        Text(label, Modifier.weight(1f), color = Paper, style = MaterialTheme.typography.titleSmall)
                        SunaroIcon(SunaroIcons.ChevronRight, null, tint = Quiet, size = 16.dp)
                    }
                }
            }
        }
    }
}
