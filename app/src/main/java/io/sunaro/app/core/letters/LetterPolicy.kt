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
    val useConnectedModel: Boolean = true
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
    // Authorizing Nim's own chat must never opt someone into sharing their home conversations.
    val watchesHome get() = since > 0
    val enabled get() = watchesHome || (independentChat && cloudSince > 0 && destination.isNotBlank())
    fun allows(source: String, created: Long): Boolean = enabled && created >= since &&
        (source.isBlank() || watchesHome) && (destination.isEmpty() || (cloudSince > 0 && created >= cloudSince))
    internal fun connectedTo(id: String, at: Long): LetterAccess {
        if (!useConnectedModel || id.isBlank() || destination.isNotEmpty() || at <= 0L) return this
        val granted = allowModel(id, at)
        return if (initiativeLevel == 2) granted.copy(uncapped = true, reflectSince = at) else granted
    }

    fun allowModel(id: String, at: Long) = copy(destination = id, cloudSince = at, useConnectedModel = true,
        reflectSince = 0L, independentChat = true)
    fun withoutHome() = if (!independentChat && destination.isNotEmpty()) stop() else copy(since = 0)
    fun offline() = copy(destination = "", cloudSince = 0, uncapped = false, reflectSince = 0,
        independentChat = false)
    fun stop() = offline().copy(since = 0, notify = false)
}

internal data class LetterTarget(val id: String, val label: String) {
    companion object {
        const val ACCOUNT = "deepseek-account"
        fun api(config: BrainConfig): LetterTarget? {
            val url = config.endpoint.trim().toHttpUrlOrNull() ?: return null
            if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() ||
                url.fragment != null || url.query != null || config.model.isBlank()) return null
            val digest = MessageDigest.getInstance("SHA-256")
                .digest("$url\n${config.model}".toByteArray()).joinToString("") { "%02x".format(it) }
            return LetterTarget(digest, "${url.host}:${url.port} · ${config.model}")
        }
    }
}

@Serializable
internal data class Letter(val text: String, val time: Long, val mine: Boolean = false, val proactive: Boolean = false, val thread: String = "", val taskId: String = "",
    val offer: ResearchOffer? = null, val projectRef: String = "", val offerClosed: Boolean = false,
    val citedSources: List<Int> = emptyList(),
    val dispatch: String = "", val fromHome: Boolean = false, val scheduledFor: Long = 0L,
    val checklistCheck: Boolean = false, val suggestedList: String = "")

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
    val calls: List<NimCallRecord> = emptyList()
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
    fun sensitive(text: String) = sensitive.containsMatchIn(text)
    fun topic(text: String): Int = when {
        decline.containsMatchIn(text) || sensitive.containsMatchIn(text) || LocalInitiative.resolved(text) -> -1
        decisions.containsMatchIn(text) -> 1
        plans.containsMatchIn(text) -> 2
        interests.containsMatchIn(text) -> 3
        else -> 0
    }

    fun day(time: Long) = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()
    fun daytime(time: Long): Long {
        val date = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
        if (date.hour in 8..21) return time
        return date.plusDays(if (date.hour >= 22) 1 else 0).withHour(8).withMinute(15).withSecond(0)
            .toInstant().toEpochMilli()
    }

    fun queue(box: Mailbox, text: String, source: String, time: Long, access: LetterAccess): Mailbox {
        if (!access.allows(source, time)) return box
        val kind = topic(text)
        if (kind < 0) return if (source.isEmpty() || box.source == source) box.cleared() else box
        if (box.paused || text.isBlank() || LocalInitiative.smallTalk(text)) return box
        if (kind == 0 && (access.destination.isEmpty() || box.due > 0)) return box
        val delay = when {
            kind == 2 && LocalInitiative.soon(text) -> 2
            kind == 1 -> 18
            kind == 2 -> 45
            else -> 90
        }
        val nextDay = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).plusDays(1)
            .withHour(9).withMinute(0).withSecond(0).toInstant().toEpochMilli()
        val planned = if ("明天" in text) nextDay else time + delay * MINUTE
        val due = daytime(maxOf(planned, box.lastAttempt + 90 * MINUTE))
        if (due > LocalInitiative.expiresAt(text, time)) return if (box.source == source) box.cleared() else box
        return box.copy(source = source, excerpt = text.take(220).dropLastWhile(Char::isHighSurrogate),
            received = time, round = 0, due = due)
    }

    // Never reset a shared reservation when the clock or local date moves backwards.
    fun canReserve(box: Mailbox, today: Long, access: LetterAccess) =
        access.destination.isEmpty() || box.day < today || (box.day == today && access.withinBudget(box.attempts))

    fun budgetWake(box: Mailbox, now: Long, access: LetterAccess, due: Long): Long {
        if (due <= 0 || canReserve(box, day(now), access)) return due
        val tomorrow = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).plusDays(1)
            .withHour(8).withMinute(15).withSecond(0).withNano(0).toInstant().toEpochMilli()
        return maxOf(due, tomorrow)
    }

    // Keep the original due time so an explicit budget increase can unblock a pending clue.
    fun nextDelivery(box: Mailbox, now: Long, access: LetterAccess): Long {
        if (box.paused || box.due <= 0 || !access.allows(box.source, box.received)) return 0
        val due = daytime(maxOf(now, box.due, box.lastAttempt + 90 * MINUTE))
        val wake = budgetWake(box, now, access, due)
        return if (wake - box.received in 0..(36 * 60 * MINUTE) &&
            wake <= LocalInitiative.expiresAt(box.excerpt, box.received)) wake else 0
    }

    fun canSend(box: Mailbox, now: Long, access: LetterAccess): Boolean =
        now > 0 && nextDelivery(box, now, access) == now

    fun split(text: String): List<String> {
        val lines = text.trim().lines()
        if (lines.first().trim().equals("SILENT", ignoreCase = true)) return emptyList()
        return lines.map { it.trim().take(360).dropLastWhile(Char::isHighSurrogate) }
            .filter { it.isNotBlank() && !it.equals("SILENT", ignoreCase = true) }.distinct().take(3)
    }
}
