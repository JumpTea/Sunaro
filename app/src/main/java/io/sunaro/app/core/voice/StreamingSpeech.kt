// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.voice

import io.sunaro.app.core.session.LiveRecording
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import io.sunaro.app.core.store.CoreHttp
import io.sunaro.app.core.brain.DeepSeekChat
import io.sunaro.app.core.brain.speech
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import okhttp3.*
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.ByteString
import org.json.JSONObject
import java.io.IOException
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/** Marks call-mode playback so cloud TTS follows the active communication device. */
internal object CallAudioScope : AbstractCoroutineContextElement(CallAudioScopeKey)
internal object CallAudioScopeKey : CoroutineContext.Key<CallAudioScope>

/** Pure audio profile shared by cloud playback and call ringback; testable without Android audio devices. */
internal data class VoiceAudioProfile(val usage: Int, val contentType: Int)

internal fun voiceAudioProfile(communication: Boolean) = VoiceAudioProfile(
    usage = if (communication) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_MEDIA,
    contentType = AudioAttributes.CONTENT_TYPE_SPEECH
)

internal fun voiceAudioUsage(communication: Boolean): Int = voiceAudioProfile(communication).usage

internal fun voiceCallAudio(communication: Boolean, context: CoroutineContext = EmptyCoroutineContext): Boolean =
    communication || context[CallAudioScopeKey] != null

internal fun voiceAudioAttributes(communication: Boolean): AudioAttributes {
    val profile = voiceAudioProfile(communication)
    return AudioAttributes.Builder()
        .setUsage(profile.usage)
        .setContentType(profile.contentType)
        .build()
}

/** A turn has one socket and one player. Only stable text prefixes are submitted. */
internal class SpokenPrefix {
    var text = ""
        private set
    private var lastNonFinalSnapshot: String? = null

    fun append(snapshot: String, final: Boolean): String {
        if (!final) {
            if (snapshot == lastNonFinalSnapshot) return ""
            lastNonFinalSnapshot = snapshot
        }
        val stable = if (final) snapshot else snapshot.substringBefore('<').substringBefore('`').substringBefore('[')
        if (!stable.startsWith(text)) return ""
        val tail = stable.drop(text.length)
        val stop = tail.indexOfLast { it in "，。！？；、,!?;：\n" }
        val count = when {
            final -> tail.length
            stop >= 0 -> stop + 1
            // Feed an initial Chinese phrase without waiting for a long first sentence.
            text.isEmpty() && tail.length >= 9 && tail.take(9).all { it in '一'..'鿿' } -> 8
            tail.length >= 18 -> tail.indexOfLast { it == ' ' }.takeIf { it > 0 }?.plus(1) ?: (tail.length - 1)
            else -> 0
        }
        val part = tail.take(count).dropLastWhile { it.isHighSurrogate() }
        text += part
        return part
    }

    fun caption(played: Long, total: Long?) = captionAt(text, played, total)
}

internal data class VoiceText(val text: String, val final: Boolean)

internal suspend fun streamDeepSeek(
    cfg: VoiceConfig, key: String, input: ReceiveChannel<VoiceText>, firstFrame: () -> Unit,
    caption: (String) -> Unit, recording: LiveRecording? = null, communication: Boolean = false
) = withContext(Dispatchers.IO) {
    val frames = Channel<ByteString>(96)
    val clock = PcmCaptionClock()
    val url = VoiceConfig.DEFAULT_DEEPSEEK_TTS.toHttpUrl().newBuilder()
        .addQueryParameter("format", "pcm")
        .addQueryParameter("voice_id", cfg.ttsVoice.ifBlank { "stella" }).build()
    val req = Request.Builder().url(url).header("Authorization", "Bearer $key").build()
    val socket = CoreHttp.shared.newBuilder().retryOnConnectionFailure(false).followRedirects(false).build().newWebSocket(req, object : WebSocketListener() {
        private var started = false
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (!started && bytes.size > 0) {
                started = true
                firstFrame()
            }
            if (bytes.size % 2 != 0) {
                frames.close(IOException("音频帧不完整"))
                return
            }
            clock.feed(bytes)
            if (!frames.trySend(bytes).isSuccess) frames.close(IOException("音频缓冲已满"))
        }
        override fun onMessage(webSocket: WebSocket, text: String) {
            val result = runCatching { JSONObject(text) }.getOrNull() ?: return
            if (result.optString("event") == "finish") {
                clock.finish()
                frames.close(if (result.optString("code") == "success") null else IOException("合成中断"))
            }
        }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            frames.close(if (t is java.net.UnknownHostException) t else IOException("语音连接中断"))
        }
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            frames.close(IOException("语音连接已关闭"))
        }
    })
    val prefix = SpokenPrefix()
    try {
        coroutineScope {
            launch {
                for (update in input) {
                    val part = synchronized(prefix) { prefix.append(update.text, update.final) }
                    if (part.isNotEmpty()) check(socket.send(JSONObject().put("event", "text").put("text", part).toString()))
                }
                check(socket.send("""{"event":"finish_text"}"""))
            }
            playPcm(frames, prefix, clock, recording, communication, caption)
        }
    } finally {
        socket.cancel()
        frames.cancel()
    }
}

internal suspend fun DeepSeekChat.speakAccount(
    text: String, voice: String, caption: (String) -> Unit, recording: LiveRecording? = null,
    communication: Boolean = false
) = coroutineScope {
    val frames = Channel<ByteString>(12)
    val clock = PcmCaptionClock()
    val prefix = SpokenPrefix().apply { append(text, true) }
    launch(Dispatchers.IO) {
        try {
            speech(text, voice) { clock.feed(it); frames.send(it) }
            clock.finish()
        }
        finally { frames.close() }
    }
    try { playPcm(frames, prefix, clock, recording, communication, caption) }
    finally { frames.cancel() }
}

internal suspend fun playPcm(
    frames: ReceiveChannel<ByteString>, prefix: SpokenPrefix, clock: PcmCaptionClock? = null,
    recording: LiveRecording? = null, communication: Boolean = false, caption: (String) -> Unit
) = withContext(Dispatchers.IO) {
    val callAudio = voiceCallAudio(communication, currentCoroutineContext())
    val save = RecordedSpeech.from(recording) { synchronized(prefix) { prefix.text } }
    var player: AudioTrack? = null
    try {
        coroutineScope {
            var written = 0L
            var shown = ""
            var previousHead = 0L
            fun advance(track: AudioTrack, total: Long? = null) {
                val head = track.playbackHeadPosition.toLong()
                if (head <= previousHead && (total == null || head < total)) return
                previousHead = head
                val next = synchronized(prefix) {
                    clock?.caption(prefix.text, head) ?: prefix.caption(head, total)
                }
                if (next.length > shown.length) {
                    shown = next
                    caption(next)
                }
            }
            var ticker: Job? = null
            while (isActive) {
                val block = withTimeoutOrNull(30_000L) { frames.receiveCatching() } ?: throw IOException("语音超时")
                block.exceptionOrNull()?.let { throw it }
                val bytes = block.getOrNull()?.toByteArray() ?: break
                if (bytes.isEmpty()) continue
                if (bytes.size % 2 != 0) throw IOException("音频帧不完整")
                val track = player ?: newTrack(callAudio).also { output ->
                    player = output
                    output.play()
                    // Playback continues while the next network packet is in flight.
                    ticker = launch {
                        while (isActive) {
                            advance(output)
                            delay(if (shown.isEmpty()) 8 else 20)
                        }
                    }
                }
                var offset = 0
                var stalled = 0
                while (offset < bytes.size) {
                    ensureActive()
                    val n = track.write(bytes, offset, minOf(1920, bytes.size - offset), AudioTrack.WRITE_NON_BLOCKING)
                    check(n >= 0)
                    if (n == 0) {
                        if (++stalled >= 400) throw IOException("播放无响应")
                        delay(10)
                    } else stalled = 0
                    if (n > 0) save?.append(bytes, offset, n)
                    offset += n
                    written += n
                }
            }
            ticker?.cancelAndJoin()
            val track = player ?: throw IOException("没有音频")
            withTimeoutOrNull(4000L) {
                while (track.playbackHeadPosition < written / 2) {
                    advance(track, written / 2)
                    delay(16L)
                }
                true
            } ?: throw IOException("播放超时")
            advance(track, written / 2)
            if (shown.isEmpty()) throw IOException("合成音频无有效声音")
        }
    } finally {
        player?.let { track ->
            track.discardPlayback()
            track.release()
        }
        save?.finish()
    }
}

internal fun AudioTrack.discardPlayback() {
    runCatching { pause() }
    runCatching { flush() }
    runCatching { stop() }
}

internal fun newTrack(communication: Boolean = false): AudioTrack {
    val channel = AudioFormat.CHANNEL_OUT_MONO
    val format = AudioFormat.ENCODING_PCM_16BIT
    return AudioTrack.Builder()
        .setAudioAttributes(voiceAudioAttributes(communication))
        .setAudioFormat(AudioFormat.Builder().setSampleRate(24000).setChannelMask(channel).setEncoding(format).build())
        .setBufferSizeInBytes(maxOf(5760, AudioTrack.getMinBufferSize(24000, channel, format)))
        .setTransferMode(AudioTrack.MODE_STREAM).build().also { track ->
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                runCatching {
                    if (track.startThresholdInFrames > 1440) track.setStartThresholdInFrames(1440)
                }
            }
        }
}
