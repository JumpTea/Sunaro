// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import android.app.NotificationManager
import android.os.SystemClock
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioTrack
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.sunaro.app.ui.theme.*
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.rememberReduceMotion
import kotlinx.coroutines.*
import io.sunaro.app.core.voice.VoiceAudioRecorder
import io.sunaro.app.core.voice.VoiceLiveController
import io.sunaro.app.core.voice.voiceAudioAttributes
import android.Manifest
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

@Composable
internal fun NimConversation(vm: SunaroViewModel, connector: ConnectorChat,
    collapsed: Boolean, collapse: (Boolean) -> Unit, record: (String) -> Unit,
    onTool: (String, io.sunaro.app.core.brain.AgentIntent?) -> Unit,
    onEditInText: (String) -> Unit = {}, close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val voice = vm.core.voiceLive
    val plan = remember { voice.nimSpeechPlan() }
    val speech = remember { context.preferredSpeech() }
    val callTarget = remember { vm.core.letters.target() }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val service = vm.core.letters
    val settings by vm.settings.collectAsStateWithLifecycle()
    val box by service.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val sessions = remember { CallSessionCoordinator(scope) }
    var started by remember { mutableStateOf(false) }
    // Permission granted from this screen refreshes the setup. Freeze it for the whole call.
    var grant by remember { mutableStateOf(settings.letters) }
    var recipientAtStart by remember { mutableStateOf<ProjectRecipient?>(null) }
    LaunchedEffect(settings.letters) { if (!started) grant = settings.letters }
    val recipient = if (started) recipientAtStart else ProjectRecipient.from(grant, service.target())
    var askedMic by remember { mutableStateOf(false) }
    var connecting by remember { mutableStateOf(false) }
    var active by remember { mutableStateOf<Job?>(null) }
    val duplex = plan?.config?.fullDuplex == true
    var captionsOnly by remember { mutableStateOf(false) }
    var connected by remember { mutableStateOf(false) }
    var muted by remember { mutableStateOf(false) }
    CallRingback(started && !connected, muted)
    val log = remember { NimCallLog() }
    val route = remember { CallRoute(context.getSystemService(AudioManager::class.java)) }
    var routeLabel by remember { mutableStateOf(route.currentLabel()) }
    var routeNote by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(started) {
        if (started) {
            routeLabel = route.currentLabel()
            route.observe { latest -> routeLabel = latest }
        }
    }
    LaunchedEffect(routeNote) {
        val note = routeNote ?: return@LaunchedEffect
        delay(2600)
        if (routeNote == note) routeNote = null
    }
    var elapsed by remember { mutableStateOf("连接中…") }
    val window = LocalWindowInfo.current
    fun now() = SystemClock.elapsedRealtime()
    var status by remember { mutableIntStateOf(0) }
    var granted by remember { mutableStateOf(context.micGranted()) }
    var transcript by remember { mutableStateOf("") }
    var reply by remember { mutableStateOf("") }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        granted = it && context.micGranted()
        if (!sessions.ended) status = if (granted) 0 else R.string.nim_dictation_denied
        voice.refreshPermission()
    }
    fun finishCall(reason: String? = null) {
        if (!sessions.end()) return
        active = null
        route.release()
        if (started) log.finish(now(), reason)?.let(record)
        close()
    }
    val end by rememberUpdatedState<(String?) -> Unit> { finishCall(it) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE && started) end("切换到后台，通话已结束")
            if (event == Lifecycle.Event.ON_RESUME) {
                granted = context.micGranted()
                voice.refreshPermission()
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            if (sessions.end()) {
                route.release()
                if (started) log.finish(now(), "离开通话")?.let(record)
            }
            lifecycle.removeObserver(observer)
        }
    }
    fun allowed() = lifecycle.currentState == Lifecycle.State.RESUMED && window.isWindowFocused &&
        context.micGranted() && !service.state.value.paused && vm.settings.value.letters == grant &&
        recipient != null && recipient.target == callTarget && callTarget == service.target() &&
        plan != null && plan.matches(voice.nimSpeechPlan())
    LaunchedEffect(started, settings.letters, recipient, box.paused, window.isWindowFocused) {
        if (started && (grant != settings.letters || (recipient != null && recipient.target != service.target()))) {
            finishCall("授权已变更，通话已结束")
            return@LaunchedEffect
        }
        if (!started) return@LaunchedEffect
        while (isActive) {
            if (!allowed()) {
                finishCall("通话已中断，请检查权限和应用状态")
                break
            }
            if (log.ready) elapsed = log.duration(now())
            delay(250)
        }
    }
    fun canStartCall() = allowed() && speech.issue == null && speech.component == null
    suspend fun CoroutineScope.callWork(token: Long) {
        active = coroutineContext.job
        var tts: TextToSpeech? = null
        var listener: DictationListener? = null
        var preparingSpeech = true
        try {
            status = R.string.nim_dictation_wait
            if (plan?.speakOrigin == null) {
                val ready = CompletableDeferred<Int>()
                val engine = TextToSpeech(context) { ready.complete(it) }
                tts = engine
                val ttsReady = withTimeoutOrNull(4500) { ready.await() } == TextToSpeech.SUCCESS
                val locale = if (speech.mandarin) java.util.Locale.SIMPLIFIED_CHINESE else java.util.Locale.getDefault()
                val voices = if (!ttsReady) emptyList() else (listOfNotNull(engine.voice, engine.defaultVoice) + engine.voices.orEmpty())
                    .distinctBy { it.name }
                    .filter { !it.isNetworkConnectionRequired && it.locale.language == locale.language }
                    .sortedByDescending { it.locale == locale }
                captionsOnly = voices.none { engine.setVoice(it) == TextToSpeech.SUCCESS }
                if (!captionsOnly) engine.setAudioAttributes(AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build())
            }
            preparingSpeech = false
            while (isActive && allowed()) {
                val heard = CompletableDeferred<Pair<String?, Int?>>()
                listener = DictationListener({
                    if (isActive && allowed()) {
                        status = it
                        if (it == R.string.nim_dictation_listening) {
                            log.connect(now())
                            connected = true
                            elapsed = log.duration(now())
                        }
                    }
                }, { partial ->
                    if (isActive && allowed() && !heard.isCompleted) transcript = partial
                }) { words, issue -> heard.complete(words to issue) }
                listener.start(context, speech)
                val (words, issue) = withTimeout(if (speech.cloud != null) 70000L else 30000L) { heard.await() }
                listener.close()
                listener = null
                if (issue != null || words.isNullOrBlank() || words.length > 600) {
                    status = issue ?: R.string.nim_dictation_failed
                    break
                }
                if (!allowed()) break
                transcript = words
                reply = ""
                status = R.string.nim_dictation_processing
                val assessed = VoiceContinuity.assess(words)
                if (assessed.quality == TranscriptQuality.UNCLEAR) {
                    finishCall("转写不够清晰，已转入文字框供核对")
                    onEditInText(words.trim())
                    break
                }
                val resolved = assessed.text
                transcript = resolved
                val local = io.sunaro.app.core.mail.HomeMailRequest.nim(resolved)
                val direct = io.sunaro.app.core.mail.NimRegistry.direct(resolved.trim())
                val slotSwitch = connector.pendingSlot != null && !connector.editing && connector.capture == null &&
                    SlotParser.parseSwitchCommand(resolved) != null
                if ((slotSwitch || direct != null || io.sunaro.app.core.connectors.NimConnectorCommands.isTaskQuery(resolved) ||
                    io.sunaro.app.core.connectors.NimHome.parse(resolved, vm.worldNodes.value) != null) &&
                    !connector.editing) {
                    finishCall(if (assessed.corrected) "已按纠正后的指令转入文字核对" else "已转到聊天中处理")
                    onTool(resolved, null)
                    break
                }
                val safe = connector.modelInput(resolved, local)
                val intent = safe?.let {
                    service.interpret(it, requireNotNull(recipient), connector.capabilities() + connector.turnContext())
                }
                if (!allowed()) break
                if (intent?.plan(connector.rows.size, connector.rows.indexOf(connector.selected)) != null ||
                    intent?.errand(resolved) != null || intent?.tool in setOf(io.sunaro.app.core.brain.AgentTool.AUTHOR,
                        io.sunaro.app.core.brain.AgentTool.CONTENT, io.sunaro.app.core.brain.AgentTool.SUBJECT)) {
                    finishCall("已转到聊天中处理")
                    onTool(resolved, requireNotNull(intent))
                    break
                }
                if (safe != resolved.trim() || intent == null) {
                    status = R.string.nt_call_failure
                    break
                }
                val answer = withTimeout(90000) {
                    service.voiceAnswer(resolved, grant) { partial ->
                        withContext(Dispatchers.Main.immediate) {
                            if (allowed()) reply = partial
                        }
                    }
                } ?: error("reply")
                if (!allowed()) break
                log.note(words, answer)
                reply = answer
                if (captionsOnly) continue
                status = R.string.nt_speaking
                val finished = CompletableDeferred<Boolean>()
                val spoken = VoiceLiveController.cleanForTts(answer)
                if (spoken.isBlank()) {
                    status = R.string.nt_call_failure
                    break
                }
                val monitor = if (duplex && tts != null) launch {
                    delay(220)
                    if (allowed()) VoiceAudioRecorder(context).monitorBargeIn({}) { finished.complete(false) }
                } else null
                try {
                    withTimeout(120000) {
                        val engine = tts
                        if (engine != null) engine.readAnswer(spoken, finished)
                        else {
                            val output = voice.nimSpeaker(requireNotNull(plan), ::allowed, callAudio = true)
                            try {
                                val playback = launch {
                                    output.speak(spoken, {}) { finished.complete(false) }
                                    finished.complete(true)
                                }
                                if (!finished.await()) playback.cancelAndJoin()
                            } finally {
                                output.close()
                            }
                        }
                    }
                } catch (_: Exception) {
                    ensureActive()
                    captionsOnly = true
                } finally {
                    tts?.stop()
                    monitor?.cancelAndJoin()
                }
                delay(350)
            }
        } catch (_: Exception) {
            ensureActive()
            reply = ""
            status = if (preparingSpeech) R.string.nim_tts_missing else R.string.nt_call_failure
        } finally {
            listener?.close()
            runCatching { tts?.stop() }
            runCatching { tts?.shutdown() }
            if (sessions.sessionFinished(token, coroutineContext.job)) {
                val reason = when (status) {
                    R.string.nim_dictation_empty, R.string.nim_dictation_failed,
                    R.string.nim_dictation_busy, R.string.nim_dictation_language,
                    R.string.nim_mic_silent, R.string.nim_mic_muted, R.string.nim_mic_unavailable,
                    R.string.nim_model_failed, R.string.nim_speech_rejected,
                    R.string.nim_dictation_denied, R.string.nt_call_failure,
                    R.string.nim_speech_probe_failed, R.string.nim_tts_missing, R.string.nim_speech_network,
                    R.string.nim_dictation_unavailable -> context.getString(status)
                    else -> "通话已中断"
                }
                finishCall(reason)
            }
            active = sessions.active
        }
    }
    fun begin() {
        if (speech.issue != null || speech.component != null) return
        if (!started) recipientAtStart = recipient
        val launched = sessions.begin(eligible = ::canStartCall) { token -> callWork(token) }
        if (!launched) return
        started = true
        muted = false
        active = sessions.active
    }
    fun muteCall() {
        if (!started) return
        sessions.mute()
        muted = true
        active = sessions.active
    }
    fun resumeCall() {
        if (!started) return
        val queued = sessions.resume(eligible = ::canStartCall) { token -> callWork(token) }
        if (queued) {
            muted = false
            active = sessions.active
        }
    }
    val resumed by lifecycle.currentStateFlow.collectAsState()
    LaunchedEffect(resumed, window.isWindowFocused, granted, recipient, box.paused, grant) {
        if (started || resumed != Lifecycle.State.RESUMED || !window.isWindowFocused || box.paused ||
            callTarget == null || !grant.useConnectedModel || plan == null || speech.issue != null || speech.component != null) return@LaunchedEffect
        if (service.target() != callTarget || !plan.matches(voice.nimSpeechPlan())) {
            status = R.string.nim_speech_changed
            return@LaunchedEffect
        }
        if (!granted) {
            if (!askedMic) {
                askedMic = true
                try { permission.launch(Manifest.permission.RECORD_AUDIO) }
                catch (_: RuntimeException) { status = R.string.nim_dictation_denied }
            }
            return@LaunchedEffect
        }
        if (recipient == null) {
            if (!connecting) {
                connecting = true
                val before = grant
                service.change { old ->
                    if (old == before && service.target() == callTarget)
                        old.allowModel(callTarget.id, System.currentTimeMillis()) else old
                }
            }
            delay(5000)
            if (!started) status = R.string.nt_call_failure
        } else begin()
    }
    fun switchRoute() {
        val result = route.switch()
        routeLabel = result.label
        routeNote = when {
            result.failed -> "音频切换失败，仍为${result.label}"
            result.changed -> "已切换到${result.label}"
            else -> "当前已是${result.label}"
        }
    }
    fun restoreModel() {
        val target = callTarget ?: return
        val before = grant
        service.change { old ->
            if (old == before && service.target() == target)
                old.allowModel(target.id, System.currentTimeMillis()) else old
        }
    }
    val reduceMotion = rememberReduceMotion()
    val palette = rememberCallPalette()
    val fontScale = LocalDensity.current.fontScale
    BackHandler {
        if (started && !collapsed) collapse(true) else finishCall()
    }
    if (collapsed) {
        CollapsedCallPill(palette, muted, connected, elapsed) { collapse(false) }
        return
    }
    val engineLabel = if (started && !captionsOnly) when {
        plan?.listenOrigin != null && plan?.speakOrigin != null -> "云端语音"
        plan?.listenOrigin != null -> "云端听写 · 本机朗读"
        plan?.speakOrigin != null -> "本机听写 · 云端朗读"
        else -> "本机语音"
    } else null
    val setup: CallSetup? = when {
        started -> null
        callTarget == null -> CallSetup.Message(stringResource(R.string.mail_config))
        !grant.useConnectedModel -> CallSetup.RestoreModel
        box.paused -> CallSetup.Message(stringResource(R.string.task_pause_hint))
        plan == null || speech.component != null -> CallSetup.Message(stringResource(R.string.nim_speech_missing))
        speech.issue != null -> CallSetup.Message(stringResource(requireNotNull(speech.issue)))
        !granted && status == R.string.nim_dictation_denied -> CallSetup.RequestMic
        else -> CallSetup.Connecting
    }
    DotCallScreen(
        palette = palette,
        started = started,
        connected = connected,
        muted = muted,
        elapsed = elapsed,
        active = active != null && !muted,
        shape = grant.shape,
        statusText = if (status != 0) stringResource(status) else null,
        engineLabel = engineLabel,
        routeLabel = routeLabel,
        routeNote = routeNote,
        canSwitchRoute = Build.VERSION.SDK_INT >= 31,
        onSwitchRoute = ::switchRoute,
        onCollapse = { collapse(true) },
        onHangUp = { finishCall() },
        onToggleMute = { if (muted) resumeCall() else muteCall() },
        canToggle = !sessions.ended,
        reduceMotion = reduceMotion,
        fontScale = fontScale,
        captionsNotice = if (started && captionsOnly) "朗读暂不可用，回复将以文字显示" else null,
        transcript = transcript,
        reply = reply,
        setup = setup,
        onRestoreModel = ::restoreModel,
        onRequestMic = {
            try { permission.launch(Manifest.permission.RECORD_AUDIO) }
            catch (_: RuntimeException) { status = R.string.nim_dictation_denied }
        },
        onEditText = {
            val text = transcript
            finishCall("已转入文字核对")
            if (text.isNotBlank()) onEditInText(text)
        },
        onClose = { finishCall() }
    )
}

@Immutable
private data class CallPalette(
    val start: Color,
    val end: Color,
    val middle: Color,
    val bottom: Color,
    val ink: Color,
    val glow: Color,
    val control: Color,
    val controlInk: Color,
    val controlEdge: Color,
    val danger: Color,
    val onDanger: Color
)

private sealed interface CallSetup {
    data class Message(val text: String) : CallSetup
    data object RestoreModel : CallSetup
    data object RequestMic : CallSetup
    data object Connecting : CallSetup
}

private fun callChroma(base: Color, minSaturation: Float, value: Float): Color {
    val hsv = FloatArray(3)
    android.graphics.Color.RGBToHSV(
        (base.red * 255f).roundToInt().coerceIn(0, 255),
        (base.green * 255f).roundToInt().coerceIn(0, 255),
        (base.blue * 255f).roundToInt().coerceIn(0, 255), hsv
    )
    hsv[1] = maxOf(hsv[1], minSaturation)
    hsv[2] = value
    return Color(android.graphics.Color.HSVToColor(hsv))
}

private fun contrastRatio(a: Color, b: Color): Float {
    val first = a.luminance() + 0.05f
    val second = b.luminance() + 0.05f
    return maxOf(first, second) / minOf(first, second)
}

/** Picks the brighter or darker call ink across the whole gradient, including dynamic palettes. */
private fun callInk(start: Color, middle: Color, bottom: Color): Color {
    val dark = Color(0xFF141317)
    val light = Color(0xFFF7F5F2)
    fun worst(ink: Color) = minOf(contrastRatio(ink, start), contrastRatio(ink, middle), contrastRatio(ink, bottom))
    return if (worst(dark) >= worst(light)) dark else light
}

@Composable
private fun rememberCallPalette(): CallPalette {
    val c = MaterialTheme.colorScheme
    val dark = LocalSunaroVisuals.current.isDark
    return remember(c.primary, c.tertiary, c.background, dark) {
        if (dark) {
            val start = callChroma(c.primary, 0.88f, 0.68f)
            val end = callChroma(c.tertiary, 0.80f, 0.56f)
            val bottom = lerp(end, c.background, 0.52f)
            val middle = lerp(start, end, 0.46f)
            CallPalette(
                start = start, end = end, middle = middle, bottom = bottom,
                ink = callInk(start, middle, bottom), glow = Color(0xFFFFD7B8),
                control = Color(0xFF24161A).copy(alpha = 0.72f), controlInk = Color(0xFFF7F5F2),
                controlEdge = Color(0xFFF7F5F2).copy(alpha = 0.24f),
                danger = Color(0xFFD9233C), onDanger = Color.White
            )
        } else {
            val start = callChroma(c.primary, 0.82f, 0.98f)
            val end = callChroma(c.tertiary, 0.72f, 0.96f)
            val middle = lerp(start, end, 0.42f)
            CallPalette(
                start = start, end = end, middle = middle, bottom = end,
                ink = callInk(start, middle, end), glow = Color(0xFFFFF4E6),
                control = Color(0xFFFFF8F1).copy(alpha = 0.90f), controlInk = Color(0xFF141317),
                controlEdge = Color(0xFF141317).copy(alpha = 0.14f),
                danger = Color(0xFFD9233C), onDanger = Color.White
            )
        }
    }
}

@Composable
private fun CollapsedCallPill(palette: CallPalette, muted: Boolean, connected: Boolean, elapsed: String,
    onExpand: () -> Unit) {
    Box(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(palette.middle, palette.bottom)))
            .safeDrawingPadding().padding(top = 6.dp),
        contentAlignment = Alignment.TopCenter
    ) {
        val state = when {
            muted -> "麦克风已静音"
            connected -> "通话中"
            else -> "正在连接"
        }
        Row(
            Modifier.heightIn(min = 48.dp).clip(CircleShape)
                .background(Brush.horizontalGradient(listOf(palette.start, palette.end)))
                .border(1.dp, palette.ink.copy(alpha = 0.16f), CircleShape)
                .clickable(role = Role.Button, onClickLabel = "展开通话", onClick = onExpand)
                .semantics { stateDescription = state }
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SunaroIcon(SunaroIcons.Handset, null, tint = palette.ink, size = 18.dp)
            Text(if (muted) "已静音 · $elapsed" else "返回通话 · $elapsed", color = palette.ink,
                style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun DotCallScreen(
    palette: CallPalette, started: Boolean, connected: Boolean, muted: Boolean, elapsed: String,
    active: Boolean, shape: Int, statusText: String?, engineLabel: String?, routeLabel: String,
    routeNote: String?, canSwitchRoute: Boolean, onSwitchRoute: () -> Unit, onCollapse: () -> Unit,
    onHangUp: () -> Unit, onToggleMute: () -> Unit, canToggle: Boolean, reduceMotion: Boolean,
    fontScale: Float, captionsNotice: String?, transcript: String, reply: String, setup: CallSetup?,
    onRestoreModel: () -> Unit, onRequestMic: () -> Unit, onEditText: () -> Unit, onClose: () -> Unit
) {
    val dark = LocalSunaroVisuals.current.isDark
    val ambient = LocalSunaroVisuals.current.microFx.breathingGlow && !reduceMotion
    BoxWithConstraints(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(
                0f to palette.start, 0.46f to palette.middle, 1f to palette.bottom
            ))
            .drawBehind {
                if (size.minDimension <= 0f) return@drawBehind
                drawRect(
                    Brush.radialGradient(
                        colors = listOf(palette.glow.copy(alpha = if (dark) 0.16f else 0.24f),
                            palette.glow.copy(alpha = 0f)),
                        center = Offset(size.width * 0.34f, size.height * 0.22f),
                        radius = size.minDimension * 0.82f
                    )
                )
                val veil = if (palette.ink.luminance() > 0.5f) Color.Black else Color.White
                drawRect(Brush.verticalGradient(
                    0f to veil.copy(alpha = 0.12f), 0.36f to veil.copy(alpha = 0.04f),
                    1f to veil.copy(alpha = 0.24f)
                ))
            }
            .safeDrawingPadding()
    ) {
        val landscape = maxWidth > maxHeight && maxWidth >= 440.dp
        val short = maxHeight < 560.dp
        val tight = landscape || short || fontScale > 1.2f
        val hasCaptions = transcript.isNotBlank() || reply.isNotBlank()
        val avatarSize = (maxHeight * when {
            landscape -> 0.32f
            hasCaptions -> 0.18f
            tight -> 0.22f
            else -> 0.26f
        }).coerceIn(76.dp, 208.dp)
        val spacing = if (tight) 8.dp else 16.dp
        val scrollHeader = maxHeight < 200.dp
        val header: @Composable () -> Unit = {
            if (started) CallTopBar(
                palette, routeLabel, canSwitchRoute, compactLabel = tight || fontScale > 1.15f,
                onSwitchRoute = onSwitchRoute, onCollapse = onCollapse
            )
        }
        Column(Modifier.fillMaxSize()) {
            if (!scrollHeader) header()
            if (landscape) {
                Row(
                    Modifier.weight(1f).fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(
                        Modifier.weight(0.82f).fillMaxHeight().verticalScroll(rememberScrollState())
                            .padding(vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(spacing, Alignment.CenterVertically)
                    ) {
                        if (scrollHeader) header()
                        CallIdentity(palette, shape, active, started && !connected, avatarSize, started,
                            connected, elapsed, engineLabel, ambient)
                    }
                    Column(Modifier.weight(1.18f).fillMaxHeight()) {
                        Column(
                            Modifier.weight(1f).fillMaxWidth()
                                .verticalScroll(rememberScrollState(), reverseScrolling = started)
                                .padding(vertical = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)
                        ) {
                            CallDetails(palette, started, muted, statusText, routeNote, captionsNotice,
                                transcript, reply, setup, tight, onRestoreModel, onRequestMic,
                                onEditText = onEditText, onClose = onClose)
                        }
                        if (started) DotCallControls(
                            palette, routeLabel, canSwitchRoute, onSwitchRoute, onHangUp, muted, canToggle,
                            onToggleMute, compact = short, iconsOnly = scrollHeader,
                            modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 2.dp)
                        )
                    }
                }
            } else {
                Column(
                    // Keep the latest line visible while allowing manual scrollback.
                    Modifier.weight(1f).fillMaxWidth()
                        .verticalScroll(rememberScrollState(), reverseScrolling = started)
                        .padding(horizontal = 18.dp, vertical = spacing),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(spacing, Alignment.CenterVertically)
                ) {
                    if (scrollHeader) header()
                    CallIdentity(palette, shape, active, started && !connected, avatarSize, started,
                        connected, elapsed, engineLabel, ambient)
                    CallDetails(palette, started, muted, statusText, routeNote, captionsNotice,
                        transcript, reply, setup, tight, onRestoreModel, onRequestMic,
                        onEditText = onEditText, onClose = onClose)
                }
                if (started) DotCallControls(
                    palette, routeLabel, canSwitchRoute, onSwitchRoute, onHangUp, muted, canToggle,
                    onToggleMute, compact = short, iconsOnly = scrollHeader,
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                        .padding(horizontal = 8.dp, vertical = if (short) 2.dp else 14.dp)
                )
            }
        }
    }
}

@Composable
private fun CallTopBar(palette: CallPalette, routeLabel: String, canSwitchRoute: Boolean,
    compactLabel: Boolean, onSwitchRoute: () -> Unit, onCollapse: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TextButton(
            onClick = onCollapse, modifier = Modifier.heightIn(min = 48.dp),
            colors = ButtonDefaults.textButtonColors(contentColor = palette.ink),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
        ) {
            SunaroIcon(SunaroIcons.ChevronDown, null, size = 20.dp)
            Spacer(Modifier.width(4.dp))
            Text(if (compactLabel) "收起" else "收起通话", style = MaterialTheme.typography.labelLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            RouteBadge(palette, routeLabel, canSwitchRoute, onSwitchRoute)
        }
    }
}

@Composable
private fun RouteBadge(palette: CallPalette, routeLabel: String, canSwitch: Boolean, onSwitch: () -> Unit) {
    val interaction = if (canSwitch)
        Modifier.clickable(role = Role.Button, onClickLabel = "切换音频路由", onClick = onSwitch)
    else Modifier
    Row(
        Modifier.heightIn(min = 48.dp).clip(CircleShape).background(palette.control)
            .border(1.dp, palette.controlEdge, CircleShape).then(interaction)
            .semantics(mergeDescendants = true) {
                contentDescription = "音频路由：$routeLabel"
            }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        SunaroIcon(SunaroIcons.Waveform, null, size = 16.dp, tint = palette.controlInk)
        Text("音频路由 · $routeLabel", style = MaterialTheme.typography.labelMedium, color = palette.controlInk,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.clearAndSetSemantics {})
    }
}

@Composable
private fun CallIdentity(palette: CallPalette, shape: Int, active: Boolean, connecting: Boolean,
    avatarSize: Dp, started: Boolean, connected: Boolean, elapsed: String, engineLabel: String?,
    ambient: Boolean) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        DotCallAvatar(shape, active, connecting, avatarSize, palette, ambient)
        Text("Nim", style = MaterialTheme.typography.headlineMedium, color = palette.ink,
            fontWeight = FontWeight.SemiBold, maxLines = 1)
        if (started) {
            Text(if (connected) elapsed else "正在连接…", style = MaterialTheme.typography.titleMedium,
                color = palette.ink, maxLines = 1)
            if (engineLabel != null) Text(engineLabel, style = MaterialTheme.typography.labelMedium,
                color = palette.ink.copy(alpha = 0.88f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun DotCallAvatar(shape: Int, active: Boolean, connecting: Boolean, diameter: Dp,
    palette: CallPalette, ambient: Boolean) {
    val animate = active && ambient
    val wave = if (animate) {
        val pulse = rememberInfiniteTransition(label = "dot_call_glow")
        pulse.animateFloat(
            0f, 1f,
            infiniteRepeatable(tween(if (connecting) 1350 else 2400, easing = FastOutSlowInEasing),
                RepeatMode.Reverse),
            label = "dot_call_radius"
        )
    } else null
    Box(Modifier.size(diameter), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val phase = wave?.value ?: 0.35f
            val radius = size.minDimension * (0.43f + 0.055f * phase)
            drawCircle(palette.glow.copy(alpha = 0.14f - 0.06f * phase), radius)
            drawCircle(palette.glow.copy(alpha = 0.34f - 0.16f * phase), radius,
                style = Stroke(1.dp.toPx()))
            drawCircle(palette.glow.copy(alpha = 0.22f), size.minDimension * 0.38f)
        }
        Jelly(shape, Modifier.fillMaxSize(0.72f), lively = animate, interactive = ambient)
    }
}

@Composable
private fun CallDetails(palette: CallPalette, started: Boolean, muted: Boolean, statusText: String?,
    routeNote: String?, captionsNotice: String?, transcript: String, reply: String, setup: CallSetup?,
    compact: Boolean, onRestoreModel: () -> Unit, onRequestMic: () -> Unit,
    onEditText: () -> Unit, onClose: () -> Unit) {
    Column(
        Modifier.widthIn(max = 520.dp).fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (routeNote != null) Text(
            routeNote, style = MaterialTheme.typography.bodySmall, color = palette.ink, textAlign = TextAlign.Center,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
        )
        if (captionsNotice != null) Text(
            captionsNotice, style = MaterialTheme.typography.bodySmall, color = palette.ink.copy(alpha = 0.9f),
            textAlign = TextAlign.Center
        )
        if (transcript.isNotBlank()) {
            CallCaptionCard("你", transcript, palette, compact)
            if (started) {
                TextButton(
                    onClick = onEditText,
                    modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.textButtonColors(contentColor = palette.ink)
                ) { Text("转文字核对") }
            }
        }
        if (reply.isNotBlank()) CallCaptionCard("Nim", reply, palette, compact)
        if (started) {
            when {
                muted -> Text(
                    "麦克风已静音", style = MaterialTheme.typography.bodyMedium, color = palette.ink,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
                statusText != null -> Text(
                    statusText, style = MaterialTheme.typography.bodyMedium, color = palette.ink,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        } else {
            if (statusText != null) Text(
                statusText, style = MaterialTheme.typography.bodyMedium, color = palette.ink,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
            )
            when (setup) {
                is CallSetup.Message -> Text(
                    setup.text, style = MaterialTheme.typography.bodyMedium, color = palette.ink,
                    textAlign = TextAlign.Center
                )
                CallSetup.RestoreModel -> Column(
                    Modifier.widthIn(max = 360.dp).clip(RoundedCornerShape(28.dp))
                        .background(palette.control)
                        .border(1.dp, palette.controlEdge, RoundedCornerShape(28.dp))
                        .padding(horizontal = 20.dp, vertical = if (compact) 12.dp else 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text("模型聊天已关闭", style = MaterialTheme.typography.titleMedium,
                        color = palette.controlInk, fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center)
                    Text("也可在 Nim 设置中恢复", style = MaterialTheme.typography.bodyMedium,
                        color = palette.controlInk.copy(alpha = 0.80f), textAlign = TextAlign.Center)
                    Button(onClick = onRestoreModel, modifier = Modifier.heightIn(min = 50.dp),
                        shape = CircleShape, colors = ButtonDefaults.buttonColors(
                            containerColor = palette.controlInk, contentColor = palette.control.copy(alpha = 1f)
                        )) {
                        SunaroIcon(SunaroIcons.Sparkle, null, size = 18.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("恢复模型聊天", textAlign = TextAlign.Center)
                    }
                }
                CallSetup.RequestMic -> DotPillButton("重新请求麦克风", palette, onRequestMic)
                CallSetup.Connecting -> if (statusText == null) Text(
                    "正在连接…", style = MaterialTheme.typography.bodyMedium, color = palette.ink
                )
                null -> Unit
            }
            TextButton(
                onClick = onClose, modifier = Modifier.heightIn(min = 48.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = palette.ink)
            ) { Text("返回聊天") }
        }
    }
}

@Composable
private fun CallCaptionCard(label: String, text: String, palette: CallPalette, compact: Boolean) {
    Surface(
        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp),
        color = palette.control, contentColor = palette.controlInk,
        border = BorderStroke(1.dp, palette.controlEdge)
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = if (compact) 8.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
                color = palette.controlInk.copy(alpha = 0.80f), maxLines = 1)
            Text(text, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun DotPillButton(text: String, palette: CallPalette, onClick: () -> Unit) {
    Box(
        Modifier.heightIn(min = 48.dp).clip(CircleShape).background(palette.control)
            .border(1.dp, palette.controlEdge, CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(text, color = palette.controlInk, style = MaterialTheme.typography.labelLarge,
            maxLines = 2, textAlign = TextAlign.Center)
    }
}

@Composable
private fun DotCallControls(palette: CallPalette, routeLabel: String, canSwitch: Boolean,
    onSwitch: () -> Unit, onHangUp: () -> Unit, muted: Boolean, canToggle: Boolean,
    onToggle: () -> Unit, compact: Boolean, iconsOnly: Boolean, modifier: Modifier = Modifier) {
    val slot = if (iconsOnly) 48.dp else if (compact) 60.dp else 72.dp
    Row(
        modifier.widthIn(max = if (canSwitch) 376.dp else 264.dp).fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        if (canSwitch) DotAction(
            label = routeLabel, description = "切换音频路由，当前$routeLabel",
            icon = if (routeLabel == "听筒") SunaroIcons.Handset else SunaroIcons.Waveform,
            enabled = true, container = palette.control, content = palette.controlInk,
            edge = palette.controlEdge, slot = slot, palette = palette, onClick = onSwitch
        )
        DotAction(
            label = "挂断", description = "挂断通话", icon = SunaroIcons.Handset, enabled = true,
            container = palette.danger, content = palette.onDanger,
            edge = palette.onDanger.copy(alpha = 0.62f), slot = slot, palette = palette,
            hangUp = true, onClick = onHangUp
        )
        DotAction(
            label = if (muted) "恢复" else "静音",
            description = if (muted) "恢复麦克风" else "静音麦克风",
            icon = if (muted) SunaroIcons.Play else SunaroIcons.Mic, enabled = canToggle,
            container = if (muted) palette.controlInk else palette.control,
            content = if (muted) palette.control.copy(alpha = 1f) else palette.controlInk,
            edge = palette.controlEdge, slot = slot, palette = palette, onClick = onToggle
        )
    }
}

@Composable
private fun RowScope.DotAction(label: String, description: String, icon: ImageVector, enabled: Boolean,
    container: Color, content: Color, edge: Color, slot: Dp, palette: CallPalette,
    hangUp: Boolean = false, onClick: () -> Unit) {
    val diameter = if (hangUp) slot else (slot - 8.dp).coerceAtLeast(48.dp)
    Column(Modifier.weight(1f).padding(horizontal = 4.dp).clip(RoundedCornerShape(24.dp))
        .clickable(enabled = enabled, role = Role.Button, onClickLabel = description, onClick = onClick)
        .semantics {
            contentDescription = label
            if (!enabled) disabled()
        }, horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.height(slot), contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(diameter).clip(CircleShape)
                    .background(if (enabled) container else container.copy(alpha = 0.55f))
                    .border(1.dp, edge, CircleShape),
                contentAlignment = Alignment.Center
            ) {
                SunaroIcon(
                    icon, null, modifier = if (hangUp) Modifier.rotate(135f) else Modifier,
                    tint = if (enabled) content else content.copy(alpha = 0.55f),
                    size = if (hangUp) 28.dp else 24.dp
                )
            }
        }
        if (slot > 48.dp) Text(label, style = MaterialTheme.typography.labelLarge, color = palette.ink, maxLines = 1,
            overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            modifier = Modifier.clearAndSetSemantics {})
    }
}

/**
 * Owns the single call session job. Mute invalidates and cancels the live session immediately;
 * its stale finalizer can never end the call or clear a newer session. Resume waits for the
 * cancelled session to finish releasing audio/network resources before starting a new one.
 */
internal class CallSessionCoordinator(private val scope: CoroutineScope) {
    private var activeJob: Job? = null
    private var transitionJob: Job? = null
    private var retiringJob: Job? = null
    private var liveToken: Long? = null
    private var nextToken = 0L
    var muted: Boolean = false
        private set
    var ended: Boolean = false
        private set
    val active: Job? get() = activeJob

    fun begin(eligible: () -> Boolean, body: suspend CoroutineScope.(Long) -> Unit): Boolean {
        if (ended || muted || activeJob != null || transitionJob?.isActive == true) return false
        if (retiringJob?.isActive == true) return false
        if (!eligible()) return false
        launchNow(body)
        return true
    }

    private fun launchNow(body: suspend CoroutineScope.(Long) -> Unit) {
        val token = ++nextToken
        liveToken = token
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) { body(token) }
        activeJob = job
        job.start()
    }

    fun mute(): Boolean {
        if (ended || muted) return false
        muted = true
        liveToken = null
        val job = activeJob
        activeJob = null
        transitionJob?.cancel()
        transitionJob = null
        if (job != null) {
            job.cancel()
            retiringJob = job
        }
        return true
    }

    fun resume(eligible: () -> Boolean, body: suspend CoroutineScope.(Long) -> Unit): Boolean {
        if (ended || !muted) return false
        muted = false
        val previous = transitionJob
        transitionJob = scope.launch {
            previous?.join()
            val retiring = retiringJob
            if (retiring != null) {
                retiring.join()
                if (retiringJob === retiring) retiringJob = null
            }
            if (ended || muted || activeJob != null || !eligible()) return@launch
            launchNow(body)
        }
        return true
    }

    /** True only when this token is still the live, unmuted session and may end the call. */
    fun sessionFinished(token: Long, job: Job): Boolean {
        if (activeJob === job) activeJob = null
        if (liveToken != token) return false
        liveToken = null
        return !ended && !muted
    }

    /** Idempotent end: only the first caller gets true and performs release/recording. */
    fun end(): Boolean {
        if (ended) return false
        ended = true
        muted = true
        liveToken = null
        val job = activeJob
        activeJob = null
        transitionJob?.cancel()
        transitionJob = null
        job?.cancel()
        retiringJob = null
        return true
    }
}

internal object CallRingbackPolicy {
    const val TONE_MS = 570L
    const val PERIOD_MS = 2600L
    const val MAX_REPEATS = 6
    val STREAM = AudioManager.STREAM_VOICE_CALL

    fun audible(ringerMode: Int, streamMuted: Boolean, streamVolume: Int, interruptionFilter: Int): Boolean {
        if (ringerMode != AudioManager.RINGER_MODE_NORMAL) return false
        if (streamMuted || streamVolume <= 0) return false
        return when (interruptionFilter) {
            NotificationManager.INTERRUPTION_FILTER_PRIORITY,
            NotificationManager.INTERRUPTION_FILTER_NONE,
            NotificationManager.INTERRUPTION_FILTER_ALARMS -> false
            else -> true
        }
    }

    fun shouldRing(connecting: Boolean, muted: Boolean, ringerMode: Int, streamMuted: Boolean,
        streamVolume: Int, interruptionFilter: Int): Boolean = connecting && !muted &&
        audible(ringerMode, streamMuted, streamVolume, interruptionFilter)
}

private const val RINGBACK_SAMPLE_RATE = 24_000

internal fun ringbackPcm(sampleRate: Int = RINGBACK_SAMPLE_RATE,
    durationMs: Long = CallRingbackPolicy.TONE_MS, frequencyHz: Double = 440.0): ShortArray {
    val count = (sampleRate.toLong() * durationMs / 1000L).toInt().coerceAtLeast(0)
    val fade = minOf(count / 8, sampleRate / 100)
    return ShortArray(count) { i ->
        val envelope = when {
            fade > 0 && i < fade -> i.toDouble() / fade
            fade > 0 && i >= count - fade -> (count - 1 - i).toDouble() / fade
            else -> 1.0
        }
        (sin(2.0 * PI * frequencyHz * i / sampleRate) * 0.22 * envelope * Short.MAX_VALUE).toInt().toShort()
    }
}

/** Ringback uses the same voice-communication route as call TTS and stays silent when muted/DND. */
@Composable
private fun CallRingback(connecting: Boolean, muted: Boolean) {
    val context = LocalContext.current
    LaunchedEffect(connecting, muted) {
        if (!connecting || muted) return@LaunchedEffect
        val audio = context.getSystemService(AudioManager::class.java) ?: return@LaunchedEffect
        val notifications = runCatching { context.getSystemService(NotificationManager::class.java) }.getOrNull()
        fun audible(): Boolean = runCatching {
            CallRingbackPolicy.audible(
                audio.ringerMode,
                audio.isStreamMute(CallRingbackPolicy.STREAM),
                audio.getStreamVolume(CallRingbackPolicy.STREAM),
                notifications?.currentInterruptionFilter ?: NotificationManager.INTERRUPTION_FILTER_ALL
            )
        }.getOrDefault(false)
        if (!audible()) return@LaunchedEffect
        val pcm = ringbackPcm()
        repeat(CallRingbackPolicy.MAX_REPEATS) {
            ensureActive()
            if (muted || !audible()) return@LaunchedEffect
            playRingbackBurst(pcm)
            delay((CallRingbackPolicy.PERIOD_MS - CallRingbackPolicy.TONE_MS).coerceAtLeast(0L))
        }
    }
}

private suspend fun playRingbackBurst(pcm: ShortArray) = withContext(Dispatchers.IO) {
    val format = AudioFormat.Builder()
        .setSampleRate(RINGBACK_SAMPLE_RATE)
        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
        .build()
    val track = runCatching {
        AudioTrack.Builder()
            .setAudioAttributes(voiceAudioAttributes(communication = true))
            .setAudioFormat(format)
            .setBufferSizeInBytes(pcm.size * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
    }.getOrNull() ?: return@withContext
    try {
        if (track.state != AudioTrack.STATE_INITIALIZED) return@withContext
        track.write(pcm, 0, pcm.size)
        track.play()
        delay(CallRingbackPolicy.TONE_MS)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
    } finally {
        runCatching { track.stop() }
        runCatching { track.release() }
    }
}

internal fun callRouteLabel(type: Int?): String = when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "听筒"
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "扬声器"
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "蓝牙"
    AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> "蓝牙"
    AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "有线耳机"
    AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> "USB 音频"
    else -> "系统默认"
}

private class CallRoute(private val audio: AudioManager?) {
    data class SwitchResult(val label: String, val changed: Boolean, val failed: Boolean = false)
    private var overridden = false
    private var unregister: (() -> Unit)? = null

    fun currentLabel(): String {
        if (Build.VERSION.SDK_INT < 31) return "系统默认"
        return runCatching { callRouteLabel(audio?.communicationDevice?.type) }.getOrDefault("系统默认")
    }

    fun observe(onChange: (String) -> Unit) {
        if (Build.VERSION.SDK_INT < 31 || audio == null || unregister != null) return
        val manager = audio ?: return
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        val listener = AudioManager.OnCommunicationDeviceChangedListener { device ->
            val label = callRouteLabel(device?.type)
            if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) onChange(label)
            else main.post { onChange(label) }
        }
        val executor = java.util.concurrent.Executor { it.run() }
        unregister = runCatching {
            manager.addOnCommunicationDeviceChangedListener(executor, listener)
            val remove: () -> Unit = { runCatching { manager.removeOnCommunicationDeviceChangedListener(listener) } }
            remove
        }.getOrNull()
    }

    fun switch(): SwitchResult {
        val current = currentLabel()
        if (Build.VERSION.SDK_INT < 31 || audio == null) return SwitchResult(current, false, true)
        val manager = audio ?: return SwitchResult(current, false, true)
        return runCatching {
            val devices = manager.availableCommunicationDevices
            val order = listOf(
                AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_USB_DEVICE
            )
            val ordered = order.mapNotNull { type -> devices.firstOrNull { it.type == type } }
                .distinctBy { callRouteLabel(it.type) }
            val currentType = manager.communicationDevice?.type
            val index = ordered.indexOfFirst { it.type == currentType }
            val next = when {
                ordered.isEmpty() -> null
                index < 0 -> ordered.first()
                else -> ordered[(index + 1) % ordered.size]
            }
            if (next == null || !manager.setCommunicationDevice(next)) {
                SwitchResult(current, false, true)
            } else {
                overridden = true
                val label = callRouteLabel(next.type)
                SwitchResult(label, label != current, false)
            }
        }.getOrElse { SwitchResult(current, false, true) }
    }

    fun release() {
        runCatching { unregister?.invoke() }
        unregister = null
        if (Build.VERSION.SDK_INT >= 31 && overridden) runCatching { audio?.clearCommunicationDevice() }
        overridden = false
    }
}

private suspend fun TextToSpeech.readAnswer(text: String, finished: CompletableDeferred<Boolean>) {
    val id = java.util.UUID.randomUUID().toString()
    setOnUtteranceProgressListener(object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit
        override fun onDone(utteranceId: String?) { if (utteranceId == id) finished.complete(true) }
        @Suppress("OVERRIDE_DEPRECATION")
        override fun onError(utteranceId: String?) { if (utteranceId == id) finished.completeExceptionally(IllegalStateException("tts")) }
    })
    check(speak(text, TextToSpeech.QUEUE_FLUSH, null, id) == TextToSpeech.SUCCESS)
    finished.await()
}
