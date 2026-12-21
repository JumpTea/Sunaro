// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

import kotlinx.serialization.Serializable

@Serializable
internal enum class Scene { READING, INBOX, PRIORITY, CONTENT, AUDIO, LEARNING, FOLLOW, CALENDAR, MISSED, MEDIA }

@Serializable
internal data class HubConfig(
    val schema: Int = 1,
    val grants: Set<Scene> = emptySet(),
    val paused: Boolean = false,
    val since: Long = 0,
    val contentSince: Long = 0,
    val followSince: Long = 0,
    val missedSince: Long = 0,
    val cloud: HubCloudGrant? = null,
    val usage: HubUsage = HubUsage(),
    val muted: AudioUndo? = null,
    val reading: Study = Study(Decision.READING),
    val priority: Study = Study(Decision.PRIORITY)
) {
    val running get() = grants.isNotEmpty() && !paused
    fun allows(scene: Scene) = !paused && scene in grants

    fun valid() = schema == 1 && since >= 0 && contentSince >= 0 && followSince >= 0 && missedSince >= 0 &&
        usage.valid() &&
        (cloud == null || Scene.CONTENT in grants && cloud.after >= contentSince &&
            cloud.destination.matches(Regex("[A-Za-z0-9_-]{43}"))) &&
        (muted == null || muted.valid()) &&
        (Scene.INBOX !in grants || since > 0) &&
        (Scene.CONTENT !in grants || Scene.INBOX in grants && contentSince >= since) &&
        (Scene.PRIORITY !in grants || Scene.INBOX in grants) &&
        (Scene.FOLLOW !in grants || Scene.CONTENT in grants && followSince >= contentSince) &&
        (Scene.MISSED !in grants || missedSince > 0) &&
        reading.decision == Decision.READING && priority.decision == Decision.PRIORITY &&
        reading.valid() && priority.valid()

    fun study(decision: Decision) = if (decision == Decision.READING) reading else priority

    fun replace(study: Study) = when (study.decision) {
        Decision.READING -> copy(reading = study)
        Decision.PRIORITY -> copy(priority = study)
    }

    fun eligible(decision: Decision) = allows(Scene.LEARNING) && when (decision) {
        Decision.READING -> allows(Scene.READING)
        Decision.PRIORITY -> allows(Scene.PRIORITY) && allows(Scene.CONTENT)
    }

    fun setScene(scene: Scene, enabled: Boolean, now: Long): HubConfig? {
        if (enabled == (scene in grants)) return this
        if (enabled) {
            val added = copy(grants = grants + scene)
            return when (scene) {
                Scene.INBOX -> added.copy(since = now)
                Scene.CONTENT -> added.copy(contentSince = now)
                Scene.FOLLOW -> added.copy(followSince = now)
                Scene.MISSED -> added.copy(missedSince = now)
                else -> added
            }.takeIf { it.valid() }
        }
        val removed = copy(grants = grants - scene)
        return when (scene) {
            Scene.INBOX -> removed.copy(
                grants = removed.grants - Scene.PRIORITY - Scene.CONTENT - Scene.FOLLOW, followSince = 0,
                since = 0, contentSince = 0, cloud = null, priority = safeFresh(priority)
            )
            Scene.PRIORITY -> removed.copy(priority = safeFresh(priority))
            Scene.CONTENT -> removed.copy(grants = removed.grants - Scene.FOLLOW,
                contentSince = 0, followSince = 0, cloud = null, priority = safeFresh(priority))
            Scene.FOLLOW -> removed.copy(followSince = 0)
            Scene.MISSED -> removed.copy(missedSince = 0)
            Scene.READING -> removed.copy(reading = safeFresh(reading))
            Scene.LEARNING -> removed.copy(reading = safeFresh(reading), priority = safeFresh(priority))
            else -> removed
        }
    }

    private fun safeFresh(study: Study): Study {
        val next = study.fresh()
        return if (next.valid()) next else study.copy(labels = emptyList(), lastFailed = false)
    }

    fun resume(now: Long): HubConfig {
        val stamp = if (now > 0) now else 1L
        return copy(
            paused = false,
            cloud = cloud?.copy(after = stamp),
            followSince = if (Scene.FOLLOW in grants) stamp else 0,
            missedSince = if (Scene.MISSED in grants) stamp else 0,
            since = if (Scene.INBOX in grants) stamp else 0,
            contentSince = if (Scene.CONTENT in grants) stamp else 0
        )
    }
}

internal data class HubView(
    val ready: Boolean = false,
    val config: HubConfig = HubConfig(),
    val access: Boolean = false,
    val target: HubTarget? = null,
    val phase: CloudPhase = CloudPhase.OFF,
    val brief: Brief = Brief(),
    val history: List<Trace> = emptyList(),
    val reading: Boolean = false,
    val light: LightSample? = null,
    val undoItem: Long? = null,
    val context: HubContext = HubContext(),
    val busyUntil: Long? = null,
    val savedCount: Int = 0,
    val vaultProblem: Boolean = false,
    val writeFailed: Boolean = false,
    val used: Int = 0
)
