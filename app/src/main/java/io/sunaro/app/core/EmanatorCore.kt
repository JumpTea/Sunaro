// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core

import android.content.Context
import io.sunaro.app.core.device.MemorySchedule
import android.util.Log
import io.sunaro.app.core.actuator.Actuator
import io.sunaro.app.core.actuator.ActuatorHub
import io.sunaro.app.core.actuator.L2Bridge
import io.sunaro.app.core.agent.AgentRegistry
import io.sunaro.app.core.agent.ExternalAgentBridge
import io.sunaro.app.core.brain.BrainPurpose
import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.BrainRouter
import io.sunaro.app.core.brain.ConversationEngine
import io.sunaro.app.core.brain.LiveContextBuilder
import io.sunaro.app.core.brain.MimicBrain
import io.sunaro.app.core.brain.OpenAiSseProvider
import io.sunaro.app.core.brain.Persona
import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.bus.SignalBus
import io.sunaro.app.core.bus.Topics
import io.sunaro.app.core.hub.buildMobileHub
import io.sunaro.app.core.hub.startMobileHub
import io.sunaro.app.core.desk.DeskStateHolder
import io.sunaro.app.core.desk.SurfacePublisher
import io.sunaro.app.core.digest.DigestEngine
import io.sunaro.app.core.digest.DigestWorkScheduler
import io.sunaro.app.core.digest.InfoBuffer
import io.sunaro.app.core.digest.InboxAccess
import io.sunaro.app.core.digest.InfoSourceRegistry
import io.sunaro.app.core.digest.NotificationFilter
import io.sunaro.app.core.evolution.AdaptiveTuner
import io.sunaro.app.core.evolution.DreamWorkScheduler
import io.sunaro.app.core.evolution.HabitLogStore
import io.sunaro.app.core.evolution.MemoryDreamer
import io.sunaro.app.core.evolution.MemoryStore
import io.sunaro.app.core.evolution.RuleBook
import io.sunaro.app.core.evolution.RuleSynthesizer
import io.sunaro.app.core.gallery.CritiqueGallerySkill
import io.sunaro.app.core.gallery.DuplicateGallerySkill
import io.sunaro.app.core.gallery.GalleryAgent
import io.sunaro.app.core.gallery.localGalleryReply
import io.sunaro.app.core.gallery.GalleryIndexStore
import io.sunaro.app.core.gallery.GallerySkillRegistry
import io.sunaro.app.core.gallery.GeneralVisionSkill
import io.sunaro.app.core.gallery.MediaStoreRepository
import io.sunaro.app.core.gallery.MemoryStoryGallerySkill
import io.sunaro.app.core.gallery.RetouchAdviceGallerySkill
import io.sunaro.app.core.gallery.SearchGallerySkill
import io.sunaro.app.core.letters.LetterTarget
import io.sunaro.app.core.letters.RoutineScheduler
import io.sunaro.app.core.profile.UserProfileStore
import io.sunaro.app.core.plugin.SunaroPlugin
import io.sunaro.app.core.plugin.PluginContext
import io.sunaro.app.core.plugin.PluginRegistry
import io.sunaro.app.core.reflex.ReflexEngine
import io.sunaro.app.core.notebook.ChecklistNotebookSkill
import io.sunaro.app.core.notebook.ContinueNotebookSkill
import io.sunaro.app.core.notebook.FormatNotebookSkill
import io.sunaro.app.core.notebook.LocalCleanStatsNotebookSkill
import io.sunaro.app.core.notebook.NoteRepository
import io.sunaro.app.core.notebook.NotebookAgent
import io.sunaro.app.core.notebook.NotebookSkillRegistry
import io.sunaro.app.core.notebook.PolishNotebookSkill
import io.sunaro.app.core.notebook.RewriteNotebookSkill
import io.sunaro.app.core.notebook.SummaryOutlineNotebookSkill
import io.sunaro.app.core.session.ScopedConversationEngine
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.session.SessionScope
import io.sunaro.app.core.session.SessionTitleGenerator
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.store.SecretStore
import io.sunaro.app.core.surface.LiveIslandHub
import io.sunaro.app.core.surface.islandLabel
import io.sunaro.app.core.surface.observeLiveIsland
import io.sunaro.app.core.voice.VoiceLiveController
import io.sunaro.app.core.world.UnifiedControlDispatcher
import io.sunaro.app.core.world.WorldAdapter
import io.sunaro.app.core.world.WorldConfigRepository
import io.sunaro.app.core.world.WorldHub
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Root runtime engine of Project Sunaro.
 * Pure Android/Kotlin architecture with zero Compose dependencies.
 */
class EmanatorCore(
    private val appContext: Context,
    initialPlugins: List<SunaroPlugin>,
    initialActuators: List<Actuator>,
    l2Bridge: L2Bridge,
    initialWorldAdapters: List<WorldAdapter>,
    initialAgentBridges: List<ExternalAgentBridge>,
    surfacePublishers: List<SurfacePublisher>,
    val store: JsonStore = JsonStore(appContext),
    val settings: CoreSettingsRepository = CoreSettingsRepository(store),
    val bus: SignalBus = SignalBus()
) {
    private val coreExceptionHandler = CoroutineExceptionHandler { _, failure ->
        Log.e("EmanatorCore", "Uncaught background coroutine exception", failure)
    }
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default + coreExceptionHandler)
    val secrets: SecretStore = SecretStore(appContext)
    internal val liveCalls by lazy {
        io.sunaro.app.core.live.LiveCalls(appContext.applicationContext as android.app.Application, this)
    }
    internal val aiName = io.sunaro.app.core.brain.AiDisplayName(store)
    internal val profileBase = UserProfileStore(store)
    internal val behavior = io.sunaro.app.core.letters.BehaviorStore(store)
    internal val planCards by lazy {
        io.sunaro.app.core.plans.PlanCards(store, scope, io.sunaro.app.core.plans.PlanPainter(secrets))
    }
    internal val nativeProfiles by lazy {
        io.sunaro.app.core.brain.NativeProfiles(store, secrets, profileBase,
            conversation.activeSessionId, conversation.persona)
    }
    internal val mailAccounts by lazy {
        io.sunaro.app.core.mail.MailAccounts(io.sunaro.app.core.mail.LocalMailVault(secrets),
            provider = io.sunaro.app.core.mail.DirectMailProvider, clearAlert = { io.sunaro.app.core.letters.LetterDelivery(appContext).dismissMail() })
    }
    internal val connectorHub by lazy {
        io.sunaro.app.core.connectors.NimConnectorHub(store, secrets)
    }
    val tuner: AdaptiveTuner = AdaptiveTuner(store, bus, android.os.SystemClock::elapsedRealtime)
    val habitLog: HabitLogStore = HabitLogStore(store, bus)
    val ruleBook: RuleBook = RuleBook(store)
    val memory: MemoryStore = MemoryStore(store) { settings.current().access }
    internal val liveArchive = io.sunaro.app.core.session.LiveArchive(
        java.io.File(appContext.noBackupFilesDir, "live"),
        store.historyCipher ?: io.sunaro.app.core.store.HistoryCipher.android(), scope
    ) { id -> mayRecord(id) }
    val sessions: SessionRepository = SessionRepository(store) { liveArchive.clear(it) }

    private fun mayRecord(id: String) = settings.current().saveLiveMedia == true &&
        sessions.getMeta(id)?.scope == SessionScope.MAIN
    val worldConfig: WorldConfigRepository = WorldConfigRepository(store)
    val world: WorldHub = WorldHub(initialWorldAdapters, worldConfig)
    val actuators: ActuatorHub = ActuatorHub(
        bus = bus,
        worldHub = world,
        l2Bridge = l2Bridge,
        isL2Enabled = { settings.current().l2Enabled },
        initialActuators = initialActuators
    )
    val agents: AgentRegistry = AgentRegistry(initialAgentBridges)
    internal var prepareMailReply: (io.sunaro.app.core.digest.InfoItem) -> io.sunaro.app.core.mail.MailReply? = { null }
    val infoBuffer: InfoBuffer = InfoBuffer(store) { InboxAccess.read(appContext, settings.current()) }
    val notifFilter: NotificationFilter = NotificationFilter { settings.current().notifFilter }
    val infoSources: InfoSourceRegistry = InfoSourceRegistry()
    internal val deepSeekChat = io.sunaro.app.core.brain.DeepSeekChat(secrets, homeEffort = { settings.current().brain.reasoningEffort }) {
        check(settings.update { it.resetAccountUses() })
    }
    val brain: BrainRouter = BrainRouter(
        cloud = OpenAiSseProvider(
            configProvider = { settings.current().brain },
            secretStore = secrets,
            visionConfigProvider = { settings.current().visionBrain }
        ),
        mimic = MimicBrain(appContext::getString),
        account = deepSeekChat,
        preferHomeApi = { settings.current().preferHomeApi },
        useAccountVision = { settings.current().access.accountVision }
    )
    val notes: NoteRepository = NoteRepository(store, persistScope = scope)
    internal val letters = io.sunaro.app.core.letters.LetterBox(
        io.sunaro.app.core.letters.LetterDelivery(appContext), appContext::getString,
        { appContext.resources.getStringArray(io.sunaro.app.R.array.mail_names) },
        settings, store, brain, sessions, scope, profile = memory.profile, profileBase = profileBase,
        notes = notes, scheduler = RoutineScheduler(appContext, store),
        briefReader = io.sunaro.app.core.letters.AndroidBriefReader(appContext, mailAccounts),
        briefDelivery = io.sunaro.app.core.letters.AndroidBriefDelivery(appContext),
        worldNodes = { world.nodes.value }
    ).also { box -> mailAccounts.onInboxRevoked = { id -> box.briefings?.revokeAccount(id) } }
    internal val meetingWorkflow by lazy {
        io.sunaro.app.core.letters.MeetingWorkflow(letters.tasks, letters.state, connectorHub.workflows, scope) { flow ->
            if (io.sunaro.app.core.hub.AndroidContextPort(appContext).calendarPermission)
                io.sunaro.app.core.letters.checkCalendar(appContext, flow)
            else io.sunaro.app.core.letters.CalendarMatch.DENIED
        }
    }
    val titleGenerator: SessionTitleGenerator = SessionTitleGenerator(brain, sessions)
    val dreamer: MemoryDreamer = MemoryDreamer(memory, sessions, habitLog, brain, bus) { settings.current().access }
    internal val memorySchedule = MemorySchedule(settings::current, dreamer::dream)
    val controlDispatcher: UnifiedControlDispatcher = UnifiedControlDispatcher(world, actuators, tuner, habitLog) {
        appContext.getString(it)
    }
    private fun notificationAccess(): Boolean = InboxAccess.notificationsAllowed(appContext)

    val liveContextBuilder = LiveContextBuilder(infoBuffer, {
        settings.current().access.cloudNotifications && notificationAccess()
    }, include = notifFilter::includes)
    internal val cards = io.sunaro.app.core.brain.CharacterCards(store)
    init {
        val current = settings.current()
        if (current.persona == io.sunaro.app.core.brain.HomePersona.CARD && cards.find(current.cardId) == null) {
            settings.update { it.copy(persona = io.sunaro.app.core.brain.HomePersona.DEFAULT, cardId = "") }
        }
    }
    internal val whaleMemory = io.sunaro.app.core.brain.WhaleMemory(store)
    val conversation: ConversationEngine = ConversationEngine(
        router = brain,
        bus = bus,
        memory = memory,
        sessions = sessions,
        titleGenerator = titleGenerator,
        scope = scope,
        controlDispatcher = controlDispatcher,
        liveContextBuilder = liveContextBuilder,
        cards = cards,
        initialCardId = settings.current().cardId,
        initialPersona = settings.current().persona,
        whaleMemory = whaleMemory,
        identity = { account, vision ->
            val current = settings.current()
            val config = if (vision) current.brain.copy(
                endpoint = current.visionBrain.endpoint.ifBlank { current.brain.endpoint },
                model = current.visionBrain.model.ifBlank { current.brain.model }
            ) else current.brain
            io.sunaro.app.core.brain.ModelIdentity(
                io.sunaro.app.core.brain.ModelBrand.resolve(config, account), aiName.name.value
            )
        },
        profileStore = profileBase,
        profileSettings = settings.settings,
        behavior = behavior.state,
        nim = letters,
        accountEpoch = deepSeekChat.session.accountEpoch,
        profileDestination = { account ->
            if (account) LetterTarget.ACCOUNT else LetterTarget.api(settings.current().brain)?.id.orEmpty()
        },
        profileMemory = {
            if (settings.current().access.shares("MAIN")) nativeProfiles.book.value?.mainMemory.orEmpty() else ""
        },
        isStreamingEnabled = { settings.current().streamReply }
    )
    init {
        conversation.onOrdinaryText = { _, text, _ ->
            if (text.length <= 96 && behavior.state.value.replies.enabled && settings.current().access.shares("MAIN")) {
                scope.launch(Dispatchers.IO) {
                    behavior.update { if (memory.allowsHomeMemory()) it.copy(replies = it.replies.observe(text)) else it }
                }
            }
        }
    }
    internal val orbReturn = io.sunaro.app.core.surface.OrbReturn()
    internal val liveIsland: LiveIslandHub = LiveIslandHub { appContext.getString(it.islandLabel()) }
    val voiceLive: VoiceLiveController = VoiceLiveController(
        appContext = appContext.applicationContext,
        settingsRepo = settings,
        secretStore = secrets,
        conversation = conversation,
        scope = scope,
        account = deepSeekChat,
        archive = liveArchive
    )
    val notebookConversation: ScopedConversationEngine = ScopedConversationEngine(
        scope = SessionScope.NOTEBOOK,
        defaultGreeting = "我是你的写作搭档，随时在下方告诉我需要润色、排版、改写或续写的内容。",
        systemPrompt = Persona.NOTEBOOK_ASSIST_SYSTEM_PROMPT,
        purpose = BrainPurpose.NOTEBOOK_ASSIST,
        router = brain,
        memory = memory,
        sessions = sessions,
        titleGenerator = titleGenerator,
        coroutineScope = scope,
        isStreamingEnabled = { settings.current().streamReply }
    )
    val notebookSkills: NotebookSkillRegistry = NotebookSkillRegistry(
        listOf(
            PolishNotebookSkill(),
            FormatNotebookSkill(),
            RewriteNotebookSkill(),
            ContinueNotebookSkill(),
            ChecklistNotebookSkill(),
            SummaryOutlineNotebookSkill(),
            LocalCleanStatsNotebookSkill()
        )
    )
    val notebookAgent: NotebookAgent = NotebookAgent(
        notebookConversation, notes, notebookSkills, scope,
        offline = { brain.mode.value == BrainMode.MIMIC }, label = appContext::getString
    )
    val mediaStore: MediaStoreRepository = MediaStoreRepository(appContext)
    val galleryIndex: GalleryIndexStore = GalleryIndexStore(store)
    val gallerySkills: GallerySkillRegistry = GallerySkillRegistry(
        listOf(
            DuplicateGallerySkill(),
            SearchGallerySkill(),
            MemoryStoryGallerySkill(),
            RetouchAdviceGallerySkill(),
            CritiqueGallerySkill(),
            GeneralVisionSkill()
        )
    )
    val galleryConversation: ScopedConversationEngine = ScopedConversationEngine(
        scope = SessionScope.GALLERY,
        defaultGreeting = appContext.getString(io.sunaro.app.R.string.gallery_help),
        systemPrompt = Persona.GALLERY_AGENT_SYSTEM_PROMPT,
        purpose = BrainPurpose.GALLERY_AGENT,
        router = brain,
        memory = memory,
        sessions = sessions,
        titleGenerator = titleGenerator,
        coroutineScope = scope,
        isStreamingEnabled = { settings.current().streamReply }
    )
    val galleryAgent: GalleryAgent = GalleryAgent(
        engine = galleryConversation,
        mediaStore = mediaStore,
        indexStore = galleryIndex,
        skills = gallerySkills,
        router = brain,
        scope = scope,
        localReply = appContext::localGalleryReply,
        onSaveToNotebook = notes::importDraft
    )
    val reflex: ReflexEngine = ReflexEngine(bus, ruleBook, tuner, actuators)
    internal val mobileHub = buildMobileHub(appContext)
    val digest = DigestEngine(infoBuffer, infoSources, tuner, brain, store,
        include = notifFilter::includes, label = appContext::getString) {
        settings.current().access.cloudDigest && notificationAccess()
    }
    val synthesizer: RuleSynthesizer = RuleSynthesizer(bus, habitLog, actuators, tuner, ruleBook, brain) { settings.current().access.cloudProposals }
    val desk: DeskStateHolder = DeskStateHolder(store, surfacePublishers)
    val plugins: PluginRegistry = PluginRegistry(initialPlugins)

    private var started = false
    private val startLock = Any()

    fun start() {
        synchronized(startLock) {
            if (started) return
            letters.start()
            started = true
        }
        digest.observeInbox(scope)
        observeLiveIsland(appContext)
        InboxAccess.observe(scope, appContext, settings.settings, digest)
        scope.launch {
            // 1. Seed factory reflex rules on first run
            ruleBook.seedIfEmpty(plugins.collectDefaultRules().map { it.copy(state = io.sunaro.app.core.reflex.RuleState.DORMANT) })

            // 2. Start hot-pluggable capability plugins
            val pluginCtx = PluginContext(
                app = appContext.applicationContext,
                bus = bus,
                actuators = actuators,
                tuner = tuner,
                infoSources = infoSources,
                world = world,
                worldConfig = worldConfig,
                settings = settings,
                secrets = secrets,
                store = store,
                scope = scope
            )
            plugins.startAll(pluginCtx)
            scope.launch { startMobileHub() }

            // 3. Start habit log, spinal reflex engine & conversation notice bridge
            habitLog.start(scope)
            reflex.start(scope)
            conversation.start()

            // 4. Start desk snapshot pipeline -> Glance widget publisher
            desk.start(
                scope = scope,
                moodFlow = conversation.mood,
                brainModeFlow = brain.mode,
                digestFlow = digest.digest,
                reflexCountFlow = reflex.fireCount
            )

            // 5. Coordinate WorkManager low-power background digest + Dreaming
            memory.onDreamThresholdReached = {
                scope.launch {
                    if (memorySchedule.run(periodic = false) == io.sunaro.app.core.device.ScheduleResult.COMPLETED) {
                        synthesizer.synthesizeIfEligible()
                    }
                }
            }
            observeWorkManagerSchedule()
            observeDreamSchedule()
        }
    }

    fun onNfcTagScanned(tagId: String, payload: String? = null) {
        if (tagId.isBlank()) return
        val tags = buildMap {
            put("tagId", tagId)
            if (!payload.isNullOrBlank()) put("payload", payload)
        }
        bus.tryEmit(
            Signal(
                topic = Topics.WORLD_NFC_TAG,
                values = mapOf("touched" to 1.0),
                tags = tags
            )
        )
    }

    private fun observeWorkManagerSchedule() {
        scope.launch {
            settings.settings
                .map { it.backgroundDigestEnabled to it.digestIntervalMin }
                .distinctUntilChanged()
                .collect { (enabled, intervalMin) ->
                    DigestWorkScheduler.sync(appContext, enabled, intervalMin)
                }
        }
    }

    private fun observeDreamSchedule() {
        scope.launch {
            settings.settings
                .map { (it.dreamingEnabled && it.access.useMemory && it.access.sharedPages.isNotEmpty()) to it.dreamIntervalHours }
                .distinctUntilChanged()
                .collect { (enabled, intervalHours) ->
                    DreamWorkScheduler.sync(appContext, enabled, intervalHours)
                }
        }
    }
}
