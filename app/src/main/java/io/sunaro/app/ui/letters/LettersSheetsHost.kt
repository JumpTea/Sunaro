// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import androidx.compose.ui.res.stringResource
import io.sunaro.app.core.mail.localResult
import io.sunaro.app.core.connectors.NimHome
import io.sunaro.app.core.mail.HomeMailRequest
import kotlinx.coroutines.Job
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.panels.*
import io.sunaro.app.ui.settings.ProfileBaseEditor
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.ConversationAction
import io.sunaro.app.ui.theme.*
import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.profile.UserProfileBase
import io.sunaro.app.core.world.PhysicalNode
import io.sunaro.app.core.world.DiscoveryState

/** Only the unsubmitted text and its skill provenance follow Nim between pages. */
internal class NimDraft {
    private var input by mutableStateOf("")
    var protectedInput by mutableStateOf(false)
    var draft: String
        get() = input
        set(value) = composeDraft(value, false)
    var skillDraft by mutableStateOf(false)
        private set
    fun composeDraft(value: String, skill: Boolean = skillDraft) {
        input = value
        skillDraft = skill && value.isNotBlank()
    }

    fun clearProtected() {
        if (protectedInput) draft = ""
        protectedInput = false
    }
}

/** Unkeyed UI state shared by the composer and its panels. Keyed grants stay in LettersScreen. */
internal class LettersPanels(private val composer: NimDraft = NimDraft()) {
    var options by mutableStateOf(false)
    var memories by mutableStateOf(false)
    var showRoutines by mutableStateOf(false)
    var showMorning by mutableStateOf(false)
    var noteDialog by mutableStateOf<NimNoteDialog?>(null)
    var editingProfile by mutableStateOf(false)
    var project by mutableStateOf<String?>(null)
    var seed by mutableStateOf("")
    var offer by mutableStateOf<ResearchOffer?>(null)
    var activity by mutableStateOf<String?>(null)
    var confirm by mutableStateOf(false)
    var draft: String
        get() = composer.draft
        set(value) { composer.draft = value }
    val skillDraft get() = composer.skillDraft
    fun composeDraft(value: String, skill: Boolean = skillDraft) = composer.composeDraft(value, skill)
    fun tryInChat(prompt: String, skill: Boolean = false) {
        if (!discover || draft.isNotBlank()) return
        composeDraft(prompt, skill)
        discover = false
    }
    var voiceMenu by mutableStateOf(false)
    var dictate by mutableStateOf(false)
        private set
    private var fromVoiceMessage = false
    var protectedInput: Boolean
        get() = composer.protectedInput
        set(value) { composer.protectedInput = value }
    var inlineDictation by mutableStateOf(false)

    fun beginDictation(fromVoiceMessage: Boolean = false) {
        tools = false
        voiceMenu = false
        this.fromVoiceMessage = fromVoiceMessage
        inlineDictation = draft.isEmpty() && !fromVoiceMessage
        dictate = !inlineDictation
    }

    fun dismissDictation() {
        dictate = false
        inlineDictation = false
        fromVoiceMessage = false
    }

    fun confirmDictation(session: DictationDraft, words: String, connectorActive: Boolean): Boolean {
        if (!dictate) return false
        val amended = session.confirm(draft, words) ?: return false
        composeDraft(amended)
        protectedInput = protectedInput || connectorActive || fromVoiceMessage
        dismissDictation()
        return true
    }

    var homeWorking by mutableStateOf<Job?>(null)
    var tools by mutableStateOf(false)
    var agenda by mutableStateOf(false)
    var sourceDraft by mutableStateOf<String?>(null)
    var center by mutableStateOf(false)
    var discover by mutableStateOf(false)
    var conversation by mutableStateOf(false)
    var collapsed by mutableStateOf(false)
    var manageMail by mutableStateOf(false)
    var requestedNimVideo by mutableStateOf(false)
    var drawer by mutableStateOf(false)

    fun openDestination(action: ConversationAction) {
        drawer = action == ConversationAction.DRAWER
        when (action) {
            ConversationAction.DRAWER -> Unit
            ConversationAction.ACTIVITY -> activity = ""
            ConversationAction.PROJECTS -> project = ""
            ConversationAction.VOICE, ConversationAction.VIDEO -> {
                collapsed = false
                requestedNimVideo = action == ConversationAction.VIDEO
                conversation = true
            }
        }
    }

    val coversTimeline: Boolean
        get() = drawer || voiceMenu || dictate || manageMail || center || conversation || options || confirm || memories || agenda ||
            showMorning || showRoutines || noteDialog != null || editingProfile ||
            project != null || activity != null || tools
}

@Composable
internal fun LettersPanels.ProfileAndProjectPanels(
    vm: SunaroViewModel, box: Mailbox, config: LetterAccess, target: LetterTarget?,
    settings: CoreSettings, profileBase: UserProfileBase
) {
    val service = vm.core.letters
    val briefs = service.briefings
    if (showMorning && briefs != null) MorningPanel(service, briefs, config, vm.core.mailAccounts) { showMorning = false }
    if (editingProfile) ProfileBaseEditor(vm.core.profileBase) { editingProfile = false }
    else if (memories) {
        val profile by vm.core.memory.profile.collectAsStateWithLifecycle()
        MemoryPanel(service, box.memory, config, target,
            if (CrossEntityLookup.permitted(settings, box.memory)) profile.facts.filter(PartnerMemory::eligible) else emptyList(),
            CrossEntityLookup.permitted(settings, box.memory), { memories = false; options = true },
            profileBase = profileBase,
            onEditProfileBase = { editingProfile = true },
            behavior = {
                io.sunaro.app.ui.settings.BehaviorAndMemorySection(vm, startWithNim = true,
                    editProfile = { editingProfile = true })
            },
            onExportReport = { report -> vm.core.notes.importDraft(uiString(R.string.ui_letters_sheets_host_memory_privacy_report), report) }
        ) { memories = false }
    }
    project?.let { TaskActivity(vm, it, seed, offer) { project = null; seed = ""; offer = null } }
    activity?.let { id ->
        ActivityPanel(service, box, id, { activity = null; options = true }, { activity = null }) {
            activity = null
            project = it
        }
    }
}

@Composable
internal fun LettersPanels.RoutineAndNoteDialogs(
    vm: SunaroViewModel, connector: ConnectorChat, box: Mailbox,
    feedbackState: MutableState<ConnectorChat.Turn?>, onOpenNotebook: () -> Unit
) {
    val service = vm.core.letters
    var feedback by feedbackState
    if (showRoutines) RoutinePanel(vm, onHandoffStep = { cmd ->
        showRoutines = false
        draft = cmd
        protectedInput = false
        feedback = ConnectorChat.Turn(uiString(R.string.ui_connected_apps_routines), uiString(R.string.ui_letters_sheets_host_steps_awaiting_confirmation_are_composer), System.currentTimeMillis())
    }) { showRoutines = false }
    noteDialog?.let { currentNoteDialog ->
        NimNoteDialogHost(
            dialog = currentNoteDialog,
            notes = vm.core.notes,
            tasks = service.tasks,
            paused = box.paused,
            onDismiss = { noteDialog = null },
            onReplace = { noteDialog = it },
            onFeedback = { answer ->
                feedback = ConnectorChat.Turn(uiString(R.string.ui_letters_sheets_host_note), answer, System.currentTimeMillis())
            },
            onOpenNotebook = onOpenNotebook,
            onFindSlotAfterSave = if (!box.paused) {
                { connector.accept("给待办找明天下午半小时的空档", null) }
            } else null
        )
    }
}

@Composable
internal fun LettersPanels.ErrandDialog(
    service: LetterBox, box: Mailbox, config: LetterAccess, errandState: MutableState<NimErrand?>
) {
    var errand by errandState
    val unavailable = box.paused || box.tasks.size >= 24
    errand?.let { pending ->
        ErrandSheet(service.tasks, pending, config.notify, unavailable, dismiss = { errand = null }) {
            if (draft == sourceDraft) draft = ""
            errand = null
        }
    }
}

internal class LettersSheetActions(
    val calendarHandoff: CalendarHandoff,
    val startApp: (String) -> Unit,
    private val startErrand: (NimErrand, Boolean) -> Unit
) {
    fun quick(value: NimErrand, fromDraft: Boolean = false) = startErrand(value, fromDraft)
}

@Composable
internal fun LettersPanels.lettersSheetsHost(
    vm: SunaroViewModel, connector: ConnectorChat, commands: LettersCommands,
    boxState: State<Mailbox>, config: LetterAccess, target: LetterTarget?, connected: Boolean,
    errandState: MutableState<NimErrand?>, feedbackState: MutableState<ConnectorChat.Turn?>,
    manageHomeState: MutableState<Boolean>, devicesState: State<List<PhysicalNode>>,
    discoveryState: State<DiscoveryState>, canRead: Boolean, canStart: Boolean,
    tap: () -> Unit, voices: VoiceMessages, actions: NimMessageActions, temporary: Boolean,
    attach: ((io.sunaro.app.ui.components.AttachmentAction) -> Unit)?, pickPhoto: () -> Unit
): LettersSheetActions {
    val service = vm.core.letters
    val briefs = service.briefings
    val box by boxState
    var errand by errandState
    var feedback by feedbackState
    var manageHome by manageHomeState
    val devices by devicesState
    val discovery by discoveryState
    val unavailable = box.paused || box.tasks.size >= 24
    val focus = LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    fun openProject(text: String?) {
        tap()
        focus.clearFocus()
        tools = false
        offer = null
        val create = text != null && !box.paused && box.tasks.size < 24
        seed = if (create) text.orEmpty() else ""
        project = if (create) "new" else ""
    }
    fun quick(value: NimErrand, fromDraft: Boolean = false) {
        focus.clearFocus()
        tools = false
        sourceDraft = draft.takeIf { fromDraft }
        if (unavailable) project = "" else errand = value
    }
    fun startApp(text: String) {
        if (text == "管理例行任务") {
            discover = false
            showRoutines = true
            return
        }
        if (text == "管理智能家居") {
            discover = false
            manageHome = true
            return
        }
        if (!canRead || connector.blockedByPause(text, HomeMailRequest.nim(text))) return
        tap()
        discover = false
        focus.clearFocus()
        keyboard?.hide()
        feedback = null
        if (text == "选择照片") {
            pickPhoto()
        } else connector.accept(text, HomeMailRequest.nim(text)) { action ->
            action.localResult(service.state.value) { NimHome.describeDevices(vm.worldNodes.value) }
        }
    }
    val worldCfg by vm.worldConfig.collectAsStateWithLifecycle()
    if (discover) {
        val noteIndex by vm.core.notes.index.collectAsStateWithLifecycle()
        ConnectedApps(vm, connector, canStart, { discover = false }, ::startApp,
            { tryInChat(it) }, { discover = false; center = true },
            skill = { tryInChat(it, skill = true) },
            settings = { discover = false; options = true },
            homeEnabled = worldCfg.homeAssistant.enabled, homeNodes = devices, homeDiscovery = discovery,
            noteCount = noteIndex.notes.size, pendingTaskCount = NimAgenda.pending(box.tasks).size,
            paused = box.paused, canRead = canRead, onReconcileSync = commands::runSyncReconcile,
            onMorning = if (briefs == null) null else { { discover = false; showMorning = true } })
    }
    if (voiceMenu) VoiceMessageSheet({ voiceMenu = false }, {
        beginDictation(fromVoiceMessage = true)
    }) { clip ->
        voiceMenu = false
        if (voices.clips.size >= 12) voices.remove(voices.clips.first())
        voices.clips.add(clip)
    }
    if (dictate) NimDictationSheet(draft, ::dismissDictation) { session, words ->
        confirmDictation(session, words, connector.active)
    }
    fun closeManageMail() {
        if (!manageMail) return
        manageMail = false
        connector.disarmHandoff()
        connector.resumeMailbox()
    }
    PhoneLaunch(connector) { manageMail = true }
    val calendarHandoff = rememberCalendarHandoff()
    if (manageMail) androidx.compose.ui.window.Dialog({ closeManageMail() },
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        io.sunaro.app.ui.mail.MailAssistant(vm, accountsOnly = true) { closeManageMail() }
    }
    if (center) ToolCenter(vm, draft) { center = false }
    if (tools) key(config.destination, config.cloudSince) {
        ComposerProjects(draft, box.paused, box.tasks.size >= 24, connected, temporary, attach, dismiss = { tools = false },
            open = ::openProject, quick = { quick(it, draft.isNotBlank()) },
            center = { tools = false; center = true },
            record = if (attach == null) null else ({ tools = false; voiceMenu = true }),
            dictate = { beginDictation() },
            options = { tools = false; options = true })
    }
    if (options) SunaroSheet(stringResource(R.string.mail_settings), { options = false }) {
        NimToolRow(SunaroIcons.Link, stringResource(R.string.nt_center)) { options = false; center = true }
        val materials = LocalSunaroVisuals.current.materials
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
            val colors = ButtonDefaults.textButtonColors(containerColor = materials.chrome,
                contentColor = MaterialTheme.colorScheme.onSurface)
            TextButton({ options = false; openProject(null) }, colors = colors) {
                SunaroIcon(SunaroIcons.Note, null, size = 16.dp)
                Spacer(Modifier.width(6.dp))
                val active = remember(box.tasks) { box.tasks.count { it.inProgress } }
                val label = stringResource(R.string.task_open, active)
                Text(if (active == 0) stringResource(R.string.task_all) else stringResource(R.string.nim_project_count, active),
                    Modifier.clearAndSetSemantics { contentDescription = label })
            }
            val count = box.memory.suggestions.size
            TextButton({ tap(); options = false; memories = true }, colors = colors) {
                SunaroIcon(SunaroIcons.Sparkle, null, size = 16.dp)
                Spacer(Modifier.width(6.dp))
                val label = if (count == 0) stringResource(R.string.nim_memories)
                    else stringResource(R.string.nim_suggested_count, count)
                Text(if (count == 0) stringResource(R.string.nim_memory_short)
                    else stringResource(R.string.nim_pending_chip, count),
                    Modifier.clearAndSetSemantics { contentDescription = label })
            }
        }
        NimLooks(service, config)
        var advanced by remember { mutableStateOf(false) }
        OutlinedButton({ advanced = !advanced }, Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.nim_advanced))
            SunaroIcon(if (advanced) SunaroIcons.ChevronDown else SunaroIcons.ChevronRight, null)
        }
        if (advanced) {
            MailOptions(vm)
            NimPreference(service, box, config, target)
            val used = if (box.day == LetterPolicy.day(System.currentTimeMillis())) box.attempts else 0
            Text(stringResource(R.string.mail_today, used))
            TextButton({ confirm = true }) { Text(stringResource(R.string.mail_clear),
                color = MaterialTheme.colorScheme.error) }
        }
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.mail_clear)) },
        text = { Text(stringResource(R.string.mail_clear_info)) },
        confirmButton = { TextButton({ tap(); voices.clear(); actions.clear(); service.clear(); confirm = false; options = false }) {
            Text(stringResource(R.string.setup_confirm))
        } }, dismissButton = { TextButton({ confirm = false }) { Text(stringResource(R.string.setup_cancel)) } })
    return LettersSheetActions(calendarHandoff, ::startApp, ::quick)
}
