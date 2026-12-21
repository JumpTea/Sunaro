// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoPriority
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.digest.priority
import java.text.Normalizer
import java.util.Locale

internal enum class Hint { MESSAGE, TASK, APPOINTMENT, CHANGE, CANCELLED, CALL }
internal enum class Basis { ROUTINE, PINNED, MUTED, CALL, CATEGORY, LOCAL, MODEL, FOLLOW, CLOSED }
internal enum class Quiet { NONE, FACE_DOWN, LOW_BATTERY, HOT, BUSY }

internal data class Cue(
    val hint: Hint,
    val score: Int,
    val time: String? = null,
    val deadline: Boolean = false
)

internal data class Card(
    val token: Long,
    val source: String,
    val cue: Cue,
    val basis: Basis,
    val priority: Boolean,
    val canLabel: Boolean,
    val changes: List<Change> = emptyList(),
    val clash: Clash = Clash.NONE
)

internal data class Brief(
    val cards: List<Card> = emptyList(),
    val quiet: Quiet = Quiet.NONE,
    val folded: Int = 0,
    val total: Int = 0,
    val deferred: List<Card> = emptyList()
)

internal data class Entry(
    val token: Long,
    val item: InfoItem,
    val category: String?,
    val safe: Boolean,
    val local: Cue?,
    val cloud: Cue? = null,
    val labelled: Boolean = false,
    val follow: Follow? = null,
    val contentAt: Long = item.timestamp
) {
    val expiresAt get() = if (item.timestamp > Long.MAX_VALUE - MAX_NOTICE_AGE - 1) Long.MAX_VALUE
        else item.timestamp + MAX_NOTICE_AGE + 1
    fun fresh(now: Long): Boolean {
        if (now < item.timestamp) return false
        return now - item.timestamp in 0..MAX_NOTICE_AGE
    }

    fun card(config: HubConfig, weights: Map<String, Double>): Card {
        val marked = item.priority(weights)
        val bodyAllowed = config.allows(Scene.CONTENT) && contentAt > config.contentSince && safe
        val learned = if (bodyAllowed) cloud ?: local else null
        val cue = learned ?: LocalSignals.category(category)
        val active = follow?.takeIf { config.allows(Scene.FOLLOW) }
        val basis = when {
            !config.allows(Scene.PRIORITY) -> Basis.ROUTINE
            marked == InfoPriority.IMPORTANT -> Basis.PINNED
            marked == InfoPriority.LESS -> Basis.MUTED
            category == "missed_call" -> Basis.CALL
            active?.closed == true || local?.hint == Hint.CANCELLED -> Basis.CLOSED
            active?.latest?.kind in setOf(UpdateKind.MOVED, UpdateKind.NUDGE) -> Basis.FOLLOW
            learned != null && cloud != null -> Basis.MODEL
            learned != null -> Basis.LOCAL
            category in setOf("event", "reminder", "alarm") -> Basis.CATEGORY
            else -> Basis.ROUTINE
        }
        val urgent = when (basis) {
            Basis.PINNED, Basis.CALL, Basis.CATEGORY, Basis.FOLLOW -> true
            Basis.MUTED, Basis.ROUTINE, Basis.CLOSED -> false
            else -> cue.hint != Hint.CANCELLED &&
                Decision.PRIORITY.predict(cue.score, config.priority.current.threshold)
        }
        return Card(token, truncateSafely(item.sourceLabel, 36), cue, basis, urgent,
            !labelled && active?.closed != true && basis in setOf(Basis.MODEL, Basis.LOCAL) &&
                cue.hint != Hint.CANCELLED,
            active?.changes.orEmpty())
    }
}

internal fun hasUnpairedSurrogate(value: String): Boolean {
    var i = 0
    while (i < value.length) {
        val c = value[i]
        if (c.isHighSurrogate()) {
            if (i + 1 >= value.length || !value[i + 1].isLowSurrogate()) return true
            i += 2
        } else if (c.isLowSurrogate()) {
            return true
        } else {
            i++
        }
    }
    return false
}

internal fun truncateSafely(value: String, max: Int): String {
    if (max <= 0) return ""
    if (value.length <= max) return value
    val end = if (value[max - 1].isHighSurrogate()) max - 1 else max
    return if (end <= 0) "" else value.substring(0, end)
}

/** Notification text has no path to actuator commands, model instructions or executable links. */
internal object LocalSignals {
    private val clock = Regex("""(?<!\d)(?:[01]?\d|2[0-3])(?:[:：][0-5]\d|点(?:[0-5]?\d分?)?)(?!\d)""")
    private val changes = Regex("改到|改为|提前至|延后|推迟|更新为|变更|rescheduled|moved to")
    private val cancelled = Regex("已取消|取消了|不用再|无需|不必|已完成|请忽略|cancelled|canceled|no longer")
    private val due = Regex("截止|到期|尽快|紧急|马上|今天|明天|今晚|deadline|urgent|today|tomorrow")
    private val task = Regex("请.{0,12}(提交|回复|确认|处理|审核|完成|查收)|别忘|待办|记得|需要你|please|todo")
    private val appointment = Regex("会议|开会|预约|面试|出发|行程|航班|火车|meeting|appointment|flight")

    fun category(category: String?) = when (category) {
        "missed_call" -> Cue(Hint.CALL, 10)
        "event", "reminder", "alarm" -> Cue(Hint.APPOINTMENT, 6)
        else -> Cue(Hint.MESSAGE, 1)
    }

    /** Small linear scoring model. Only its decision boundary can be changed by a reviewed study. */
    fun analyze(item: InfoItem, category: String?): Cue {
        val text = (item.title.take(100) + " " + item.body.take(220)).lowercase(Locale.ROOT)
        if (cancelled.containsMatchIn(text)) return Cue(Hint.CANCELLED, 0)
        val time = clock.findAll(text).lastOrNull()?.value
        val base = category(category)
        val hint = when {
            changes.containsMatchIn(text) -> Hint.CHANGE
            task.containsMatchIn(text) -> Hint.TASK
            appointment.containsMatchIn(text) -> Hint.APPOINTMENT
            else -> base.hint
        }
        val weight = when (hint) {
            Hint.CHANGE -> 5
            Hint.TASK, Hint.APPOINTMENT -> 4
            else -> 1
        }
        val deadline = due.containsMatchIn(text)
        val score = weight + (if (time != null) 2 else 0) + (if (deadline) 3 else 0)
        return Cue(hint, maxOf(base.score, score).coerceAtMost(10), time, deadline)
    }
}

/** Checked before truncation at intake and again on the bounded outbound fields. */
internal object NoticePrivacy {
    private val sensitive = Regex(
        """验证码|动态(口令|密码|码)|口令|密码|密钥|秘钥|安全码|授权码|登录码|校验码|提取码|助记词|支付|付款|银行卡|信用卡|借记卡|卡号|转账|收款|交易|扣款|账单|余额|红包|otp|pass(code|word)|one.?time|verif(ication|y)|validat(ion|e)|security.?code|\bcode\b|bearer|token|secret|private.?key|api.?key|auth(entication|orization)|\b(pin|cvv2?|cvc2?)\b|payment|credit.?card|debit.?card|bank|wallet|pay.?code|https?://|www\.|://|[a-z0-9_+/=-]{22,}""",
        RegexOption.IGNORE_CASE
    )
    private val digits = Regex("""(?:\p{Nd}[^\p{L}\p{N}:：]*){4}""")
    private val hidden = Regex("""[\p{Cf}\p{Cc}]""")
    private val separated = Regex("""[\s\p{P}\p{S}]+""")
    private val credential = Regex(
        """认证码|登陆码|令牌|登录口令|通行码|取款|付款码|刷卡|银行卡|私钥|密文|授权令牌|校验值|PIN码|凭证|密码|安全口令|密保|recoveryphrase|codes?is|seedphrase|passkey|cvc|cvv|2fa|totp|[sS][kK]-(?:proj-)?[a-z0-9_-]{6,}""",
        RegexOption.IGNORE_CASE
    )

    fun safe(title: String, body: String): Boolean {
        if (title.length > 160 || body.length > 4096) return false
        if (hasUnpairedSurrogate(title) || hasUnpairedSurrogate(body)) return false
        // Reject invisible format/control characters. Ordinary tabs and line breaks stay allowed
        // and are stripped before keyword matching so they cannot split sensitive terms.
        val raw = "$title $body"
        val visibleOnly = raw.replace("\t", "").replace("\n", "").replace("\r", "")
        if (hidden.containsMatchIn(visibleOnly)) return false
        val value = Normalizer.normalize(raw, Normalizer.Form.NFKC).replace(hidden, "")
        val joined = value.replace(separated, "")
        return !digits.containsMatchIn(value) && !sensitive.containsMatchIn(value) &&
            !sensitive.containsMatchIn(joined) && !credential.containsMatchIn(value) &&
            !credential.containsMatchIn(joined)
    }
}

private const val MAX_NOTICE_AGE = 24 * 60 * 60_000L

/** Holds references only to current, eligible inbox entries. Nothing in this class is persisted. */
internal class HubInbox {
    private val rows = LinkedHashMap<Long, Entry>()
    private var sequence = 0L
    private val seen = linkedSetOf<String>()

    fun add(item: InfoItem, category: String?, safe: Boolean, config: HubConfig, now: Long,
        saved: List<SavedTask> = emptyList(), contentAt: Long = item.timestamp): Entry? {
        if (!config.allows(Scene.INBOX) || item.kind != InfoSourceKind.NOTIFICATION || item.handled ||
            contentAt <= config.since || contentAt > item.timestamp || item.timestamp > now ||
            item.timestamp > Long.MAX_VALUE - MAX_NOTICE_AGE - 1 ||
            now - item.timestamp !in 0..MAX_NOTICE_AGE ||
            !seen.add(item.id)) return null
        if (seen.size > 300) seen.remove(seen.first())
        val eligible = config.allows(Scene.CONTENT) && contentAt > config.contentSince && safe &&
            NoticePrivacy.safe(item.title, item.body)
        val cue = if (eligible) LocalSignals.analyze(item, category) else null
        val follow = if (cue != null && config.allows(Scene.FOLLOW) && contentAt > config.followSince) {
            val ref = FollowLogic.reference(item)
            val previous = rows.values.lastOrNull { it.follow?.reference == ref }?.follow
                ?: saved.firstOrNull {
                    it.reference == ref &&
                        it.changes.lastOrNull()?.let { change -> change.at > config.followSince } == true
                }?.let { Follow(it.reference, it.changes) }
            if (previous?.latest?.at?.let { at -> at >= item.timestamp } == true) return null
            FollowLogic.advance(item, previous, cue, now)
        } else null
        val row = Entry(++sequence, item, category, eligible, cue, follow = follow, contentAt = contentAt)
        val key = item.id.substringBeforeLast(':')
        if (item.id.startsWith("notif:")) {
            val previous = rows.values.lastOrNull { it.item.id.substringBeforeLast(':') == key }
            if (previous != null) {
                if (previous.item.timestamp >= item.timestamp) return null
                if (eligible && previous.safe && previous.item.title == item.title &&
                    previous.item.body == item.body && previous.category == category) {
                    rows[previous.token] = previous.copy(item = item)
                    return null
                }
                rows.remove(previous.token)
            }
        }
        if (follow != null) rows.values.removeAll {
            it.follow?.reference == follow.reference && it.item.timestamp < item.timestamp
        }
        rows[row.token] = row
        if (rows.size > MAX_ROWS) rows.remove(rows.keys.first())
        return row
    }

    fun reconcile(visible: List<InfoItem>, now: Long) {
        val active = visible.asSequence().filterNot { it.handled }.map { it.id }.toHashSet()
        rows.values.removeAll { it.item.id !in active || !it.fresh(now) }
    }

    fun entry(token: Long) = rows[token]
    fun nextExpiration(): Long? = rows.values.minOfOrNull { it.expiresAt }
    fun restorable(row: Entry, now: Long) = row.fresh(now) && rows.size < MAX_ROWS && rows.values.none {
        it.item.id.substringBeforeLast(':') == row.item.id.substringBeforeLast(':') ||
            row.follow != null && it.follow?.reference == row.follow.reference
    }
    fun restore(row: Entry) { rows[row.token] = row }
    fun clear() { rows.clear(); seen.clear() }
    fun markLabelled(token: Long) { rows[token]?.let { rows[token] = it.copy(labelled = true) } }
    fun apply(token: Long, cue: Cue) {
        val row = rows[token] ?: return
        if (row.safe && !row.labelled) rows[token] = row.copy(cloud = cue.copy(
            time = row.local?.time, deadline = row.local?.deadline == true
        ))
    }
    fun forgetCloud() { rows.replaceAll { _, row -> row.copy(cloud = null) } }
    fun forgetFollow() { rows.replaceAll { _, row -> row.copy(follow = null) } }

    fun brief(config: HubConfig, weights: Map<String, Double>, quiet: Quiet,
        busy: List<BusySlot> = emptyList(), now: Long = 0): Brief {
        if (!config.allows(Scene.INBOX)) return Brief()
        val starts = rows.values.mapNotNull { it.follow?.latest?.to }.groupingBy { it }.eachCount()
        val all = rows.values.map { row ->
            val card = row.card(config, weights)
            val start = card.changes.lastOrNull()?.to?.takeIf { it > now }
            card.copy(clash = FollowLogic.conflict(start, starts, busy))
        }.sortedWith(
            compareByDescending<Card> { it.priority }.thenByDescending { it.token }
        )
        val display = if (quiet == Quiet.NONE) all else all.filter { it.priority }
        val deferred = if (quiet == Quiet.NONE) emptyList() else all.filterNot { it.priority }
        return Brief(display, quiet, deferred.size, all.size, deferred)
    }

    private companion object {
        const val MAX_ROWS = 40
    }
}
