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
    fun displayTitle(): String = stripCountSuffixes(title).ifBlank { title }

    fun normalizedThreadKey(): String {
        if (threadKey.isNotBlank()) return threadKey
        val cleanTitle = stripCountSuffixes(title)
        return "${sourcePkg.ifBlank { kind.name }}|${cleanTitle.ifBlank { sourceLabel }}"
    }

    companion object {
        private fun isSpaceChar(ch: Char): Boolean =
            ch.isWhitespace() || Character.isWhitespace(ch) || Character.isSpaceChar(ch)

        private fun isCountDigit(ch: Char): Boolean =
            ch in '0'..'9' || ch in '０'..'９'

        /**
         * Linear-time suffix stripper: matches `[（(]\\s*[0-9０-９]+\\+?\\s*条(?:以上)?新消息\\s*[)）]`
         * at the end by scanning backwards, then repeats without rescanning the whole string.
         * Returns the index where the stripped text ends, or -1 when no suffix matches.
         */
        private fun stripOneTrailingSuffix(s: String, fromEnd: Int): Int {
            var i = fromEnd
            while (i > 0 && isSpaceChar(s[i - 1])) i--
            if (i == 0) return -1
            val close = s[i - 1]
            if (close != ')' && close != '）') return -1
            i--
            while (i > 0 && isSpaceChar(s[i - 1])) i--
            if (i < 3 || s[i - 1] != '息' || s[i - 2] != '消' || s[i - 3] != '新') return -1
            i -= 3
            if (i >= 2 && s[i - 1] == '上' && s[i - 2] == '以') i -= 2
            if (i <= 0 || s[i - 1] != '条') return -1
            i--
            while (i > 0 && isSpaceChar(s[i - 1])) i--
            if (i > 0 && s[i - 1] == '+') i--
            var digits = 0
            while (i > 0 && isCountDigit(s[i - 1])) {
                i--
                digits++
            }
            if (digits == 0) return -1
            while (i > 0 && isSpaceChar(s[i - 1])) i--
            if (i <= 0) return -1
            val open = s[i - 1]
            if (open != '(' && open != '（') return -1
            i--
            while (i > 0 && isSpaceChar(s[i - 1])) i--
            return i
        }

        private fun stripCountSuffixes(raw: String): String {
            var end = raw.length
            while (true) {
                val nextEnd = stripOneTrailingSuffix(raw, end)
                if (nextEnd < 0) break
                end = nextEnd
            }
            return raw.substring(0, end).trim()
        }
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

    @Synchronized
    fun register(source: InfoSource) {
        if (sources.none { it.kind == source.kind && it::class == source::class }) {
            sources.add(source)
        }
    }

    fun all(): List<InfoSource> = sources.toList()
}
