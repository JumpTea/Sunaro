// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.sunaro.app.R
import io.sunaro.app.core.letters.DictationDraft
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.rememberActionHaptic
import kotlinx.coroutines.*
import io.sunaro.app.core.emanator
import io.sunaro.app.core.voice.LiveSpeechPlan
import io.sunaro.app.core.voice.MandarinSpeech
import io.sunaro.app.core.voice.SpeechFailure
import io.sunaro.app.core.voice.microphoneIssue

internal fun Context.micGranted() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
    PackageManager.PERMISSION_GRANTED

internal fun Context.useMandarin() = resources.configuration.locales[0].language == "zh"
internal fun Context.supportsDictation() = useMandarin() || (Build.VERSION.SDK_INT >= 31 &&
    runCatching { SpeechRecognizer.isOnDeviceRecognitionAvailable(this) }.getOrDefault(false))

internal data class SpeechRoute(
    val component: ComponentName? = null, val label: String = "", val issue: Int? = null, val mandarin: Boolean = false,
    val cloud: LiveSpeechPlan? = null
)

// Bind a specific service only after disclosure. Never pick a random installed assistant.
@Suppress("DEPRECATION")
internal fun Context.speechRoute(): SpeechRoute = try {
    if (useMandarin()) SpeechRoute(mandarin = true)
    else if (supportsDictation()) {
        SpeechRoute()
    } else {
        val intent = Intent(android.speech.RecognitionService.SERVICE_INTERFACE)
        val configured = android.provider.Settings.Secure.getString(contentResolver, "voice_recognition_service")
            ?.let(ComponentName::unflattenFromString)
        val candidates = packageManager.queryIntentServices(intent, PackageManager.GET_RESOLVED_FILTER).filter {
            it.serviceInfo.exported && it.serviceInfo.enabled && it.serviceInfo.applicationInfo.enabled
        }
        val explicit = candidates.singleOrNull {
            configured == ComponentName(it.serviceInfo.packageName, it.serviceInfo.name)
        }
        val service = (explicit ?: candidates.singleOrNull {
            it.isDefault || it.filter?.hasCategory(Intent.CATEGORY_DEFAULT) == true
        })?.serviceInfo
        if (service == null) SpeechRoute(issue = if (candidates.isEmpty()) R.string.nim_speech_missing
            else R.string.nim_speech_ambiguous)
        else SpeechRoute(ComponentName(service.packageName, service.name),
            service.applicationInfo.loadLabel(packageManager).toString().take(40))
    }
} catch (_: RuntimeException) {
    SpeechRoute(issue = R.string.nim_speech_probe_failed)
}

internal interface SpeechSession {
    fun start(context: Context, route: SpeechRoute = SpeechRoute())
    fun stop()
    fun close()
}

internal interface SpeechInput {
    fun route(context: Context): SpeechRoute
    fun create(status: (Int) -> Unit, partial: (String) -> Unit, level: (Float) -> Unit,
        finish: (String?, Int?) -> Unit): SpeechSession
}

internal fun Context.preferredSpeech(): SpeechRoute {
    val plan = emanator().voiceLive.nimSpeechPlan() ?: return SpeechRoute(issue = R.string.nim_speech_missing)
    return if (plan.listenOrigin != null) SpeechRoute(label = plan.listenOrigin, cloud = plan)
        else speechRoute()
}

private object AndroidSpeechInput : SpeechInput {
    override fun route(context: Context) = context.preferredSpeech()
    override fun create(status: (Int) -> Unit, partial: (String) -> Unit, level: (Float) -> Unit,
        finish: (String?, Int?) -> Unit) = DictationListener(status, partial, level, finish)
}

internal val LocalSpeechInput = staticCompositionLocalOf<SpeechInput> { AndroidSpeechInput }

/** One listener per attempt. Invalidate the listener before releasing the recognizer. */
internal class DictationListener(
    private val status: (Int) -> Unit,
    private val partial: ((String) -> Unit)? = null,
    private val level: (Float) -> Unit = {},
    private val finish: (String?, Int?) -> Unit
) : RecognitionListener, SpeechSession {
    private var engine: SpeechRecognizer? = null
    private var app: Context? = null
    private var capture: Job? = null
    @Volatile private var ending = false
    private fun denied() = app?.microphoneIssue() ?: R.string.nim_speech_rejected

    override fun start(context: Context, route: SpeechRoute) {
        app = context.applicationContext
        context.microphoneIssue()?.let { finish(null, it); return }
        route.cloud?.let { plan ->
            val task = CoroutineScope(Dispatchers.Main.immediate).launch(start = CoroutineStart.LAZY) {
                try {
                    var ready = false
                    val ui = android.os.Handler(android.os.Looper.getMainLooper())
                    val text = context.emanator().voiceLive.dictate(plan, { ending }, { rms ->
                        ui.post {
                            if (isActive) {
                                if (!ready) {
                                    ready = true
                                    status(R.string.nim_dictation_listening)
                                }
                                level(rms)
                            }
                        }
                    }, { status(R.string.nim_dictation_processing) })
                    if (isActive) finish(text, if (text.isNullOrBlank()) R.string.nim_dictation_empty else null)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    if (isActive) finish(null, context.microphoneIssue() ?: R.string.nim_speech_network)
                }
            }
            capture = task
            task.start()
            return
        }
        if (route.mandarin) {
            val task = CoroutineScope(Dispatchers.Main.immediate).launch(start = CoroutineStart.LAZY) {
                try {
                    val text = MandarinSpeech.listen(context, { ending },
                        { status(R.string.nim_dictation_listening) }, level, { partial?.invoke(it) })
                    if (isActive) finish(text, if (text.isBlank()) R.string.nim_dictation_empty else null)
                } catch (e: SpeechFailure) {
                    if (isActive) finish(null, e.messageId)
                }
            }
            capture = task
            task.start()
            return
        }
        if (route.issue != null || (route.component == null && !context.supportsDictation()) ||
            (route.component != null && context.speechRoute().component != route.component)) {
            finish(null, route.issue ?: if (route.component == null) R.string.nim_dictation_unavailable
                else R.string.nim_speech_probe_failed)
            return
        }
        try {
            // A preference flag alone does not require a provider to avoid the network.
            val service = when {
                route.component != null -> SpeechRecognizer.createSpeechRecognizer(context, route.component)
                Build.VERSION.SDK_INT >= 31 -> SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                else -> return finish(null, R.string.nim_speech_missing)
            }
            engine = service
            service.setRecognitionListener(this)
            service.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, partial != null)
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            })
        } catch (_: SecurityException) {
            finish(null, denied())
        } catch (_: RuntimeException) {
            finish(null, R.string.nim_dictation_failed)
        }
    }

    override fun stop() {
        ending = true
        try { engine?.stopListening() } catch (_: RuntimeException) { finish(null, R.string.nim_dictation_failed) }
    }

    /** A new call modality cannot take the microphone until the recorder's finally block returns. */
    suspend fun closeAndJoin() {
        val previous = capture
        close()
        if (previous != null) withContext(NonCancellable) { previous.join() }
    }

    override fun close() {
        capture?.cancel()
        capture = null
        val current = engine ?: return
        engine = null
        runCatching { current.cancel() }
        runCatching { current.destroy() }
    }

    override fun onReadyForSpeech(params: Bundle?) {
        if (engine != null) status(R.string.nim_dictation_listening)
    }
    override fun onBeginningOfSpeech() {
        if (engine != null) status(R.string.nim_dictation_listening)
    }
    override fun onRmsChanged(rmsdB: Float) {
        if (engine != null && rmsdB.isFinite()) level(((rmsdB + 2f) / 14f).coerceIn(0f, 1f))
    }
    override fun onBufferReceived(buffer: ByteArray?) = Unit
    override fun onEndOfSpeech() {
        if (engine != null) status(R.string.nim_dictation_processing)
    }
    override fun onError(error: Int) {
        if (engine == null) return
        finish(null, when (error) {
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_NETWORK -> R.string.nim_speech_network
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> denied()
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> R.string.nim_dictation_empty
            SpeechRecognizer.ERROR_AUDIO, SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> R.string.nim_dictation_busy
            else -> if (Build.VERSION.SDK_INT >= 31 && (error == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ||
                error == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)) R.string.nim_dictation_language
                else R.string.nim_dictation_failed
        })
    }
    override fun onResults(results: Bundle?) {
        if (engine != null)
            finish(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull(), null)
    }
    override fun onPartialResults(partialResults: Bundle?) {
        if (engine == null) return
        partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let {
            partial?.invoke(it.take(600).dropLastWhile(Char::isHighSurrogate))
        }
    }
    override fun onEvent(eventType: Int, params: Bundle?) = Unit
}

@Composable
internal fun NimDictationSheet(
    draft: String,
    dismiss: () -> Unit,
    append: (DictationDraft, String) -> Boolean
) {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val route = remember(context) { context.preferredSpeech() }
    val available = route.cloud != null || context.supportsDictation()
    var granted by remember { mutableStateOf(context.micGranted()) }
    var requested by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Int?>(null) }
    var listener by remember { mutableStateOf<DictationListener?>(null) }
    var attempt by remember { mutableStateOf<DictationDraft?>(null) }
    var review by remember { mutableStateOf<String?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        requested = false
        granted = allowed && context.micGranted()
        message = if (granted) null else R.string.nim_dictation_denied
        // A permission result never starts the microphone.
    }

    fun release() {
        listener?.close()
        listener = null
        attempt?.cancel()
        attempt = null
        review = null
    }
    fun interrupt() {
        if (listener == null) return
        release()
        message = R.string.nim_dictation_interrupted
    }
    fun close() {
        release()
        dismiss()
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) interrupt()
            if (event == Lifecycle.Event.ON_RESUME) granted = context.micGranted()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            release()
        }
    }
    LaunchedEffect(listener) {
        val current = listener ?: return@LaunchedEffect
        delay(30_000)
        if (listener === current) interrupt()
    }
    SunaroSheet(stringResource(R.string.nim_dictation), ::close) {
        val tap = rememberActionHaptic()
        val window = LocalWindowInfo.current
        val focused = window.isWindowFocused
        LaunchedEffect(focused) { if (!focused) interrupt() }
        fun foreground() = window.isWindowFocused && lifecycle.currentState == Lifecycle.State.RESUMED
        Text(stringResource(R.string.nim_dictation_notice, route.cloud?.listenOrigin ?: uiString(R.string.ui_nim_dictation_sheet_local)))
        message?.let {
            Text(stringResource(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        val result = review
        val session = attempt
        when {
            !available -> Text(stringResource(R.string.nim_dictation_unavailable))
            listener != null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            session != null && result != null -> {
                OutlinedTextField(result, { if (it.length <= 4000) review = it }, Modifier.fillMaxWidth(),
                    minLines = 2, maxLines = 6, label = { Text(stringResource(R.string.nim_dictation_edit)) })
                val proposal = session.proposal(draft, result)
                if (!session.matches(draft)) Text(stringResource(R.string.nim_dictation_conflict),
                    color = MaterialTheme.colorScheme.error)
                else if (proposal == null) Text(stringResource(R.string.nim_dictation_full),
                    color = MaterialTheme.colorScheme.error)
                else Button({
                    if (foreground() && result == review && session === attempt) {
                        tap()
                        if (!append(session, result)) message = R.string.nim_dictation_conflict
                    }
                }) { Text(stringResource(R.string.nim_dictation_append, proposal.length)) }
            }
            !granted -> Button({
                if (requested || !foreground()) return@Button
                tap()
                requested = true
                try { permission.launch(Manifest.permission.RECORD_AUDIO) }
                catch (_: RuntimeException) {
                    requested = false
                    message = R.string.nim_dictation_denied
                }
            }, enabled = !requested) { Text(stringResource(R.string.nim_dictation_permission)) }
            else -> Button({
                if (listener != null || !foreground()) return@Button
                granted = context.micGranted()
                val next = DictationDraft(draft)
                if (!next.start(Build.VERSION.SDK_INT, available, granted, foreground(), route.cloud != null || route.mandarin)) {
                    message = if (granted) R.string.nim_dictation_unavailable else R.string.nim_dictation_denied
                    return@Button
                }
                tap()
                attempt = next
                message = R.string.nim_dictation_wait
                val newListener = DictationListener({ message = it }) { text, failure ->
                    if (attempt === next && listener != null) {
                        listener?.close()
                        listener = null
                        granted = context.micGranted()
                        val visible = foreground()
                        review = next.review(text.takeIf { visible && granted })
                        message = when {
                            !visible -> R.string.nim_dictation_interrupted
                            !granted -> R.string.nim_dictation_denied
                            failure != null -> failure
                            review == null -> R.string.nim_dictation_empty
                            else -> null
                        }
                    }
                }
                listener = newListener
                newListener.start(context, route)
            }, enabled = focused) { Text(stringResource(R.string.nim_dictation_start)) }
        }
        TextButton({ if (listener == null) tap(); close() }) {
            Text(stringResource(if (listener == null) R.string.nim_dictation_keyboard else R.string.nim_dictation_cancel))
        }
    }
}
