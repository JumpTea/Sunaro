// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.live

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import io.sunaro.app.core.vision.LiveFrameSource
import java.io.ByteArrayOutputStream
import java.util.Base64
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.StateFlow

/** Sample the preview clock even when the image has not changed. Always drop stale work. */
internal class LiveFrames(
    private val scope: CoroutineScope,
    private val id: String,
    private val state: StateFlow<CallState?>,
    private val allowed: () -> Boolean,
    private val publish: (String, Long) -> Boolean,
    private val unavailable: () -> Unit,
    private val now: () -> Long = SystemClock::elapsedRealtime
) {
    private var work: Job? = null
    private var nextSampleAt = 0L
    private var latest: String? = null
    private var fromScreen = false
    private var lastAt = 0L
    @Volatile private var epoch = 0L
    private var misses = 0

    fun reset() {
        epoch++
        work?.cancel()
        work = null
        latest = null
        lastAt = 0
        nextSampleAt = 0L
        misses = 0
    }

    /** A visual read is bound to the source active at the instant of the question. */
    class Sample(val image: String, val screen: Boolean, val current: () -> Boolean)
    fun sample(): Sample? {
        val captured = epoch
        val screen = fromScreen
        val image = latest ?: return null
        if (now() - lastAt !in 0L..1_500L) return null
        fun valid() = captured == epoch && state.value?.acceptFrame(id, screen) == true && allowed()
        return if (valid()) Sample(image, screen, ::valid) else null
    }

    fun camera(session: String, source: LiveFrameSource, at: Long) {
        if (session != id) return
        sample(at, screen = false) {
            val data = source.compress()?.base64Data ?: return@sample null
            if (data.length <= OmniProtocol.MAX_IMAGE_CHARS) data else withContext(Dispatchers.Default) {
                val bytes = Base64.getDecoder().decode(data)
                try { encode(bytes) } finally { bytes.fill(0) }
            }
        }
    }

    fun screen(session: String, jpeg: ByteArray, capturedAt: Long) {
        // The projection transfers ownership. Snapshot requests already use
        // their own copy. Also wipe frames dropped before a coroutine starts.
        val job = if (session != id) null else sample(capturedAt, screen = true) {
            withContext(Dispatchers.Default) { encode(jpeg) }
        }
        if (job == null) jpeg.fill(0) else job.invokeOnCompletion { jpeg.fill(0) }
    }

    private fun sample(at: Long, screen: Boolean, compress: suspend () -> String?): Job? {
        fun fresh() = state.value?.acceptFrame(id, screen) == true && allowed() &&
            now() - at in 0L..1_500L
        if (work?.isActive == true || at < nextSampleAt || !fresh()) return null
        nextSampleAt = at + 1_000L
        val request = epoch
        val job = scope.launch {
            val data = try { compress() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
            ensureActive()
            if (request != epoch || !fresh()) return@launch
            if (data == null) {
                epoch++
                latest = null
                if (++misses == 2) unavailable()
                return@launch
            }
            if (state.value?.realtime == true && !publish(data, at)) {
                // A new visual source may briefly be waiting for the first audio
                // packet or the end of the previous source's rate limit.
                if (request == epoch) nextSampleAt = at + 250L
                return@launch
            }
            if (request != epoch || !fresh()) return@launch
            misses = 0
            latest = data
            fromScreen = screen
            lastAt = at
        }
        work = job
        return job
    }

    private fun encode(jpeg: ByteArray): String? {
        if (jpeg.isEmpty() || jpeg.size > 5_000_000) return null
        if (jpeg.size <= 196_608) return Base64.getEncoder().encodeToString(jpeg)
        val image = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return null
        try {
            val bytes = ByteArrayOutputStream()
            for (quality in listOf(69, 55, 38)) {
                bytes.reset()
                if (!image.compress(Bitmap.CompressFormat.JPEG, quality, bytes)) return null
                if (bytes.size() <= 196_608) return Base64.getEncoder().encodeToString(bytes.toByteArray())
            }
            return null
        } finally { image.recycle() }
    }
}
