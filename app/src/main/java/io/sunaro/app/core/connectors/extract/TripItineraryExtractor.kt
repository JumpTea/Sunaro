// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.connectors.extract

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

enum class TripSegmentKind { FLIGHT, TRAIN, HOTEL, MEETING, TRANSFER }

data class TripSegment(
    val kind: TripSegmentKind,
    val title: String,
    val code: String = "",
    val startTimeIso: String? = null,
    val endTimeIso: String? = null,
    val origin: String? = null,
    val destination: String? = null,
    val location: String? = null,
    val notes: String = "",
)

data class TripConflict(val firstIndex: Int, val secondIndex: Int, val reason: String)

data class TripItinerary(
    val title: String,
    val segments: List<TripSegment>,
    val conflicts: List<TripConflict>,
    val missingInfo: List<String>,
    val truncated: Boolean = false,
)

private fun String.safeTripTake(limit: Int): String {
    if (limit <= 0) return ""
    val taken = if (length > limit) {
        val end = if (this[limit - 1].isHighSurrogate()) limit - 1 else limit
        substring(0, end)
    } else {
        this
    }
    // Regex captures capped by {1,N} may already end on a high surrogate boundary.
    return if (taken.isNotEmpty() && taken.last().isHighSurrogate()) taken.dropLast(1) else taken
}

object TripItineraryExtractor {
    private fun pattern(source: String) = Regex(source, RegexOption.IGNORE_CASE)

    private val flight = pattern("""(?<![a-z0-9])([a-z]{2})[ -]?(\d{2,4})(?![a-z0-9])""")
    private val train = pattern("""(?<![a-z0-9])([gdc]) ?(\d{1,4})(?![a-z0-9])""")
    private val hotel = pattern("""酒店|宾馆|旅馆|住宿|入住|退房|\b(?:hotel|resort|check[ -]?(?:in|out))\b""")
    private val meeting = pattern("""会议|会面|洽谈|\b(?:meeting|conference|appointment)\b""")
    private val transfer = pattern("""接机|送机|接送|接驳|转乘|\b(?:transfer|shuttle|pickup|taxi)\b""")
    private val air = pattern("""航班|飞机|\bflight\b""")
    private val rail = pattern("""高铁|动车|列车|火车|\btrain\b""")
    private val checkout = pattern("""退房|\bcheck[ -]?out\b""")
    private val checkin = pattern("""入住|\bcheck[ -]?in\b""")
    private val details = pattern("""^(?:地点|地址|出发|到达|开始|结束|时间|location|venue|address|departure|arrival|from|to|start|end)\s*:""")
    private val route = pattern("""--?>|→|⇒|—|–|~|至|到(?!达)|\bto\b|-""")
    private val place = pattern("""(?:地点|地址|会场|location|venue|address|\bat\b|@) *:? *([^,;|]{1,150})""")
    private val placeLabel = pattern("""^(?:会议|会面|酒店|宾馆|住宿|meeting|hotel) *: *""")
    private val travelLabels = pattern("""航班号?|高铁|动车|列车|车次|火车|出发地?|目的地|到达|起飞|降落|从|\b(?:flight|train|from|depart(?:ure)?|arriv(?:al|e))\b""")
    private val spaces = Regex("""\s+""")
    private val rangeOnly = pattern("""\b(?:to|until|at|from)\b|至|到""")
    private val timeRange = pattern(
        MailDates.clock.pattern + """ *(?:-|–|—|~|至|到|to) *(?:${MailDates.date.pattern}T? *)?""" + MailDates.clock.pattern,
    )
    private val isoDate = pattern(MailDates.date.pattern + "T?")
    private val iso = DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss", java.util.Locale.ROOT)

    private data class Header(val kind: TripSegmentKind, val code: String = "", val token: String = "")

    private fun header(line: String): Header? {
        val plane = flight.findAll(line).firstOrNull {
            it.groupValues[1].lowercase() !in setOf("at", "to", "on", "in", "by", "pm", "am", "no", "id")
        }
        if (plane != null) return transport(TripSegmentKind.FLIGHT, plane)
        train.find(line)?.let { return transport(TripSegmentKind.TRAIN, it) }
        return when {
            hotel.containsMatchIn(line) -> Header(TripSegmentKind.HOTEL)
            meeting.containsMatchIn(line) -> Header(TripSegmentKind.MEETING)
            transfer.containsMatchIn(line) -> Header(TripSegmentKind.TRANSFER)
            air.containsMatchIn(line) -> Header(TripSegmentKind.FLIGHT)
            rail.containsMatchIn(line) -> Header(TripSegmentKind.TRAIN)
            else -> null
        }
    }

    private fun transport(kind: TripSegmentKind, match: MatchResult) =
        Header(kind, match.groupValues[1].uppercase() + match.groupValues[2], match.value)

    fun extract(subject: String, body: String): TripItinerary? {
        val input = MailInput(subject, body)
        val segments = mutableListOf<TripSegment>()
        var day: LocalDate? = null
        var active: Header? = null
        val record = StringBuilder()
        var truncated = input.truncated

        fun flush() {
            val current = active ?: return
            if (segments.size < 256) segments += segment(current, record.toString(), day)
            else truncated = true // Bound the quadratic conflict list independently of mail length.
            record.clear()
            active = null
        }

        for (line in input.text.splitToSequence('\n', ';', '。').map { it.trim() }.filter { it.isNotEmpty() }) {
            val next = header(line)
            val date = MailDates.date.find(line)?.let(MailDates::day)
            val hotelDetail = active?.kind == TripSegmentKind.HOTEL &&
                (checkout.containsMatchIn(line) || (checkin.containsMatchIn(line) && !checkin.containsMatchIn(record)))
            val dateHeader = date != null && next == null && !MailDates.clock.containsMatchIn(line) &&
                !details.containsMatchIn(line)
            when {
                hotelDetail -> record.append(" | ").append(line)
                next != null -> {
                    flush()
                    day = date ?: day
                    active = next
                    record.append(line)
                }
                dateHeader -> {
                    flush()
                    day = date
                }
                active != null && (details.containsMatchIn(line) || MailDates.clock.containsMatchIn(line)) ->
                    record.append(" | ").append(line)
            }
        }
        flush()
        if (segments.isEmpty()) {
            val subjectHeader = header(input.title) ?: return null
            segments += segment(subjectHeader, "${input.title} | ${input.text}", null)
        }
        segments.sortWith(compareBy(nullsLast<String>()) { it.startTimeIso })
        val missing = mutableListOf<String>()
        val conflicts = mutableListOf<TripConflict>()
        for ((i, item) in segments.withIndex()) {
            val label = "${i + 1}. ${item.code.ifBlank { item.title.safeTripTake(60) }}"
            if (item.startTimeIso == null) missing += "$label: 缺少开始时间"
            if (item.endTimeIso == null) missing += "$label: 缺少结束时间"
            if (item.location == null && (item.origin == null || item.destination == null))
                missing += "$label: 缺少地点或起终点"
            val start = item.startTimeIso ?: continue
            val end = item.endTimeIso ?: continue
            if (end <= start) {
                missing += "$label: 请核对起止时间"
                continue
            }
            for (j in i + 1 until segments.size) {
                val other = segments[j]
                val otherStart = other.startTimeIso ?: break
                if (otherStart >= end) break
                if (other.endTimeIso != null && other.endTimeIso > otherStart)
                    conflicts += TripConflict(i, j, "行程时间重叠")
            }
        }
        return TripItinerary(
            input.title.ifBlank { segments.first().title }.safeTripTake(200), segments, conflicts, missing, truncated,
        )
    }

    private fun segment(header: Header, line: String, inherited: LocalDate?): TripSegment {
        val dates = MailDates.date.findAll(line).toList()
        val clocks = MailDates.clock.findAll(line).take(2).toList()
        fun timestamp(index: Int): LocalDateTime? {
            val clock = clocks.getOrNull(index) ?: return null
            val preceding = dates.lastOrNull { it.range.last < clock.range.first }
            val date = (preceding ?: dates.firstOrNull())?.let(MailDates::day) ?: inherited ?: return null
            return date.atTime(MailDates.time(clock) ?: return null)
        }
        val endOnly = header.kind == TripSegmentKind.HOTEL && clocks.size == 1 &&
            checkout.containsMatchIn(line.substring(0, clocks.first().range.first))
        val start = if (endOnly) null else timestamp(0)
        val end = timestamp(if (endOnly) 0 else 1)
        val withoutTime = MailDates.clock.replace(isoDate.replace(timeRange.replace(line, " "), " "), " ")
        val description = if (header.token.isEmpty()) withoutTime else withoutTime.replace(header.token, " ")
        val explicit = place.find(description)?.groupValues?.get(1)?.clean()
        var origin: String? = null
        var destination: String? = null
        val location = when (header.kind) {
            TripSegmentKind.HOTEL, TripSegmentKind.MEETING -> {
                val name = rangeOnly.replace(checkout.replace(checkin.replace(description, " "), " "), " ")
                    .trim().replace(placeLabel, "").clean()
                explicit ?: name?.takeUnless { hotel.matches(it) || meeting.matches(it) }
            }
            else -> {
                val path = travelLabels.replace(description, " ")
                val parts = route.split(path, limit = 2)
                if (parts.size == 2) {
                    origin = parts[0].clean()
                    destination = parts[1].clean()
                }
                explicit
            }
        }
        return TripSegment(
            kind = header.kind,
            title = line.safeTripTake(180),
            code = header.code,
            startTimeIso = start?.format(iso),
            endTimeIso = end?.format(iso),
            origin = origin,
            destination = destination,
            location = location,
        )
    }

    private fun String.clean(): String? = trim { it.isWhitespace() || it in ":,;|/()[]{}~–—-" }
        .replace(spaces, " ").safeTripTake(160).ifBlank { null }
}
