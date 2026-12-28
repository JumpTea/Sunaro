// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.*
import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.activity.compose.setContent
import io.sunaro.app.appearance.AppearanceConfig
import io.sunaro.app.appearance.OfficialPresets
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.session.LiveRecording
import io.sunaro.app.core.vision.LiveSpeech
import io.sunaro.app.core.voice.RecordedSpeech
import io.sunaro.app.core.voice.SunaroNativeSpeech
import io.sunaro.app.ui.MainActivity
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.SunaroTheme
import io.sunaro.app.ui.vision.CameraConversation
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flow
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Run only on an isolated AVD with both lenses set to "emulated". The fixture has no
 * networking or microphone implementation. Camera2, the controls and history are real.
 */
class LiveVisionLab : Instrumentation() {
    private val stop = CountDownLatch(1)
    private val calls = AtomicInteger()
    private val pairs = AtomicInteger()
    private val speechTurns = AtomicInteger()
    private val captions = AtomicInteger()
    private val releases = AtomicInteger()
    private val failures = AtomicInteger()
    private lateinit var arguments: Bundle
    private val audioStages = StringBuilder()
    @Volatile private var audioStartedAt = 0L

    private fun audioStage(name: String) {
        val elapsed = if (audioStartedAt == 0L) 0L else SystemClock.uptimeMillis() - audioStartedAt
        val line = "$name@${elapsed}ms"
        synchronized(audioStages) {
            if (audioStages.isNotEmpty()) audioStages.append(" -> ")
            audioStages.append(line)
        }
        android.util.Log.i("LiveVisionLab", "audioStart $line")
    }

    private fun audioStageTrace() = synchronized(audioStages) { audioStages.toString() }

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        this.arguments = arguments ?: Bundle()
        start()
    }

    override fun onStart() {
        val result = Bundle()
        try {
            check(BuildConfig.PREVIEW && targetContext.packageName == "io.sunaro.app.preview")
            check(Build.HARDWARE in setOf("ranchu", "goldfish"))
            check(arguments.getString("lab") == "emulated-cameras")
            if (arguments.getString("nimInteraction") == "mandarin") {
                val pcm = targetContext.filesDir.resolve("fixture.pcm")
                check(pcm.length() in 3200L..640000L)
                val data = java.nio.ByteBuffer.wrap(pcm.readBytes()).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                val samples = ShortArray(data.remaining() / 2)
                data.asShortBuffer().get(samples)
                val text = runBlocking {
                    io.sunaro.app.core.voice.MandarinSpeech.transcribe(targetContext, samples)
                }
                check("邮件" in text && ("查看" in text || "今天" in text)) { "No matching mail query" }
                result.putString("verified", "mandarin")
                finish(Activity.RESULT_OK, result)
                return
            }
            arguments.getString("mailRestart")?.let { phase ->
                verifyRestartDraft(targetContext, phase)
                result.putString("lab", "mail-restart-$phase")
                finish(Activity.RESULT_OK, result)
                return
            }
            if (arguments.getString("mailVault") == "true") {
                verifyMailVault(targetContext)
                result.putString("lab", "mail-vault-verified")
                finish(Activity.RESULT_OK, result)
                return
            }
            if (arguments.getString("scanGrant") == "true") {
                verifyScanGrant()
                result.putString("lab", "scan-grant-verified")
                finish(Activity.RESULT_OK, result)
                return
            }
            if (arguments.getString("documents") == "true") {
                verifyNimDocuments(targetContext)
                result.putString("lab", "nim-documents-verified")
                finish(Activity.RESULT_OK, result)
                return
            }
            val activity = startActivitySync(
                Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ) as MainActivity
            if (arguments.getString("nimInteraction") == "audioStart") {
                audioStartedAt = SystemClock.uptimeMillis()
                synchronized(audioStages) { audioStages.setLength(0) }
                audioStage("enter")
                try {
                    val decor = activity.window.decorView
                    val deadline = SystemClock.uptimeMillis() + 20_000
                    var focused = false
                    var attached = false
                    var laidOut = false
                    var rootReady = false
                    audioStage("wait-window")
                    while (true) {
                        focused = activity.hasWindowFocus()
                        attached = decor.isAttachedToWindow
                        laidOut = decor.isLaidOut && decor.width > 0 && decor.height > 0
                        val root = uiAutomation.rootInActiveWindow
                        rootReady = root != null && root.packageName == activity.packageName && root.childCount > 0
                        if (focused && attached && laidOut && rootReady) break
                        if (SystemClock.uptimeMillis() >= deadline) {
                            audioStage("window-timeout focused=$focused attached=$attached laidOut=$laidOut root=$rootReady")
                            error("audioStart window not ready")
                        }
                        Thread.sleep(100)
                    }
                    audioStage("window-ready")
                    val ready = java.util.concurrent.atomic.AtomicBoolean()
                    val listen = java.util.concurrent.Executors.newSingleThreadExecutor { task ->
                        Thread(task, "audioStart-listen").apply { isDaemon = true }
                    }
                    try {
                        audioStage("listen-submit")
                        val pending = listen.submit(java.util.concurrent.Callable<String> {
                            runBlocking {
                                withTimeout(25_000) {
                                    io.sunaro.app.core.voice.MandarinSpeech.listen(targetContext, ready::get,
                                        { ready.set(true); audioStage("ready") }, {}, {})
                                }
                            }
                        })
                        val heard = try {
                            pending.get(30, TimeUnit.SECONDS)
                        } catch (timeout: java.util.concurrent.TimeoutException) {
                            audioStage("listen-timeout")
                            pending.cancel(true)
                            throw timeout
                        } catch (failure: java.util.concurrent.ExecutionException) {
                            audioStage("listen-failure " + (failure.cause?.javaClass?.simpleName ?: "unknown"))
                            throw failure
                        }
                        audioStage("listen-returned")
                        check(ready.get() && heard.isEmpty())
                        audioStage("verified")
                        result.putString("verified", "audioStart")
                    } finally {
                        listen.shutdownNow()
                    }
                } finally {
                    audioStage("closing-activity")
                    runCatching { runOnMainSync { activity.finish() } }
                    audioStage("activity-finished")
                    result.putString("audioStage", audioStageTrace())
                }
                finish(Activity.RESULT_OK, result)
                return
            }
            arguments.getString("nimInteraction")?.let { mode ->
                connectorScreens(activity, mode)
                result.putString("verified", mode)
                finish(Activity.RESULT_OK, result)
                return
            }
            if (arguments.getString("connectorScreens") == "true") {
                connectorScreens(activity)
                finish(Activity.RESULT_OK, result)
                return
            }
            if (arguments.getString("pageSearch") == "true") {
                runPageLab(activity)
                finish(Activity.RESULT_OK, result)
                return
            }
            if (arguments.getString("mailInbox") == "true") {
                runInboxLab(activity, arguments.getString("combined") == "true",
                    arguments.getString("diskFixture") == "true")
                finish(Activity.RESULT_OK, result)
                return
            }
            if (arguments.getString("calendarRecovery") == "true") {
                val core = (targetContext.applicationContext as io.sunaro.app.core.CoreHost).core
                val service = core.letters
                val now = System.currentTimeMillis()
                val notice = io.sunaro.app.core.digest.InfoItem("fixture", io.sunaro.app.core.digest.InfoSourceKind.NOTIFICATION,
                    "com.google.android.gm", "Demo", "NimOfflineMeeting", "明天 10:30 开会", now)
                val access = io.sunaro.app.core.digest.InboxAccess(notifications = true)
                val draft = MeetingSource.drafts(listOf(notice), access, now).single()
                val current = { step: AppStep -> MeetingSource.current(step, listOf(notice), access, now) }
                runBlocking {
                    val flow = service.state.value.workflow
                    check(flow.steps.isEmpty() && !flow.pending)
                    val queue = checkNotNull(service.tools.update(flow, additions = listOf(draft), currentMail = current))
                    checkNotNull(service.tools.update(queue, WorkflowAction.RESERVE, currentMail = current))
                }
                runOnMainSync { activity.finish() }
                result.putString("lab", "calendar-recovery")
                finish(Activity.RESULT_OK, result)
                return
            }
            if (arguments.getString("article") == "true") {
                articleFixture(activity)
                result.putString("lab", "article-verified")
                finish(Activity.RESULT_OK, result)
                return
            }
            if (arguments.getString("nim") == "true") {
                nimFixture(activity, arguments.getString("plan") == "true", arguments.getString("memory") == "true",
                    arguments.getString("chat") == "true", arguments.getString("pair") == "true",
                    arguments.getString("setup") == "true", arguments.getString("approval") == "true",
                    arguments.getString("history") == "true", arguments.getString("report") == "true",
                    arguments.getString("webReport") == "true", arguments.getString("copyReview") == "true")
                result.putString("lab", "nim-verified")
                finish(Activity.RESULT_OK, result)
                return
            }
            if (arguments.getString("notice") == "true") {
                val core = (targetContext.applicationContext as io.sunaro.app.core.CoreHost).core
                val now = System.currentTimeMillis()
                val store = core.store
                val fixture = io.sunaro.app.core.letters.Mailbox(
                    messages = listOf(
                        io.sunaro.app.core.letters.Letter("明天想练一首新曲子。", now - 3600000, mine = true),
                        io.sunaro.app.core.letters.Letter("我想到一个练琴的小办法。", now, proactive = true),
                        io.sunaro.app.core.letters.Letter("先挑最难的两小节，放慢速度，连着弹顺三次再往下走。", now, proactive = true)
                    ), unread = true
                )
                val serializer = io.sunaro.app.core.letters.Mailbox.serializer()
                val existing = store.read("letters", serializer)
                check(existing == io.sunaro.app.core.letters.Mailbox() ||
                    existing == null && !store.exists("letters") &&
                    !java.io.File(store.fileFor("letters").path + ".bak").exists())
                check(!core.settings.current().letters.enabled)
                check(store.write("letters", serializer, fixture))
                runOnMainSync { activity.finish() }
                waitForIdleSync()
                io.sunaro.app.core.letters.LetterDelivery(targetContext).notifyUser()
                result.putString("lab", "synthetic-letters")
                finish(Activity.RESULT_OK, result)
                return
            }
            val testVoice = arguments.getString("voice") == "true"
            runOnMainSync {
                val viewModel = SunaroViewModel(activity.application)
                val router = BrainRouter(CameraProvider(), MimicBrain())
                activity.setContent {
                    SunaroTheme(OfficialPresets.duskDaylight, AppearanceConfig(), { }) {
                        CameraConversation(
                            viewModel, preferVoice = testVoice, onVoiceMic = {},
                            onCloseCamera = stop::countDown, onEnd = stop::countDown,
                            router = router, makeSpeech = { _, record -> SyntheticSpeech(record) }
                        )
                    }
                }
            }
            result.putString("lab", "ready")
            sendStatus(1, result)
            check(stop.await(7, TimeUnit.MINUTES))
            runOnMainSync { activity.finish() }
            result.putInt("jpegRequests", calls.get())
            result.putInt("comparisons", pairs.get())
            result.putInt("voiceTurns", speechTurns.get())
            result.putInt("captionTicks", captions.get())
            result.putInt("released", releases.get())
            check(failures.get() == 0)
            result.putString("lab", "finished")
            finish(Activity.RESULT_OK, result)
        } catch (error: Exception) {
            result.putString("errorType", error.javaClass.simpleName)
            if (arguments.getString("nimInteraction") != null) {
                val frame = error.stackTrace.firstOrNull {
                    it.fileName == "NimPlanPauseInteraction.kt" || it.fileName == "NimRoutineTrustInteraction.kt" ||
                        it.fileName == "NimProfileBaseInteraction.kt"
                } ?: error.stackTrace.firstOrNull { it.fileName == "NimInteraction.kt" || it.fileName == "NimConnectorScreens.kt" }
                result.putString("stepFile", frame?.fileName ?: "unknown")
                result.putInt("stepLine", frame?.lineNumber ?: -1)
            }
            if (arguments.getString("calendarRecovery") == "true") {
                result.putInt("checkLine", error.stackTrace.firstOrNull { it.fileName == "LiveVisionLab.kt" }?.lineNumber ?: -1)
            }
            if (arguments.getString("nimInteraction") == "audioStart") {
                result.putInt("checkLine", error.stackTrace.firstOrNull { it.fileName == "LiveVisionLab.kt" }?.lineNumber ?: -1)
                result.putString("audioStage", audioStageTrace())
            }
            if (arguments.getString("mailVault") == "true") {
                result.putInt("checkLine", error.stackTrace.firstOrNull {
                    it.fileName == "MailVaultLab.kt"
                }?.lineNumber ?: -1)
            }
            if (arguments.getString("scanGrant") == "true") {
                // IO coroutine frames can omit the caller. Never return exception messages or URIs.
                val frame = error.stackTrace.firstOrNull {
                    it.fileName == "ScanGrantLab.kt" || it.fileName == "VisualMaterial.kt"
                }
                result.putString("checkFile", frame?.fileName ?: "unknown")
                result.putInt("checkLine", frame?.lineNumber ?: -1)
            }
            if (arguments.getString("documents") == "true") {
                result.putInt("checkLine", error.stackTrace.firstOrNull {
                    it.fileName == "NimDocumentsLab.kt"
                }?.lineNumber ?: -1)
            }
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private inner class CameraProvider : BrainProvider {
        override val mode = BrainMode.CLOUD
        override fun isReady() = true
        override fun visionTarget() = VisionTarget.from(BrainConfig("https://fixture.invalid/v1", "本机验证"))
        override fun stream(request: BrainRequest) = flow {
            val turn = request.turns.last()
            if (!request.validVisionTurn() || request.purpose != BrainPurpose.LIVE_VISION ||
                turn.images.any { !isCameraJpeg(it) }
            ) {
                failures.incrementAndGet()
                error("invalid frame")
            }
            calls.incrementAndGet()
            if (request.compareFrames) pairs.incrementAndGet()
            val answer = when {
                request.compareFrames -> "本机测试已收到较早和当前两张画面。"
                "请结合当前画面回答" in turn.content -> "这段本机测试回答用于检查字幕、朗读和打断。"
                else -> "本机测试已收到模拟器画面。"
            }
            delay(120)
            emit(BrainChunk.Token(answer.take(4)))
            delay(180)
            emit(BrainChunk.Token(answer.drop(4)))
            emit(BrainChunk.Done)
        }
        private fun isCameraJpeg(frame: ImageAttachment): Boolean {
            val bytes = Base64.getDecoder().decode(frame.base64Data)
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            return options.outMimeType == "image/jpeg" && options.outWidth in 1..896 && options.outHeight in 1..896
        }
    }

    private inner class SyntheticSpeech(private val record: LiveRecording?) : LiveSpeech {
        private val playback = SunaroNativeSpeech(targetContext)
        private var asked = false

        override suspend fun listen(level: (Float) -> Unit): String {
            if (asked) awaitCancellation()
            delay(2800)
            asked = true
            level(0.6f)
            record?.sound(silence(1), "wav", input = true)
            delay(300)
            return "这是什么颜色"
        }

        override suspend fun speak(text: String, caption: (String) -> Unit, interrupt: () -> Unit) {
            speechTurns.incrementAndGet()
            val wav = silence(6)
            record?.sound(wav, "wav", input = false, text = text)
            playback.playSynthesizedBytes(wav, "wav") { position, duration ->
                val length = (text.length * position / duration).toInt().coerceIn(1, text.length)
                captions.incrementAndGet()
                caption(text.take(length))
            }.getOrThrow()
        }

        private fun silence(seconds: Int): ByteArray {
            var bytes = ByteArray(0)
            RecordedSpeech(16000, 1, 16) { bytes = it }.apply {
                append(ByteArray(seconds * 32000))
                finish()
            }
            return bytes
        }

        override fun close() {
            playback.releaseAll()
            releases.incrementAndGet()
        }
    }
}
