// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import android.app.Instrumentation
import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.sunaro.app.ui.home.HomeDrawerContainer
import io.sunaro.app.ui.letters.LocalSpeechInput
import io.sunaro.app.ui.shell.PageDeck
import io.sunaro.app.ui.shell.ShellPhase
import io.sunaro.app.ui.splash.OpeningHint
import io.sunaro.app.ui.letters.SpeechInput
import io.sunaro.app.ui.letters.SpeechRoute
import io.sunaro.app.ui.letters.SpeechSession
import io.sunaro.app.ui.shell.MainNavigation
import io.sunaro.app.ui.shell.LocalNavigation
import io.sunaro.app.ui.shell.MainTab
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.accessibility.AccessibilityNodeInfo as Node
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import io.sunaro.app.appearance.AppearanceConfig
import io.sunaro.app.appearance.OfficialPresets
import io.sunaro.app.core.mail.*
import io.sunaro.app.ui.MainActivity
import io.sunaro.app.ui.letters.ConnectorChat
import io.sunaro.app.ui.letters.LettersScreen
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.SunaroTheme
import java.io.File
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*

/** Uses the production composable and controller with an in-memory provider. No network or personal data. */
internal fun Instrumentation.connectorScreens(activity: MainActivity, interaction: String? = null) {
    val media = if (interaction in listOf("media", "file")) HomeAttachmentLab(activity).apply { checkRequests() } else null
    val account = MailAccount("sample", if (interaction == null) "demo@example.org" else "nimfixture@qq.com", MailCheck.OK, MailCheck.OK, 0,
        alerts = interaction == "arrival", watchId = if (interaction == "arrival") "watch" else "")
    val key = InboxKey(account.id, account.version, 10)
    val now = ZonedDateTime.now().withHour(10).withMinute(30)
    val meeting = interaction == "meeting"
    val meetingChange = interaction == "meetingChange"
    val calendar = if (meeting) MeetingCalendarLab() else null
    val headers = if (meetingChange) {
        listOf("【改期】项目评审会" to "林夏", "【取消】项目评审会" to "林夏")
            .mapIndexed { i, (subject, sender) ->
                InboxHeader(key, 2L - i, subject, sender, now.minusMinutes(i * 20L).format(DateTimeFormatter.RFC_1123_DATE_TIME))
            }
    } else listOf((if (meeting) "项目评审会" else "明天的项目会议") to "林夏", "请确认设计稿" to "设计组", "新书已发货" to "书店")
        .mapIndexed { i, (subject, sender) ->
            InboxHeader(key, 3L - i, subject, sender, now.minusMinutes(i * 20L).format(DateTimeFormatter.RFC_1123_DATE_TIME))
        }
    val sent = java.util.concurrent.CopyOnWriteArrayList<MailDraft>()
    val captureReads = java.util.concurrent.atomic.AtomicInteger()
    var saved = MailCredential(account, "fixture", watch = WatchState(notice = if (account.alerts) "notice" else ""))
    val accounts = MailAccounts(object : MailVault {
        override fun load() = VaultSnapshot(listOf(saved))
        override fun write(id: String, value: MailCredential?): Boolean {
            if (interaction == null || id != account.id || value == null) return false
            saved = value
            return true
        }
    }, object : MailProvider {
        override suspend fun check(channel: MailChannel, address: String, code: String) = MailCheck.OK
        override suspend fun page(account: MailAccount, code: String, cursor: InboxCursor?) = InboxPage(MailCheck.OK, headers)
        override suspend fun body(account: MailAccount, code: String, header: InboxHeader): MailBody {
            // The first approval loses connectivity. A retry must keep the edited note intact.
            if (interaction == "capture" && captureReads.incrementAndGet() == 2) return MailBody(MailCheck.NETWORK)
            return MailBody(MailCheck.OK, if (meetingChange) {
                val d1 = now.toLocalDate().plusDays(1)
                val d2 = now.toLocalDate().plusDays(2)
                if (header.uid == 2L) "项目评审会原定 $d1 14:30 改为 $d2 16:00。"
                else "通知：项目评审会已取消，不再召开。"
            } else if (interaction in setOf("capture", "agendaNote", "chainSlot")) {
                if (header.uid == 2L) "周五评审，带上更新后的方案。\n\n待办事项：\n- [ ] 核对文案，保留原链接\n- [x] 预约会议室\n- [ ] 确认排期\n> □ 旧版要求"
                else "明天下午三点开项目会。"
            } else if (meeting) "会议日期 ${now.toLocalDate().plusDays(1)} 14:30"
                else "明天下午三点开项目会，你方便参加吗？",
                reply = ReplyOrigin(account.id, account.version, key.validity, header.uid, "lin@example.org", "<demo@example.org>"))
        }
        override suspend fun send(message: MailSubmission, code: String): Delivery {
            check(interaction != null)
            sent.add(message.letter)
            return Delivery.UNKNOWN
        }
    })
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val chat = ConnectorChat(accounts, scope, { true }) { _, _ -> false }
    chat.readSlots = { _, _ -> emptyList() }
    fun shot(name: String) {
        uiAutomation.waitForIdle(250, 4000)
        Thread.sleep(650)
        val done = CountDownLatch(1)
        var result = -1
        val view = activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        PixelCopy.request(activity.window, bitmap, { result = it; done.countDown() }, Handler(Looper.getMainLooper()))
        check(done.await(8, TimeUnit.SECONDS) && result == PixelCopy.SUCCESS)
        File(activity.cacheDir, "connector-$name.png").outputStream().use {
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
        bitmap.recycle()
    }
    fun say(text: String) {
        runOnMainSync { check(chat.accept(text, HomeMailRequest.nim(text))) }
        runBlocking { withTimeout(8000) { while (chat.busy) delay(50) } }
    }
    try {
        val core = (activity.application as io.sunaro.app.core.CoreHost).core
        if (interaction == "preferences") runBlocking {
            // No credentials and no provider. Seed only the two local profiles being reviewed.
            val service = core.nativeProfiles
            service.load()
            val empty = checkNotNull(service.book.value)
            check(empty.items.isEmpty())
            val config = io.sunaro.app.core.brain.BrainConfig("https://fixture.invalid/v1", "demo")
            check(service.update(empty) {
                it.add(io.sunaro.app.core.brain.NativeProfile("sample-a", "阅读", config))
                    .add(io.sunaro.app.core.brain.NativeProfile("sample-b", "笔记", config))
            })
        }
        if (interaction == "homeConnector") {
            val adapter = object : io.sunaro.app.core.world.WorldAdapter {
                override val id = "ha"
                override val protocol = io.sunaro.app.core.world.WorldProtocol.HOME_ASSISTANT
                private val state = java.util.concurrent.ConcurrentHashMap<String, io.sunaro.app.core.world.PhysicalNode>().apply {
                    listOf(
                        io.sunaro.app.core.world.PhysicalNode("light.desk_left", "ha", protocol, io.sunaro.app.core.world.NodeKind.LIGHT, "台灯", mapOf("state" to "on"), 7L),
                        io.sunaro.app.core.world.PhysicalNode("light.desk_right", "ha", protocol, io.sunaro.app.core.world.NodeKind.LIGHT, "台灯", mapOf("state" to "off"), 7L),
                        io.sunaro.app.core.world.PhysicalNode("light.bedroom", "ha", protocol, io.sunaro.app.core.world.NodeKind.LIGHT, "卧室灯", mapOf("state" to "unavailable"), 7L),
                        io.sunaro.app.core.world.PhysicalNode("switch.study_fan", "ha", protocol, io.sunaro.app.core.world.NodeKind.SWITCH, "书房风扇", mapOf("state" to "off"), 7L),
                        io.sunaro.app.core.world.PhysicalNode("switch.humidifier_1", "ha", protocol, io.sunaro.app.core.world.NodeKind.SWITCH, "加湿器", mapOf("state" to "off"), 7L),
                        io.sunaro.app.core.world.PhysicalNode("switch.humidifier_2", "ha", protocol, io.sunaro.app.core.world.NodeKind.SWITCH, "加湿器", mapOf("state" to "on"), 7L),
                        io.sunaro.app.core.world.PhysicalNode("switch.broken_plug", "ha", protocol, io.sunaro.app.core.world.NodeKind.SWITCH, "故障插座", mapOf("state" to "off"), 7L)
                    ).forEach { put(it.id, it) }
                }
                override suspend fun discover() = state.values.sortedBy { it.id }
                override suspend fun perform(action: io.sunaro.app.core.world.WorldAction): io.sunaro.app.core.actuator.ActuatorResult {
                    if (action.nodeId == "light.bedroom") return io.sunaro.app.core.actuator.ActuatorResult.Unavailable("设备离线")
                    if (action.nodeId == "switch.broken_plug") return io.sunaro.app.core.actuator.ActuatorResult.Failed("设备未响应")
                    val current = state[action.nodeId] ?: return io.sunaro.app.core.actuator.ActuatorResult.Unavailable("未找到设备")
                    val next = if (action.verb == "on") "on" else if (action.verb == "off") "off" else current.state["state"].orEmpty()
                    state[action.nodeId] = current.copy(state = current.state + ("state" to next))
                    return io.sunaro.app.core.actuator.ActuatorResult.Done("已发送")
                }
            }
            core.world.register(adapter)
            runBlocking { core.world.refreshNodes() }
        }
        if (interaction == "continuity") {
            val now = System.currentTimeMillis()
            val changedProject = io.sunaro.app.core.letters.AgentTaskState(
                goal = "光伏材料对比",
                kind = io.sunaro.app.core.letters.TaskKind.DRAFT,
                scheduled = now,
                id = "proj-changed",
                phase = io.sunaro.app.core.letters.TaskPhase.DONE,
                steps = 2,
                maxSteps = 3,
                destination = "svc",
                approvedAt = now,
                plan = io.sunaro.app.core.letters.ProjectPlan(
                    produced = listOf("初稿完成"),
                    remaining = listOf("核对结论")
                ),
                evidence = listOf(io.sunaro.app.core.letters.Evidence("光伏基线报告", "https://example.org/pv-v1", "基线")),
                reviewed = true,
                watch = io.sunaro.app.core.letters.SourceWatch(
                    citation = 1,
                    days = 7,
                    remaining = 2,
                    due = now + 86_400_000L,
                    expires = now + 7 * 86_400_000L,
                    changed = io.sunaro.app.core.letters.Evidence("光伏寿命新研究", "https://example.org/pv-v2", "新版本数据"),
                    seen = false
                )
            )
            val quietProject = io.sunaro.app.core.letters.AgentTaskState(
                goal = "静默归档调研",
                kind = io.sunaro.app.core.letters.TaskKind.DRAFT,
                scheduled = now,
                id = "proj-quiet",
                phase = io.sunaro.app.core.letters.TaskPhase.REVIEW,
                steps = 1,
                maxSteps = 2,
                destination = "svc",
                approvedAt = now,
                reviewed = true
            )
            val localChecklist = io.sunaro.app.core.letters.AgentTaskState(
                goal = "准备周会纪要",
                kind = io.sunaro.app.core.letters.TaskKind.CHECKLIST,
                scheduled = now,
                id = "local-1",
                due = now,
                phase = io.sunaro.app.core.letters.TaskPhase.DONE,
                output = "- [ ] 议题一\n- [ ] 议题二",
                checked = setOf(0)
            )
            val seededBox = io.sunaro.app.core.letters.Mailbox(
                tasks = listOf(changedProject, quietProject, localChecklist)
            )
            check(core.store.write("letters", io.sunaro.app.core.letters.Mailbox.serializer(), seededBox))
            core.letters.javaClass.getDeclaredField("loaded").apply { isAccessible = true }.setBoolean(core.letters, false)
            core.letters.javaClass.getDeclaredMethod("load").apply { isAccessible = true }.invoke(core.letters)
            check(core.letters.state.value.tasks.size == 3)

            val key = io.sunaro.app.core.sync.SyncCipher.generateKey()
            val noopTransport = object : io.sunaro.app.core.sync.SyncTransport {
                override suspend fun push(request: io.sunaro.app.core.sync.SyncPushRequest) =
                    io.sunaro.app.core.sync.SyncPushResponse(request.envelopes.map { it.envelopeId })
                override suspend fun pull(request: io.sunaro.app.core.sync.SyncPullRequest) =
                    io.sunaro.app.core.sync.SyncPullResponse(emptyList())
            }
            val tablet = io.sunaro.app.core.sync.DeviceSyncEngine("paired-tablet-2", key, noopTransport)
            val remoteDup = localChecklist.copy(goal = "准备周会纪要。", id = "remote-dup-1", checked = setOf(1))
            val remoteDone = io.sunaro.app.core.letters.AgentTaskState(
                goal = "旧会议提醒",
                kind = io.sunaro.app.core.letters.TaskKind.REMINDER,
                scheduled = now,
                id = "remote-done-1",
                due = now,
                phase = io.sunaro.app.core.letters.TaskPhase.DONE,
                handled = true
            )
            val remoteNew = io.sunaro.app.core.letters.AgentTaskState(
                goal = "跟进供应商报价",
                kind = io.sunaro.app.core.letters.TaskKind.CHECKLIST,
                scheduled = now,
                id = "remote-new-1",
                due = now,
                phase = io.sunaro.app.core.letters.TaskPhase.QUEUED,
                output = "- [ ] 跟进供应商报价"
            )
            tablet.upsert(
                io.sunaro.app.core.sync.SyncKind.TASK_BOARD,
                remoteDup.id,
                checkNotNull(io.sunaro.app.core.letters.TaskContinuityReconciler.toSyncPayload(remoteDup, "paired-tablet-2")),
                now + 1
            )
            tablet.upsert(
                io.sunaro.app.core.sync.SyncKind.TASK_BOARD,
                remoteDone.id,
                checkNotNull(io.sunaro.app.core.letters.TaskContinuityReconciler.toSyncPayload(remoteDone, "paired-tablet-2")),
                now + 2
            )
            tablet.upsert(
                io.sunaro.app.core.sync.SyncKind.TASK_BOARD,
                remoteNew.id,
                checkNotNull(io.sunaro.app.core.letters.TaskContinuityReconciler.toSyncPayload(remoteNew, "paired-tablet-2")),
                now + 3
            )
            val phone = io.sunaro.app.core.sync.DeviceSyncEngine(
                core.connectorHub.overview.value.syncDeviceId,
                key,
                noopTransport
            )
            phone.importEnvelopes(tablet.pendingEnvelopes())
            core.connectorHub.attachSyncEngine(phone)
            core.connectorHub.setSyncEnabled(true)
        }
        if (interaction == "routines") {
            runBlocking {
                check(
                    core.letters.tasks.saveChecklist(
                        io.sunaro.app.core.letters.NimErrand(
                            io.sunaro.app.core.letters.TaskKind.CHECKLIST,
                            "准备周会纪要\n核对设计稿"
                        ),
                        false
                    ) != null
                )
            }
        }
        if (interaction == "memoryAudit" || interaction == "profileBase") {
            // Share only the isolated emulator fixture. No existing account or private memories.
            check(core.brain.mode.value == io.sunaro.app.core.brain.BrainMode.MIMIC && !core.deepSeekChat.isReady())
            check(core.letters.state.value.memory.saved.isEmpty())
            val now = System.currentTimeMillis()
            val cfg = io.sunaro.app.core.brain.BrainConfig("https://fixture.invalid/v1", "demo")
            check(core.settings.update { it.copy(brain = cfg) })
            check(core.secrets.saveAccount(io.sunaro.app.core.store.SecretStore.KEY_BRAIN_API, "fixture-only-key"))
            core.brain.refreshMode()
            val targetId = checkNotNull(io.sunaro.app.core.letters.LetterTarget.api(cfg)).id
            val grant = io.sunaro.app.core.letters.LetterAccess(
                since = now, cloudSince = now, destination = targetId, independentChat = true
            )
            check(core.settings.update { it.copy(letters = grant) })
            check(core.settings.current().access.shares("MAIN"))
            check(core.memory.editFact(null, "周末上午不排会"))
            runBlocking {
                check(core.letters.updateMemory(core.letters.state.value.memory, grant) {
                    requireNotNull(
                        it.copy(learning = true, shareHome = true)
                            .store("邮件回复先给结论", now + 1, taskScope = io.sunaro.app.core.letters.MemoryTaskScope.MAIL.key)
                    ).learn("我偏好日程提醒提前十五分钟", now + 2)
                })
            }
        }
        if (interaction == "homeVoice" || interaction == "smartHome") {
            // The fixture exercises only the offline demo, never a configured home or model.
            check(core.world.nodes.value.isEmpty() && !core.world.homeEnabled && core.world.defaultLamp == null)
            check(!core.deepSeekChat.isReady() && core.brain.mode.value == io.sunaro.app.core.brain.BrainMode.MIMIC)
            runBlocking { core.nativeProfiles.load() }
            check(core.nativeProfiles.book.value?.items?.isEmpty() == true)
            check(core.settings.current().persona == io.sunaro.app.core.brain.HomePersona.DEFAULT)
        }
        // Exercise both responses without touching the installation's launcher preferences.
        val openingCase = interaction == "openingDismiss" || interaction == "openingDisable"
        val selectedLevels = mutableListOf<Int>()
        var offer by mutableStateOf(openingCase)
        var shown = 0
        var disabled = false
        // A previous voice test may have left a conversation open. Recommendations live in a new chat.
        if (interaction == "homeCards" || openingCase) core.conversation.newSession()
        runOnMainSync {
            val vm = SunaroViewModel(activity.application)
            activity.setContent {
                val appearance = AppearanceConfig()
                val preset = if (interaction == "compact") OfficialPresets.midnightAmber
                    else OfficialPresets.all.single { it.id == appearance.activePresetId }
                SunaroTheme(preset, appearance, {}) {
                    if (interaction == "wave6") {
                        Wave6Host(vm, chat)
                    } else if (interaction == "initiative") {
                        // Exercise the actual welcome page without applying a model or notification policy.
                        var level by remember { mutableIntStateOf(0) }
                        io.sunaro.app.ui.onboarding.FirstRun(vm, level, {
                            selectedLevels += it
                            level = it
                        }, onTheme = {}, finish = {})
                    } else if (interaction == "profileBase") {
                        var settingsOpen by remember { mutableStateOf(true) }
                        if (settingsOpen) {
                            BackHandler { settingsOpen = false }
                            androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
                                Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()
                                    .verticalScroll(rememberScrollState()).padding(16.dp)) {
                                    io.sunaro.app.ui.settings.MemorySettings(vm)
                                }
                            }
                        } else LettersScreen(vm, connector = chat) {}
                    } else if (interaction == "preferences") {
                        androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
                            Column(Modifier.safeDrawingPadding().padding(16.dp)) {
                                io.sunaro.app.ui.settings.AiOptions(vm, io.sunaro.app.core.brain.HomePersona.NATIVE)
                            }
                        }
                    } else if (interaction == "modelIcons") {
                        androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
                            Column(Modifier.safeDrawingPadding().padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                androidx.compose.material3.Text("模型头像")
                                io.sunaro.app.core.brain.ModelBrand.entries.chunked(5).forEach { line ->
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        line.forEach { brand ->
                                            io.sunaro.app.ui.home.ModelPortrait(brand, Modifier.size(48.dp))
                                        }
                                    }
                                }
                            }
                        }
                    } else if (interaction == "receipt") {
                        val action = remember { io.sunaro.app.ui.letters.NimMessageActions().apply {
                            agent[io.sunaro.app.ui.letters.MessageKey("sample", true, "辛苦啦")] = "❤️"
                        } }
                        androidx.compose.material3.Surface(Modifier.fillMaxSize()) {
                            Column(Modifier.safeDrawingPadding().padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp, androidx.compose.ui.Alignment.CenterVertically)) {
                                io.sunaro.app.ui.letters.CallReceipt("语音通话 · 02:15\n明天下午三点有一场项目会议。")
                                CompositionLocalProvider(io.sunaro.app.ui.letters.LocalMessageActions provides action,
                                    io.sunaro.app.ui.letters.LocalMessageKey provides "sample") {
                                    io.sunaro.app.ui.letters.NimBubble("辛苦啦", true, 0)
                                }
                                listOf("明天的日程整理好了。", "会议在下午三点。", "要提前提醒你吗？").forEachIndexed { shape, text ->
                                    io.sunaro.app.ui.letters.NimBubble(text, false, shape)
                                }
                            }
                        }
                    } else if (openingCase || interaction in listOf("navigation", "wave", "homeVoice", "homeMail", "homeNote", "agendaNote", "chainSlot", "meetingChange", "motion", "homeCards", "planCards") || media != null) {
                        var collapsed by remember { mutableStateOf(false) }
                        var tab by remember { mutableStateOf(if (interaction in listOf("wave", "file", "agendaNote", "chainSlot", "meetingChange")) MainTab.NIM else MainTab.HOME) }
                        var nimQuery by remember { mutableStateOf<String?>(null) }
                        var noteOpen by remember { mutableStateOf(false) }
                        val fixture = remember { LabSpeech(interaction == "homeVoice") }
                        if (noteOpen) io.sunaro.app.ui.notebook.NotebookScreen(vm) { noteOpen = false }
                        else PageDeck(if (tab == MainTab.NIM) ShellPhase.LETTERS else ShellPhase.HOME,
                            tab == MainTab.TOOLS, homeNotice = {
                                if (openingCase) OpeningHint(offer, onShown = { shown++; offer = false },
                                    disable = { disabled = true })
                            }) { page, tools ->
                        val active = if (page == ShellPhase.LETTERS) MainTab.NIM else if (tools) MainTab.TOOLS else MainTab.HOME
                        CompositionLocalProvider(LocalNavigation provides MainNavigation(active, collapsed, { collapsed = !collapsed }) { tab = it },
                            androidx.activity.compose.LocalActivityResultRegistryOwner provides (media ?: activity),
                            LocalSpeechInput provides fixture,
                            io.sunaro.app.ui.letters.LocalMailConversation provides chat) {
                            if (active == MainTab.NIM) LettersScreen(vm, connector = chat, initialQuery = nimQuery,
                                consumed = { nimQuery = null }, onOpenNotebook = { noteOpen = true }) { tab = MainTab.HOME }
                            else HomeDrawerContainer(showToolGuide = false, onToolGuide = {}, vm = vm,
                                onOpenSettings = {}, onOpenWorld = {}, onLetters = { tab = MainTab.NIM },
                                onNimQuery = { text, _ -> nimQuery = text; tab = MainTab.NIM })
                        }
                        }
                    } else if (calendar != null) {
                        CompositionLocalProvider(androidx.activity.compose.LocalActivityResultRegistryOwner provides calendar) {
                            LettersScreen(vm, connector = chat) {}
                        }
                    } else LettersScreen(vm, connector = chat, modelIntent = if (interaction != "agent") null else { input, state ->
                        val choice = when (input) {
                            "让纸飞机飞出去吧" -> "WRITE\n这封信要寄到哪个邮箱呢？"
                            "给我写几句问候" -> "AUTHOR"
                            "是谁敲了我的门" -> "RECENT"
                            "最上边那位说了啥" -> { check("共3封" in state); "READ 1" }
                            "发新邮件" -> "WRITE"
                            else -> error("unexpected cloud turn")
                        }
                        requireNotNull(io.sunaro.app.core.brain.AgentIntent.parse(choice, input, false))
                    }, modelWriter = { instruction, prior ->
                        check('@' !in instruction && prior?.to.orEmpty().isEmpty())
                        when (instruction) {
                            "自由发挥", "给我写几句问候" -> "问候\n愿你今天一切顺利。"
                            "重新写得正式一点" -> {
                                check(prior?.body == "愿你今天一切顺利。")
                                "诚挚问候\n您好，祝您工作顺利。"
                            }
                            else -> null
                        }
                    }) {}
                }
            }
        }
        val letters = interaction == null || interaction in setOf(
            "compact", "brief", "agent", "natural", "quick", "dot", "chat", "stop", "tools",
            "compose", "long", "arrival", "wave", "file", "smartHome", "homeConnector", "memoryAudit", "routines", "routineTrust", "morningBrief", "continuity", "meeting", "meetingChange", "followups", "capture", "agendaNote", "chainSlot", "pauseReview"
        )
        val prompts = setOf(activity.getString(R.string.mail_prompt), activity.getString(R.string.nim_local_prompt))
        val decor = activity.window.decorView
        val deadline = SystemClock.uptimeMillis() + 25_000
        var stable = 0
        var state = ""
        while (true) {
            val focused = activity.hasWindowFocus()
            val attached = decor.isAttachedToWindow
            val laidOut = decor.isLaidOut && decor.width > 0 && decor.height > 0
            val root = uiAutomation.rootInActiveWindow
            val samePackage = root != null && root.packageName == activity.packageName
            var meaningful = 0
            var hasInput = false
            var composerVisible = false
            if (samePackage) {
                val stack = ArrayList<Node>()
                stack.add(root)
                while (stack.isNotEmpty()) {
                    val current = stack.removeAt(stack.size - 1)
                    runCatching { current.refresh() }
                    if (current.isVisibleToUser) {
                        // Compose can expose the prompt on a parent and ACTION_SET_TEXT on its child.
                        val description = current.contentDescription?.toString()
                        if (description in prompts || description == "语音输入") composerVisible = true
                        if (current.isEditable || current.actionList.any { it.id == Node.ACTION_SET_TEXT }) {
                            if (!current.isPassword) hasInput = true
                            meaningful++
                        } else if (!current.text?.toString().isNullOrBlank() ||
                            !current.contentDescription?.toString().isNullOrBlank()) {
                            meaningful++
                        }
                    }
                    for (i in 0 until current.childCount) current.getChild(i)?.let { stack.add(it) }
                }
            }
            val ready = focused && attached && laidOut && samePackage && meaningful > 0 && (!letters || (hasInput && composerVisible))
            stable = if (ready) stable + 1 else 0
            state = "focused=$focused attached=$attached laidOut=$laidOut root=$samePackage nodes=$meaningful input=$hasInput composer=$composerVisible"
            if (stable >= 2) break
            if (SystemClock.uptimeMillis() >= deadline) error("connector screen not ready: $state")
            Thread.sleep(100)
        }
        if (interaction != null) {
            try {
                NimInteraction(this, activity, chat, sent, calendar).verify(interaction)
                if (interaction == "pauseReview") check(saved.draft == null && sent.isEmpty())
                if (interaction == "initiative") runOnMainSync {
                    check(selectedLevels == listOf(1, 2, 0, 2, 1, 0, 1, 0)) { "Unexpected level changes: $selectedLevels" }
                }
                if (openingCase) runOnMainSync {
                    check(shown == 1 && disabled == (interaction == "openingDisable"))
                }
            }
            finally { media?.cleanup() }
            return
        }
        shot("start")
        say("今天有哪些邮件？")
        check(chat.rows.size == 3)
        shot("inbox")
        say("第一封")
        shot("suggest")
        say("给第一封回，帮我委婉拒绝")
        shot("decline")
        say("再简短些")
        shot("brief")
        check(chat.canConfirmInChat)
        say("看看明天下午三点有空吗")
        check(chat.reply != null && chat.time.isNotEmpty())
        shot("calendar")
        say("告诉他明天下午三点可以")
        check(chat.reply?.validBody == true)
        shot("reply")
        runOnMainSync { chat.clear() }
        say("写邮件 lin@example.org 主题：项目日程 正文：明天下午三点见。")
        check(chat.sender == account && chat.reply?.validTo == true)
        shot("compose")
    } finally {
        scope.cancel()
        runOnMainSync { activity.finish() }
    }
}

private class LabSpeech(private val home: Boolean) : SpeechInput {
    var index = 0
    override fun route(context: Context) = SpeechRoute()
    override fun create(status: (Int) -> Unit, partial: (String) -> Unit, level: (Float) -> Unit,
        finish: (String?, Int?) -> Unit) = object : SpeechSession {
        val words = listOf("早上好", "新的一天", if (home) "开灯" else "查看最近邮件")[index++]
        override fun start(context: Context, route: SpeechRoute) {
            status(R.string.nim_dictation_listening)
            repeat(80) { level((it * 13 % 21) / 22f) }
            partial(words)
        }
        override fun stop() { finish(words, null) }
        override fun close() = Unit
    }
}
