// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.core.brain.BrainConfig
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId

@Serializable
data class LetterAccess(
    val shape: Int = 1,
    val since: Long = 0,
    val destination: String = "",
    val cloudSince: Long = 0,
    val notify: Boolean = false,
    val limit: Int = 3,
    val uncapped: Boolean = false,
    val reflectSince: Long = 0L,
    val independentChat: Boolean = false,
    val initiativeLevel: Int? = null,
    val useConnectedModel: Boolean = true,
    // Preserve a previously disabled history switch on connected installations.
    val homeHistorySince: Long? = null,
    val crossLookup: Boolean = homeHistorySince != 0L || cloudSince == 0L,
    // Nullable for backward compatibility: null defaults ON for Tier 2 cloud-connected, OFF for Tier 0/1.
    val noteSearchEnabled: Boolean? = null
) {
    // Older installations keep their account-specific choices until the user moves the slider.
    val checksMail get() = initiativeLevel == null || initiativeLevel == 2
    internal val reflectionAllowed get() = initiativeLevel == null || initiativeLevel == 2
    fun withInitiative(level: Int): LetterAccess {
        require(level in 0..2)
        return copy(initiativeLevel = level, notify = level > 0, uncapped = level == 2,
            reflectSince = if (level < 2) 0L else reflectSince,
            useConnectedModel = useConnectedModel || level == 2)
    }
    val reflects get() = reflectionAllowed && enabled && reflectSince > 0 &&
        destination.isNotEmpty() && cloudSince > 0
    fun withinBudget(count: Int) = uncapped || count < limit.coerceIn(1, 16)
    // The original "since" field remains the prospective permission for ordinary home text.
    // On-demand lookup never starts proactive monitoring.
    val watchesHome get() = since > 0 && crossLookup
    val enabled get() = since > 0 || (independentChat && cloudSince > 0 && destination.isNotBlank())
    fun allows(source: String, created: Long): Boolean = enabled && created >= since &&
        (source.isBlank() || watchesHome) && (destination.isEmpty() || (cloudSince > 0 && created >= cloudSince))
    internal fun connectedTo(id: String, at: Long): LetterAccess {
        if (!useConnectedModel || id.isBlank() || destination.isNotEmpty() || at <= 0L) return this
        val granted = allowModel(id, at)
        return if (initiativeLevel == 2) granted.copy(uncapped = true, reflectSince = at) else granted
    }

    fun allowModel(id: String, at: Long) = copy(destination = id, cloudSince = at, useConnectedModel = true,
        reflectSince = 0L, independentChat = true, homeHistorySince = null)
    fun withoutHome() = if (!independentChat && destination.isNotEmpty()) stop() else copy(since = 0)
    fun offline() = copy(destination = "", cloudSince = 0, uncapped = false, reflectSince = 0,
        independentChat = false, homeHistorySince = null)
    fun stop() = offline().copy(since = 0, notify = false)
}

internal fun LetterAccess.routineWriteAccess(now: Long): Boolean =
    enabled && destination.isNotBlank() && cloudSince in 1L..now

internal data class LetterTarget(val id: String, val label: String) {
    companion object {
        const val ACCOUNT = "deepseek-account"
        fun api(config: BrainConfig): LetterTarget? {
            val endpoint = config.endpoint.trim()
            val model = config.model
            if (endpoint.isEmpty() || model.isBlank()) return null
            if ('?' in endpoint || '#' in endpoint || endpoint.any { it.isWhitespace() || LetterPolicy.unsafeChar(it) } ||
                !LetterPolicy.wellFormed(endpoint)) return null
            if (model.any { LetterPolicy.unsafeChar(it) } || !LetterPolicy.wellFormed(model)) return null
            val url = endpoint.toHttpUrlOrNull() ?: return null
            if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
                url.fragment != null || url.query != null) return null
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("$url\n$model".toByteArray()).joinToString("") { "%02x".format(it) }
            return LetterTarget(digest, "${url.host}:${url.port} · $model")
        }
    }
}

@Serializable
internal data class Letter(val text: String, val time: Long, val mine: Boolean = false, val proactive: Boolean = false, val thread: String = "", val taskId: String = "",
    val offer: ResearchOffer? = null, val projectRef: String = "", val offerClosed: Boolean = false,
    val citedSources: List<Int> = emptyList(),
    val dispatch: String = "", val fromHome: Boolean = false, val scheduledFor: Long = 0L,
    val checklistCheck: Boolean = false, val suggestedList: String = "",
    val chatOnly: Boolean = false,
    // Only the final bubble of a regular text response identifies its originating question.
    val textReplyTo: Long? = null,
    val attachments: List<io.sunaro.app.core.vault.SentAttachment> = emptyList(),
    val followRevision: String = "",
    val comparison: String = "")

@Serializable
internal data class NimCallRecord(val time: Long, val summary: String)

@Serializable
internal data class Mailbox(
    val messages: List<Letter> = emptyList(),
    val unread: Boolean = false,
    val source: String = "",
    val excerpt: String = "",
    val due: Long = 0,
    val received: Long = 0,
    val round: Int = 0,
    val lastAttempt: Long = 0,
    val day: Long = -1,
    val attempts: Int = 0,
    val paused: Boolean = false,
    val thoughts: List<Thought> = emptyList(),
    val tasks: List<AgentTaskState> = emptyList(),
    val ticket: OfflineTicket? = null,
    val memory: PartnerMemory = PartnerMemory(),
    val guidance: String = "",
    val reduced: Set<Int> = emptySet(),
    val workGuidance: WorkGuidance = WorkGuidance(),
    val pending: PendingLetters? = null,
    val sourceHints: Map<String, Long> = emptyMap(),
    val grantEnds: Map<String, Long> = emptyMap(),
    val workflow: ToolWorkflow = ToolWorkflow(),
    val grants: Set<String> = emptySet(),
    val monitor: PageMonitor? = null,
    val additionalMonitors: List<PageMonitor> = emptyList(),
    // Local call records render in the timeline but never re-enter the model transcript.
    val calls: List<NimCallRecord> = emptyList(),
    // A local calendar handoff is not a chat turn and is never sent to a model.
    val meeting: PendingMeeting? = null,
    // Saved reusable routines; write/external steps always require per-run confirmation.
    val routines: List<NimRoutine> = emptyList(),
    // Publish the pause cycle atomically with paused, even if the UI skips the intermediate frame.
    @kotlinx.serialization.Transient val pauseRevision: Long = 0L
) {
    fun permits(tool: NimTool, now: Long = System.currentTimeMillis()) =
        tool.name in grants && now < (grantEnds[tool.name] ?: Long.MAX_VALUE)

    val monitors get() = listOfNotNull(monitor) + additionalMonitors
    fun withMonitors(items: List<PageMonitor>) = copy(monitor = items.firstOrNull(), additionalMonitors = items.drop(1))
    fun monitoring(now: Long) = !paused && monitors.any { it.authorized(now) }

    fun forgetThoughts() = cleared().copy(thoughts = emptyList(), reduced = emptySet(), pending = null)
    fun cleared() = copy(source = "", excerpt = "", due = 0, received = 0, round = 0)
    fun append(items: List<Letter>) = copy(messages = (messages + items).takeLast(80))
}

internal object LetterPolicy {
    const val MINUTE = 60_000L
    private val decline = Regex("别打扰|不要再?提醒|不需要提醒|别提醒|别再发|别跟了|不用跟进|别再?跟进|不再需要|已经完成|搞定了|不用了|取消提醒")
    private val sensitive = Regex("密码|验证码|密钥|令牌|私钥|https?://|[0-9]{7,}|[A-Za-z0-9_-]{28,}", RegexOption.IGNORE_CASE)
    private val plans = Regex("准备|打算|计划|记得|待会|明天|稍后|下次|还没|继续|提醒|一会|再看|等会|我要|想做|马上|就要|出门前|出发前")
    private val decisions = Regex("纠结|犹豫|选哪|怎么选|拿不准|好难|卡住|不知道怎么办")
    private val interests = Regex("喜欢|好奇|感兴趣|想学|想试|希望")

    internal fun unsafeChar(ch: Char): Boolean = ch.isISOControl() || ch.category == CharCategory.FORMAT ||
        ch == '\u2028' || ch == '\u2029'

    internal fun wellFormed(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                ch.isHighSurrogate() -> {
                    if (i + 1 >= text.length || !text[i + 1].isLowSurrogate()) return false
                    i += 2
                }
                ch.isLowSurrogate() -> return false
                else -> i++
            }
        }
        return true
    }

    // Strip invisible controls and malformed surrogates before matching keywords such as secrets.
    internal fun normalized(text: String): String = buildString(text.length) {
        var i = 0
        while (i < text.length) {
            val ch = text[i]
            when {
                ch.isHighSurrogate() -> {
                    if (i + 1 < text.length && text[i + 1].isLowSurrogate()) {
                        append(ch).append(text[i + 1])
                        i += 2
                        continue
                    }
                }
                ch.isLowSurrogate() -> Unit
                unsafeChar(ch) -> Unit
                else -> append(ch)
            }
            i++
        }
    }

    internal fun sanitize(text: String, limit: Int = Int.MAX_VALUE): String {
        val out = StringBuilder(minOf(text.length, limit))
        var i = 0
        while (i < text.length && out.length < limit) {
            val ch = text[i]
            when {
                ch.isHighSurrogate() -> {
                    if (i + 1 >= text.length || !text[i + 1].isLowSurrogate()) {
                        i++
                        continue
                    }
                    if (out.length + 2 > limit) break
                    out.append(ch).append(text[i + 1])
                    i += 2
                    continue
                }
                ch.isLowSurrogate() -> {
                    i++
                    continue
                }
                unsafeChar(ch) -> Unit
                else -> out.append(ch)
            }
            i++
        }
        return out.toString()
    }

    // Stop at the first control/bidi/line-separator boundary so text cannot inject another line.
    internal fun safePrefix(text: String, limit: Int): String {
        val out = StringBuilder(minOf(text.length, limit))
        var i = 0
        while (i < text.length && out.length < limit) {
            val ch = text[i]
            when {
                ch.isHighSurrogate() -> {
                    if (i + 1 >= text.length || !text[i + 1].isLowSurrogate() || out.length + 2 > limit) break
                    out.append(ch).append(text[i + 1])
                    i += 2
                }
                ch.isLowSurrogate() -> break
                unsafeChar(ch) -> break
                else -> {
                    out.append(ch)
                    i++
                }
            }
        }
        return out.toString()
    }

    internal fun excerpt(text: String): String = sanitize(text, 220)

    fun sensitive(text: String) = sensitive.containsMatchIn(normalized(text))
    fun topic(text: String): Int {
        val clean = normalized(text)
        return when {
            decline.containsMatchIn(clean) || sensitive.containsMatchIn(clean) ||
                LocalInitiative.resolved(clean) -> -1
            decisions.containsMatchIn(clean) -> 1
            plans.containsMatchIn(clean) -> 2
            interests.containsMatchIn(clean) -> 3
            else -> 0
        }
    }

    private val MAX_INSTANT = Instant.ofEpochMilli(Long.MAX_VALUE)
    private val MIN_INSTANT = Instant.ofEpochMilli(Long.MIN_VALUE)

    private fun Instant.epochMilliClamped(): Long = when {
        isAfter(MAX_INSTANT) -> Long.MAX_VALUE
        isBefore(MIN_INSTANT) -> Long.MIN_VALUE
        else -> toEpochMilli()
    }

    private fun addClamped(time: Long, delta: Long): Long = when {
        delta > 0 && time > Long.MAX_VALUE - delta -> Long.MAX_VALUE
        delta < 0 && time < Long.MIN_VALUE - delta -> Long.MIN_VALUE
        else -> time + delta
    }

    fun day(time: Long): Long = day(time, ZoneId.systemDefault())
    fun day(time: Long, zone: ZoneId): Long = Instant.ofEpochMilli(time).atZone(zone).toLocalDate().toEpochDay()
    fun daytime(time: Long): Long = daytime(time, ZoneId.systemDefault())
    fun daytime(time: Long, zone: ZoneId): Long {
        val date = Instant.ofEpochMilli(time).atZone(zone)
        if (date.hour in 8..21) return time
        val next = date.plusDays(if (date.hour >= 22) 1 else 0)
            .withHour(8).withMinute(15).withSecond(0).withNano(0)
            .toInstant().epochMilliClamped()
        return if (next < time) time else next
    }

    fun queue(box: Mailbox, text: String, source: String, time: Long, access: LetterAccess): Mailbox {
        if (!access.allows(source, time)) return box
        val kind = topic(text)
        if (kind < 0) return if (source.isEmpty() || box.source == source) box.cleared() else box
        val cleanExcerpt = excerpt(text)
        if (box.paused || text.isBlank() || cleanExcerpt.isBlank() || LocalInitiative.smallTalk(text)) return box
        if (kind == 0 && (access.destination.isEmpty() || box.due > 0)) return box
        val delay = when {
            kind == 2 && LocalInitiative.soon(text) -> 2
            kind == 1 -> 18
            kind == 2 -> 45
            else -> 90
        }
        val planned = if ("明天" in text) {
            Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).plusDays(1)
                .withHour(9).withMinute(0).withSecond(0).withNano(0).toInstant().epochMilliClamped()
        } else addClamped(time, delay * MINUTE)
        val due = daytime(maxOf(planned, addClamped(box.lastAttempt, 90 * MINUTE)))
        if (due > LocalInitiative.expiresAt(text, time)) return if (box.source == source) box.cleared() else box
        return box.copy(source = source, excerpt = cleanExcerpt,
            received = time, round = 0, due = due)
    }

    // Never reset a shared reservation when the clock or local date moves backwards.
    fun canReserve(box: Mailbox, today: Long, access: LetterAccess) =
        access.destination.isEmpty() || box.day < today || (box.day == today && access.withinBudget(box.attempts))

    fun budgetWake(box: Mailbox, now: Long, access: LetterAccess, due: Long): Long {
        if (due <= 0 || canReserve(box, day(now), access)) return due
        val tomorrow = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).plusDays(1)
            .withHour(8).withMinute(15).withSecond(0).withNano(0).toInstant().epochMilliClamped()
        return maxOf(due, tomorrow)
    }

    // Keep the original due time so an explicit budget increase can unblock a pending clue.
    fun nextDelivery(box: Mailbox, now: Long, access: LetterAccess): Long {
        if (box.paused || box.due <= 0 || !access.allows(box.source, box.received)) return 0
        val due = daytime(maxOf(now, box.due, addClamped(box.lastAttempt, 90 * MINUTE)))
        val wake = budgetWake(box, now, access, due)
        val withinWindow = wake >= box.received && wake <= addClamped(box.received, 36 * 60 * MINUTE)
        return if (withinWindow && wake <= LocalInitiative.expiresAt(box.excerpt, box.received)) wake else 0
    }

    fun canSend(box: Mailbox, now: Long, access: LetterAccess): Boolean =
        now > 0 && nextDelivery(box, now, access) == now

    fun split(text: String): List<String> {
        val lines = text.trim().lines()
        if (lines.firstOrNull()?.trim().equals("SILENT", ignoreCase = true)) return emptyList()
        return lines.map { line -> sanitize(line.trim(), 360).trim() }
            .filter { it.isNotBlank() && !it.equals("SILENT", ignoreCase = true) }.distinct().take(3)
    }
}
