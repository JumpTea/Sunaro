// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.shell

import io.sunaro.app.uiString
import android.app.Application
import io.sunaro.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.sunaro.app.appearance.AppearanceConfig
import io.sunaro.app.appearance.AppearanceHost
import io.sunaro.app.appearance.ThemePreset
import io.sunaro.app.core.CoreHost
import io.sunaro.app.core.CoreSettings
import io.sunaro.app.core.actuator.ActionCommand
import io.sunaro.app.core.actuator.ActuatorInfo
import io.sunaro.app.core.actuator.ActuatorResult
import io.sunaro.app.core.actuator.ComfortState
import io.sunaro.app.core.agent.AgentTask
import io.sunaro.app.core.agent.DshGoBridge
import io.sunaro.app.core.agent.HandoffResult
import io.sunaro.app.core.brain.BrainConfig
import io.sunaro.app.core.brain.ApiChange
import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.Mood
import io.sunaro.app.core.bus.Signal
import io.sunaro.app.core.digest.Digest
import io.sunaro.app.core.evolution.Feedback
import io.sunaro.app.core.evolution.HabitKind
import io.sunaro.app.core.evolution.MemoryProfile
import io.sunaro.app.core.evolution.RuleBookState
import io.sunaro.app.core.evolution.TunerState
import io.sunaro.app.core.plugin.PluginStatus
import io.sunaro.app.core.reflex.RuleState
import io.sunaro.app.core.session.SessionMeta
import io.sunaro.app.core.session.historyScope
import io.sunaro.app.core.store.SecretStore
import io.sunaro.app.core.world.NfcTagBinding
import io.sunaro.app.core.world.PhysicalNode
import io.sunaro.app.core.world.isAvailableLamp
import io.sunaro.app.core.world.dispatchParams
import io.sunaro.app.core.world.reportedDeviceResult
import io.sunaro.app.core.world.reportedLightResult
import io.sunaro.app.core.world.sanitizeForDisplay
import io.sunaro.app.core.world.WorldConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SunaroViewModel(application: Application) : AndroidViewModel(application) {

    internal val core = (application as CoreHost).core
    internal val portraits = io.sunaro.app.core.brain.Portraits(core.store)
    init {
        viewModelScope.launch { portraits.load() }
        viewModelScope.launch { core.nativeProfiles.load() }
    }

    private val appearanceRepo = (application as AppearanceHost).appearance


    val appearance: StateFlow<AppearanceConfig> = appearanceRepo.config
    val appearanceSaveState = appearanceRepo.saveState
    val activePreset: StateFlow<ThemePreset> = appearanceRepo.config
        .map { appearanceRepo.activePreset() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, appearanceRepo.activePreset())

    val lines: StateFlow<List<ChatLine>> = core.conversation.lines
    val activeSessionId: StateFlow<String> = core.conversation.activeSessionId
    internal val homeDrafts = HomeDrafts { activeSessionId.value }
    internal val profileDrafts = HomeDrafts {
        if (core.settings.current().persona == io.sunaro.app.core.brain.HomePersona.NATIVE)
            core.nativeProfiles.book.value?.active.orEmpty() else ""
    }
    val sessions: StateFlow<List<SessionMeta>> = combine(core.sessions.index, core.conversation.persona, core.conversation.cardId) { idx, persona, cardId ->
        idx.sessions.filter { it.scope == persona.historyScope && it.cardId == cardId }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, core.sessions.sessionsFor(core.conversation.historyScope, core.conversation.cardId.value))
    val memoryProfile: StateFlow<MemoryProfile> = core.memory.profile
    val dreaming: StateFlow<Boolean> = core.dreamer.dreaming
    val mood: StateFlow<Mood> = core.conversation.mood
    val busy: StateFlow<Boolean> = core.conversation.busy
    val brainMode: StateFlow<BrainMode> = core.brain.mode
    val reflexCount: StateFlow<Int> = core.reflex.fireCount
    val comfort: StateFlow<ComfortState> = core.comfort.state
    val digest: StateFlow<Digest> = core.digest.digest
    val digestRefreshing: StateFlow<Boolean> = core.digest.refreshing
    val infoCount: StateFlow<Int> = core.infoBuffer.count
    val pluginStatuses: StateFlow<List<PluginStatus>> = core.plugins.statuses
    val ruleBook: StateFlow<RuleBookState> = core.ruleBook.state
    val tunerState: StateFlow<TunerState> = core.tuner.state
    val settings: StateFlow<CoreSettings> = core.settings.settings
    internal val whaleReady: StateFlow<Boolean> = combine(
        core.deepSeekChat.signedIn, brainMode, settings.map { it.brain to it.preferHomeApi }
    ) { _, _, _ -> core.brain.whaleReady() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, core.brain.whaleReady())
    val worldConfig: StateFlow<WorldConfig> = core.worldConfig.config
    val lightConfirmation = core.conversation.lightConfirmation
    val discovery = core.world.discovery
    val worldNodes: StateFlow<List<PhysicalNode>> = core.world.nodes

    private val _synthesizing = MutableStateFlow(false)
    val synthesizing: StateFlow<Boolean> = _synthesizing.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    internal fun postBanner(message: String) { _statusBanner.value = message }
    fun clearBanner() { _statusBanner.value = null }
    fun showBanner(message: String) { _statusBanner.value = message }
    fun allPresets(): List<ThemePreset> = appearanceRepo.allPresets()
    fun selectPreset(presetId: String) = appearanceRepo.selectPreset(presetId)

    fun completeOnboarding(presetId: String) {
        appearanceRepo.selectPreset(presetId)
        appearanceRepo.update { it.copy(onboardingCompleted = true) }
    }

    fun updateAppearance(transform: (AppearanceConfig) -> AppearanceConfig) = appearanceRepo.update(transform)
    suspend fun flushAppearance() = withContext(Dispatchers.IO) { appearanceRepo.flush() }
    fun exportThemePackage(): String = appearanceRepo.exportPackage()
    fun importThemePackage(json: String): Result<Int> = appearanceRepo.importPackage(json)
    private val modelHint = HomeHint()

    private fun saveHint(change: (CoreSettings) -> CoreSettings) {
        viewModelScope.launch {
            if (!withContext(Dispatchers.IO) { core.settings.update(change) }) {
                postBanner(getApplication<Application>().getString(R.string.home_hint_write_failed))
            }
        }
    }

    fun needsModelHint(text: String): Boolean {
        if (core.conversation.whale) return !core.brain.whaleReady() && !core.controlDispatcher.hasLocalPlan(text)
        if (core.brain.usesAccountForHome() || brainMode.value == BrainMode.CLOUD ||
            settings.value.modelHintSeen || modelHint.dismissed.value ||
            io.sunaro.app.core.brain.OfflineGreeting.message(text) != null ||
            (settings.value.letters.watchesHome && io.sunaro.app.core.letters.LetterPolicy.topic(text) > 0) ||
            core.controlDispatcher.hasLocalPlan(text)) return false
        if (!modelHint.dismissOnce(settings.value.modelHintSeen)) return false
        saveHint { it.copy(modelHintSeen = true) }
        return true
    }

    internal fun sendDraft(session: String, text: String, intent: io.sunaro.app.core.brain.AgentIntent? = null) =
        core.conversation.sendDraft(session, text, intent)
    fun stop() = core.conversation.stop()
    fun setMood(newMood: Mood) = core.conversation.setMood(newMood)
    fun refreshDigest() { viewModelScope.launch { core.digest.refresh() } }
    internal val infoWrites = Mutex()

    fun setBackgroundDigest(enabled: Boolean, intervalMin: Int = settings.value.digestIntervalMin) {
        core.settings.update {
            it.copy(backgroundDigestEnabled = enabled, digestIntervalMin = intervalMin.coerceIn(15, 240))
        }
    }

    fun setTranscriptFolder(uriString: String) {
        core.settings.update {
            it.copy(transcript = it.transcript.copy(enabled = true, treeUri = uriString))
        }
        refreshDigest()
    }

    fun setDynamicIslandEnabled(enabled: Boolean) {
        core.settings.update { it.copy(dynamicIslandEnabled = enabled) }
    }

    fun setGlobalFloatingOrbEnabled(enabled: Boolean) {
        core.settings.update { it.copy(globalFloatingOrbEnabled = enabled) }
    }

    fun setFloatingOrbEdgeSnap(enabled: Boolean) {
        core.settings.update { it.copy(floatingOrbEdgeSnap = enabled) }
    }

    fun setFloatingOrbIdleOpacity(opacity: Float) {
        core.settings.update { it.copy(floatingOrbIdleOpacity = opacity) }
    }

    fun setTranscriptEnabled(enabled: Boolean) {
        core.settings.update { it.copy(transcript = it.transcript.copy(enabled = enabled)) }
    }

    fun setCloudTranscribe(enabled: Boolean) {
        core.settings.update { it.copy(transcript = it.transcript.copy(cloudTranscribe = enabled)) }
    }

    fun synthesizeRule() {
        if (_synthesizing.value) return
        _synthesizing.value = true
        viewModelScope.launch {
            val result = try {
                core.synthesizer.synthesize()
            } finally {
                _synthesizing.value = false
            }
            result.onFailure { _statusBanner.value = it.message ?: uiString(R.string.ui_sunaro_view_model_could_not_generate_rule_proposal) }
        }
    }

    private val ruleWrites = Mutex()

    internal fun saveRuleChange(onSaved: () -> Unit = {}, write: () -> Boolean) {
        viewModelScope.launch {
            val saved = ruleWrites.withLock { withContext(Dispatchers.IO) { write() } }
            if (saved) onSaved() else postBanner(getApplication<Application>().getString(R.string.rule_save_failed))
        }
    }

    fun approveProposal(id: String) = saveRuleChange { core.ruleBook.approve(id) }
    fun rejectProposal(id: String) = saveRuleChange { core.ruleBook.reject(id) }
    fun rollbackRules(version: Int) = saveRuleChange { core.ruleBook.rollbackTo(version) }

    fun toggleRule(ruleId: String, current: RuleState) {
        val next = if (current == RuleState.ACTIVE) RuleState.DORMANT else RuleState.ACTIVE
        saveRuleChange { core.ruleBook.setRuleState(ruleId, next) }
    }

    fun feedback(paramKey: String?, fb: Feedback) {
        if (!paramKey.isNullOrBlank()) saveRuleChange { core.tuner.feedback(paramKey, fb) }
        if (fb == Feedback.REJECT_TOO_EAGER) core.comfort.reset()
    }

    fun feedbackOnNotice(lineId: String, paramKey: String?, fb: Feedback) {
        if (fb == Feedback.REJECT_TOO_EAGER) core.comfort.reset()
        if (paramKey.isNullOrBlank()) {
            core.conversation.markNoticeFeedback(lineId, fb.name)
        } else {
            saveRuleChange(onSaved = { core.conversation.markNoticeFeedback(lineId, fb.name) }) {
                core.tuner.feedback(paramKey, fb)
            }
        }
    }

    fun retryFailedTurn(session: String, lineId: String, prompt: String) {
        core.conversation.retryLastTurn(lineId, prompt, session)?.let { notice ->
            showBanner(getApplication<Application>().getString(notice))
        }
    }

    fun setComfortDim(dim: Float) {
        val prev = core.comfort.state.value.dim
        core.comfort.setDim(dim)
        manualComfortSlide(prev, dim, "ui_dim_zero")
    }

    fun setComfortWarmth(warmth: Float) {
        val prev = core.comfort.state.value.warmth
        core.comfort.setWarmth(warmth)
        manualComfortSlide(prev, warmth, "ui_warm_zero")
    }

    private fun manualComfortSlide(previous: Float, value: Float, zero: String) {
        if (previous == value) return
        val action = when {
            previous > 0.02f && value <= 0.02f -> zero
            value > previous -> "ui_comfort_increase"
            else -> "ui_comfort_adjust"
        }
        core.tuner.observeUserManualAction("l1.comfort", action)
    }

    fun resetComfort() {
        core.comfort.reset()
        core.tuner.observeUserManualAction("l1.comfort", "ui_comfort_reset")
        core.habitLog.record(HabitKind.MANUAL_CONTROL, "l1.comfort", "手动关闭护眼")
    }

    fun setGlobalComfortOverlay(enabled: Boolean) {
        core.settings.update { it.copy(globalComfortOverlay = enabled) }
    }

    fun actuators(): List<ActuatorInfo> = core.actuators.list(includeL2 = settings.value.showAdvancedTiers)

    fun isDshGoInstalled(): Boolean = dshGoBridge()?.isInstalled() == true
    fun resolvedDshGoPackage(): String? = dshGoBridge()?.resolvedPackage()
    fun openDshGo(): Boolean = dshGoBridge()?.launchPartner() == true
    fun openDshGoGitHub(): Boolean = dshGoBridge()?.openGitHub() == true

    fun setDshGoPackage(pkg: String) {
        core.settings.update { it.copy(dshGoPackage = pkg.trim()) }
    }

    fun handoff(task: AgentTask, onResult: (HandoffResult) -> Unit) {
        viewModelScope.launch {
            val result = core.agents.primary()?.handoff(task) ?: HandoffResult.NotInstalled("DSH-GO")
            onResult(result)
        }
    }

    fun hasSavedApiKey(): Boolean = core.secrets.has(SecretStore.KEY_BRAIN_API)

    private val apiChanges = Mutex()

    internal fun switchHomeModel(expected: BrainConfig, model: String?, profileId: String? = null) {
        viewModelScope.launch {
            val changed = withContext(Dispatchers.IO) {
                apiChanges.withLock {
                    val book = core.nativeProfiles.book.value
                    when {
                        profileId != null -> book != null && core.nativeProfiles.update(book) { it.select(profileId) }
                        core.settings.current().brain != expected -> false
                        model == null && !core.deepSeekChat.isReady() -> false
                        model != null && model.isNotEmpty() && !hasSavedApiKey() -> false
                        else -> {
                            val next = if (model.isNullOrEmpty()) expected else expected.copy(model = model)
                            if (model != null && model.isNotEmpty() &&
                                ApiChange.inspect(settings.value, next, true, hasSavedVisionApiKey()) != ApiChange.OK)
                                return@withLock false
                            core.settings.update {
                                it.copy(brain = next, preferHomeApi = !model.isNullOrEmpty())
                            }.also { if (it) core.brain.refreshMode() }
                        }
                    }
                }
            }
            if (!changed) showBanner(uiString(R.string.seek_storage_error))
            else if (profileId != null) selectPersona(io.sunaro.app.core.brain.HomePersona.NATIVE)
            else when (settings.value.persona) {
                io.sunaro.app.core.brain.HomePersona.CARD -> Unit
                io.sunaro.app.core.brain.HomePersona.WHALE -> if (!core.brain.whaleReady())
                    selectPersona(io.sunaro.app.core.brain.HomePersona.DEFAULT)
                else -> selectPersona(io.sunaro.app.core.brain.HomePersona.DEFAULT)
            }
        }
    }

    internal suspend fun saveBrain(endpoint: String, model: String, apiKeyInput: String): ApiChange =
        withContext(Dispatchers.IO) {
            apiChanges.withLock {
                val previous = core.settings.current()
                val next = previous.brain.copy(endpoint = endpoint.trim(), model = model.trim())
                val change = ApiChange.inspect(previous, next, hasSavedApiKey(), hasSavedVisionApiKey())
                if (change != ApiChange.OK) return@withLock change
                if (!core.settings.update { it.copy(brain = next) }) return@withLock ApiChange.SAVE_FAILED
                if (apiKeyInput.isNotBlank() && !core.secrets.saveAccount(SecretStore.KEY_BRAIN_API, apiKeyInput.trim())) {
                    core.settings.update { it.copy(brain = previous.brain) }
                    core.brain.refreshMode()
                    return@withLock ApiChange.SAVE_FAILED
                }
                core.brain.refreshMode()
                ApiChange.OK
            }
        }

    fun setStreamReply(enabled: Boolean) {
        core.settings.update { it.copy(streamReply = enabled) }
    }

    internal suspend fun clearApiKey() = withContext(Dispatchers.IO) {
        apiChanges.withLock {
            val destination = core.settings.current().letters.destination
            if (destination.isNotEmpty() && destination != io.sunaro.app.core.letters.LetterTarget.ACCOUNT &&
                !core.settings.update { current ->
                    if (current.letters.destination == destination)
                        current.copy(letters = current.letters.offline()) else current
                }) return@withLock false
            val removed = core.secrets.removeAccount(SecretStore.KEY_BRAIN_API)
            if (removed) core.settings.update { it.copy(preferHomeApi = false) }
            core.brain.refreshMode()
            removed
        }
    }

    // Physical World Hub actions
    fun refreshWorldNodes() {
        viewModelScope.launch { core.world.refreshNodes() }
    }

    fun resolveLight(request: io.sunaro.app.core.world.LightConfirmation, target: PhysicalNode?, makeDefault: Boolean = false) {
        if (!core.conversation.dismissLightRequest(request)) return
        if (request.demo) return
        if (target == null) {
            showBanner(uiString(R.string.ui_sunaro_view_model_canceled_lights_unchanged))
            return
        }
        if (!request.window.claim()) {
            showBanner(uiString(R.string.ui_sunaro_view_model_confirmation_expired_try_again))
            return
        }
        if (target !in request.options || discovery.value.loading || worldNodes.value.singleOrNull {
                it.id == target.id && it.adapterId == target.adapterId
            } != target) {
            showBanner(uiString(R.string.ui_sunaro_view_model_device_changed_refresh_retry))
            return
        }
        if (!makeDefault) return triggerWorldNode(target, request.operation.verb)
        if (!request.allowDefault) return
        val session = activeSessionId.value
        val turn = lines.value
        viewModelScope.launch {
            if (!core.world.chooseDefault(target)) {
                showBanner(getApplication<Application>().getString(R.string.lamp_default_failed))
            } else if (session == activeSessionId.value && turn === lines.value) {
                triggerWorldNode(target, request.operation.verb)
            }
        }
    }

    internal fun chooseDefaultLamp(target: PhysicalNode?) {
        viewModelScope.launch {
            val saved = core.world.chooseDefault(target)
            val message = when {
                !saved -> R.string.lamp_default_failed
                target == null -> R.string.lamp_default_removed
                else -> R.string.lamp_default_saved
            }
            showBanner(getApplication<Application>().getString(message))
        }
    }

    fun triggerWorldNode(node: PhysicalNode, verb: String = "toggle") {
        if (discovery.value.loading || node !in worldNodes.value) {
            showBanner(uiString(R.string.ui_sunaro_view_model_device_changed_refresh_retry))
            return
        }
        viewModelScope.launch {
            val res = core.actuators.dispatch(
                ActionCommand(
                    target = "world:${node.adapterId}",
                    verb = verb,
                    args = node.dispatchParams()
                )
            )
            if (res is ActuatorResult.Done && node.protocol == io.sunaro.app.core.world.WorldProtocol.HOME_ASSISTANT) {
                val refreshed = core.world.refreshNodes()
                _statusBanner.value = if (node.isAvailableLamp()) node.reportedLightResult(verb, refreshed)
                    else node.reportedDeviceResult(verb, refreshed, res.message)
                return@launch
            }
            _statusBanner.value = when (res) {
                is ActuatorResult.Done -> res.message.sanitizeForDisplay()
                is ActuatorResult.Failed -> uiString(R.string.ui_sunaro_view_model_failed_change_unconfirmed, node.name.sanitizeForDisplay(), res.error.sanitizeForDisplay())
                is ActuatorResult.Unavailable -> uiString(R.string.ui_sunaro_view_model_unavailable_no_action_taken, node.name.sanitizeForDisplay(), res.reason.sanitizeForDisplay())
                is ActuatorResult.NeedsPermission -> uiString(R.string.ui_sunaro_view_model_grant_required_system_permission)
            }
        }
    }

    fun setBleEnabled(enabled: Boolean) {
        core.worldConfig.update { it.copy(ble = it.ble.copy(enabled = enabled)) }
        refreshWorldNodes()
    }

    fun setNfcEnabled(enabled: Boolean) {
        core.worldConfig.update { it.copy(nfc = it.nfc.copy(enabled = enabled)) }
        refreshWorldNodes()
    }

    fun bindNfcTag(tagId: String, label: String) {
        val cleanId = tagId.trim().ifBlank { return }
        core.worldConfig.update { cur ->
            val updated = cur.nfc.bindings.filterNot { it.tagId.equals(cleanId, true) } +
                NfcTagBinding(tagId = cleanId, label = label.ifBlank { uiString(R.string.ui_sunaro_view_model_desk_warm_light_tag) })
            cur.copy(nfc = cur.nfc.copy(bindings = updated))
        }
        refreshWorldNodes()
    }

    // Optional L2 Shizuku slot (hidden by default)
    fun setShowAdvancedTiers(show: Boolean) {
        core.settings.update {
            it.copy(showAdvancedTiers = show, l2Enabled = if (!show) false else it.l2Enabled)
        }
    }

    fun setL2Enabled(enabled: Boolean) {
        core.settings.update { it.copy(l2Enabled = enabled) }
    }

    fun l2StatusSummary(): String = core.actuators.l2Bridge.statusSummary()
    fun isL2ServiceAlive(): Boolean = core.actuators.l2Bridge.probe()
    fun hasL2Permission(): Boolean = core.actuators.l2Bridge.hasPermission()
    fun requestL2Permission(): Boolean = core.actuators.l2Bridge.requestPermission()

    private fun dshGoBridge(): DshGoBridge? = core.agents.primary() as? DshGoBridge
}
