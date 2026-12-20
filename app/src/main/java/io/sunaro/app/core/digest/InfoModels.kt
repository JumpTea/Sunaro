// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.digest

import kotlinx.serialization.Serializable
import java.util.concurrent.CopyOnWriteArrayList

const val NOTIFICATION_TAP_SERVICE_CLASS = "io.sunaro.app.plugins.infotap.NotificationTapService"

@Serializable
enum class InfoSourceKind {
    NOTIFICATION,
    CALL_LOG,
    TRANSCRIPT
}

@Serializable
data class InfoItem(
    val id: String,
    val kind: InfoSourceKind,
    val sourcePkg: String,
    val sourceLabel: String,
    val title: String,
    val body: String,
    val timestamp: Long = System.currentTimeMillis(),
    val handled: Boolean = false,
    val threadKey: String = ""
) {
    fun displayTitle(): String = title.replace(COUNT_SUFFIX_REGEX, "").trim().ifBlank { title }

    fun normalizedThreadKey(): String {
        if (threadKey.isNotBlank()) return threadKey
        val cleanTitle = displayTitle()
        return "${sourcePkg.ifBlank { kind.name }}|${cleanTitle.ifBlank { sourceLabel }}"
    }

    companion object {
        private val COUNT_SUFFIX_REGEX = Regex("\\s*[（(]\\s*\\d+\\+?\\s*条(?:以上)?新消息\\s*[)）]\\s*$")
    }
}

@Serializable
data class Digest(
    val headline: String,
    val bullets: List<String>,
    val itemCount: Int,
    val generatedAt: Long = System.currentTimeMillis(),
    val mode: String = "LOCAL"
)

interface InfoSource {
    val kind: InfoSourceKind
    suspend fun pull(since: Long): List<InfoItem>
}

/**
 * Reserved extension point for an opt-in local system recording folder watcher & transcriber.
 * By compliance design, Sunaro NEVER performs live/hidden call audio recording.
 */
interface TranscriptSource : InfoSource {
    override val kind: InfoSourceKind
        get() = InfoSourceKind.TRANSCRIPT
}

class InfoSourceRegistry {
    private val sources = CopyOnWriteArrayList<InfoSource>()

    fun register(source: InfoSource) {
        if (sources.none { it.kind == source.kind && it::class == source::class }) {
            sources.add(source)
        }
    }

    fun all(): List<InfoSource> = sources.toList()
}
