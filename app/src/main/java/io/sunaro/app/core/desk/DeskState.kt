// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.desk

import android.content.Context
import android.content.Intent
import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.Mood
import io.sunaro.app.core.digest.Digest
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable

@Serializable
data class DeskSnapshot(
    val mood: String = Mood.CALM.key,
    val brainMode: String = BrainMode.MIMIC.name,
    val digestHeadline: String = "",
    val digestBullets: List<String> = emptyList(),
    val reflexCount: Int = 0,
    val updatedAt: Long = System.currentTimeMillis()
)

object DeskLaunchContract {
    fun mainIntent(context: Context) = Intent(Intent.ACTION_MAIN)
        .setClassName(context, "io.sunaro.app.ui.MainActivity")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    const val ACTION_INFO_CENTER = "io.sunaro.app.action.INFO_CENTER"
    const val EXTRA_OPEN_TARGET = "io.sunaro.extra.OPEN_TARGET"
    const val TARGET_HOME = "home"
    const val TARGET_LETTERS = "letters"
    const val TARGET_MORNING = "nim_morning"
    const val TARGET_AGENDA = "nim_agenda"
    const val TARGET_NOTEBOOK = "notebook"
    const val TARGET_INFO_CENTER = "info_center"
    const val TARGET_VIDEO_CALL = "video_call"
    const val TARGET_VOICE_LIVE = "voice_live"
    const val TARGET_NIM_CALL = "nim_call"
    const val TARGET_NIM_VIDEO_CALL = "nim_video_call"
}

interface SurfacePublisher {
    suspend fun publish(snapshot: DeskSnapshot)
}

private fun buildSnapshot(
    mood: Mood,
    brainMode: BrainMode,
    digest: Digest,
    reflexCount: Int
): DeskSnapshot = DeskSnapshot(
    mood = mood.key,
    brainMode = brainMode.name,
    digestHeadline = digest.headline,
    digestBullets = digest.bullets.take(3),
    reflexCount = reflexCount,
    updatedAt = 0L
)

class DeskStateHolder(
    private val store: JsonStore,
    private val publishers: List<SurfacePublisher>
) {
    private val _snapshot = MutableStateFlow(
        store.readOrDefault(STORE_NAME, DeskSnapshot.serializer()) { DeskSnapshot() }
    )
    val snapshot: StateFlow<DeskSnapshot> = _snapshot.asStateFlow()

    private var job: Job? = null
    private val publication = Mutex()
    @Volatile private var liveDigest: StateFlow<Digest>? = null

    @OptIn(FlowPreview::class)
    fun start(
        scope: CoroutineScope,
        moodFlow: StateFlow<Mood>,
        brainModeFlow: StateFlow<BrainMode>,
        digestFlow: StateFlow<Digest>,
        reflexCountFlow: StateFlow<Int>
    ) {
        if (job?.isActive == true) return
        liveDigest = digestFlow
        job = scope.launch {
            combine(
                moodFlow,
                brainModeFlow,
                digestFlow,
                reflexCountFlow
            ) { mood, brainMode, digest, reflexCount ->
                buildSnapshot(
                    mood = mood,
                    brainMode = brainMode,
                    digest = digest,
                    reflexCount = reflexCount
                )
            }
                .distinctUntilChanged()
                .debounce { next ->
                    val old = _snapshot.value
                    if (next.digestHeadline != old.digestHeadline || next.digestBullets != old.digestBullets) 0L else 1500L
                }
                .collect { raw ->
                    persistAndPublish(raw)
                }
        }
    }

    suspend fun publishCurrent(
        mood: Mood,
        brainMode: BrainMode,
        digest: Digest,
        reflexCount: Int
    ) {
        val raw = buildSnapshot(
            mood = mood,
            brainMode = brainMode,
            digest = digest,
            reflexCount = reflexCount
        )
        persistAndPublish(raw)
    }

    private suspend fun persistAndPublish(raw: DeskSnapshot) = publication.withLock {
        // A worker or an older debounced widget update may finish after an inbox correction.
        val fresh = liveDigest?.value
        val stamped = raw.copy(
            digestHeadline = fresh?.headline ?: raw.digestHeadline,
            digestBullets = fresh?.bullets?.take(3) ?: raw.digestBullets,
            updatedAt = System.currentTimeMillis()
        )
        _snapshot.value = stamped
        store.write(STORE_NAME, DeskSnapshot.serializer(), stamped)
        publishers.forEach { publisher ->
            try {
                publisher.publish(stamped)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        liveDigest = null
    }

    companion object {
        private const val STORE_NAME = "desk_snapshot"

        fun read(context: Context): DeskSnapshot {
            return JsonStore(context).readOrDefault(STORE_NAME, DeskSnapshot.serializer()) {
                DeskSnapshot()
            }
        }
    }
}
