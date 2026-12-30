// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.connectors.proactive.CalendarGap
import io.sunaro.app.core.connectors.proactive.EmailSignalKind
import io.sunaro.app.core.connectors.proactive.EmailSummarySignal
import io.sunaro.app.core.connectors.proactive.FollowupSuggestion
import io.sunaro.app.core.connectors.proactive.FollowupTodo
import io.sunaro.app.core.connectors.proactive.ProactiveConfig
import io.sunaro.app.core.connectors.proactive.ProactiveFollowupEngine
import io.sunaro.app.core.connectors.proactive.ProactiveFollowupResult
import io.sunaro.app.core.connectors.proactive.ProactiveInput
import io.sunaro.app.core.connectors.proactive.QuietHours
import io.sunaro.app.core.connectors.proactive.SuggestionStatus
import io.sunaro.app.core.connectors.providers.BaseWorkspaceClient
import io.sunaro.app.core.connectors.providers.ConnectorApprovalException
import io.sunaro.app.core.connectors.providers.ConnectorException
import io.sunaro.app.core.connectors.providers.ConnectorProtocolException
import io.sunaro.app.core.connectors.providers.ConnectorProvider
import io.sunaro.app.core.connectors.providers.ConnectorSecurityException
import io.sunaro.app.core.connectors.providers.ConnectorValidationException
import io.sunaro.app.core.connectors.providers.FeishuWorkspaceClient
import io.sunaro.app.core.connectors.providers.NotionParentType
import io.sunaro.app.core.connectors.providers.NotionWorkspaceClient
import io.sunaro.app.core.connectors.providers.SlackWorkspaceClient
import io.sunaro.app.core.connectors.providers.WorkspaceItem
import io.sunaro.app.core.connectors.providers.WorkspaceItemKind
import io.sunaro.app.core.connectors.providers.WorkspaceWriteAction
import io.sunaro.app.core.connectors.providers.WorkspaceWriteReceipt
import io.sunaro.app.core.connectors.providers.WriteApproval
import io.sunaro.app.core.connectors.providers.redactSecrets
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.math.BigInteger
import java.net.URLEncoder
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.random.Random

/**
 * T23_ConnectorsProvidersProactive fuzz suite.
 *
 * Targets:
 *  - ConnectorProviderApi.kt (WriteApproval hashing/issue, action canonicalization)
 *  - FeishuSlackNotionClients.kt (validation envelope, URL hardening, secret redaction,
 *    Feishu/Slack/Notion JSON response parsing)
 *  - ProactiveFollowupEngine.kt (suggestion state machine, quiet hours, calendar gap matching)
 *
 * Pure JVM logic only: no Android Context/Bitmap/Uri/Log is instantiated.
 * Defects are accumulated per test and surfaced in one assertion message so that a single
 * failing assertion reports every violated invariant found by the fuzzer.
 */
class Fuzz_T23_ConnectorsProvidersProactive_Test {

    private companion object {
        const val MINUTE = 60_000L
        const val HOUR = 3_600_000L
        const val DAY = 24 * HOUR

        val WEIRD_TOKENS = listOf(
            "", " ", "\t", "\n", "\r\n", "\u0000", "\u0001\u0007\u001b", "\u007f",
            "\u3000", "\u202E", "\u202A\u200F", "\uFEFF", "\uFFFD",
            "😀", "👨‍👩‍👧‍👦", "\uD83D", "\uDE00", "a\uD83D", "\uDE00b",
            "..", "../", "..\\", "/", "\\", "red", "redact", "redacted", "token",
            "secret", "Bearer x", "https://evil.com", "a:b", "';--", "\"", "{", "}",
        )

        val VALID_ZONES = listOf(
            ZoneOffset.UTC,
            ZoneId.of("Asia/Shanghai"),
            ZoneId.of("America/New_York"),
            ZoneId.of("Europe/London"),
            ZoneOffset.ofHours(18),
            ZoneOffset.ofHours(-18),
            ZoneId.of("Pacific/Kiritimati"),
        )

        val EXTREME_TIMES = listOf(
            Long.MIN_VALUE,
            Long.MIN_VALUE + 1,
            Long.MIN_VALUE / 2,
            -1_000_000_000_000_000L,
            -1L,
            0L,
            1L,
            1_700_000_000_000L,
            Long.MAX_VALUE / 2,
            Long.MAX_VALUE - 1_000_000_000L,
            Long.MAX_VALUE - 1_000_000L,
            Long.MAX_VALUE - 400_000L,
            Long.MAX_VALUE - 1,
            Long.MAX_VALUE,
        )

        val INVALID_IDENTIFIERS = listOf(
            "", " ", "..", "../x", "a..b", "a/b", "a\\b", "\u0000x", "中文",
            "-abc", ".abc", "@abc", "a b", "a\nb", "a\tb", "a".repeat(201),
        )
    }

    private class Defects(private val scope: String) {
        private val lines = linkedSetOf<String>()

        fun add(key: String, detail: String) {
            if (lines.size < 18) lines.add("[$key] $detail")
        }

        fun check(condition: Boolean, key: String, detail: () -> String) {
            if (!condition) add(key, detail())
        }

        fun finish() {
            if (lines.isNotEmpty()) {
                fail("$scope fuzz findings (${lines.size}):\n" + lines.joinToString("\n"))
            }
        }
    }

    private fun Random.weird(maxLen: Int): String {
        if (maxLen <= 0) return ""
        if (nextInt(12) == 0) {
            val token = WEIRD_TOKENS[nextInt(WEIRD_TOKENS.size)]
            return if (token.length > maxLen) token.substring(0, maxLen) else token
        }
        val target = nextInt(0, maxLen + 1)
        val sb = StringBuilder()
        var guard = 0
        while (sb.length < target && guard < target + 8) {
            guard++
            when (nextInt(13)) {
                0 -> sb.append(nextInt(0, 0x20).toChar())
                1 -> sb.append('\u0000')
                2 -> sb.append("😀")
                3 -> sb.append(if (nextBoolean()) '\uD83D' else '\uDE00')
                4 -> sb.append('\u202E')
                5 -> sb.append('\u3000')
                6 -> sb.append('"')
                7 -> sb.append('\\')
                8 -> sb.append(WEIRD_TOKENS[nextInt(WEIRD_TOKENS.size)])
                else -> sb.append(nextInt(0x20, 0x7F).toChar())
            }
        }
        val s = sb.toString()
        return if (s.length > maxLen) s.substring(0, maxLen) else s
    }

    private fun Random.printableToken(): String {
        val pool = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz0123456789_-.,;:/?=+"
        val len = nextInt(6, 28)
        val sb = StringBuilder()
        repeat(len) { sb.append(pool[nextInt(pool.length)]) }
        return sb.toString()
    }

    private fun isWellFormedUtf16(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c.isHighSurrogate()) {
                if (i + 1 >= s.length || !s[i + 1].isLowSurrogate()) return false
                i += 2
                continue
            }
            if (c.isLowSurrogate()) return false
            i++
        }
        return true
    }

    // -----------------------------------------------------------------------
    // 1. WriteApproval hashing / issue invariants
    // -----------------------------------------------------------------------

    @Test
    fun fuzzWriteApprovalHashesAndIssue() {
        val rnd = Random(0x7A23_0001)
        val defects = Defects("WriteApproval")
        val hex64 = Regex("^[0-9a-f]{64}$")

        fun randomAction(round: Int): WorkspaceWriteAction = when (if (round < 400) rnd.nextInt(3) else rnd.nextInt(3, 8)) {
            3 -> WorkspaceWriteAction.FeishuTask(rnd.weird(80), rnd.weird(40), rnd.nextLong())
            4 -> WorkspaceWriteAction.DingTalkTodo(rnd.weird(80), rnd.weird(40), rnd.nextLong())
            5 -> WorkspaceWriteAction.DingTalkCalendarEvent(rnd.weird(40), rnd.weird(20), rnd.weird(20))
            6 -> WorkspaceWriteAction.FeishuCalendarEvent(rnd.weird(40), rnd.weird(40), rnd.nextLong(), rnd.nextLong())
            7 -> WorkspaceWriteAction.GoogleGmailSend(rnd.weird(40), rnd.weird(40), rnd.weird(80))
            0 -> WorkspaceWriteAction.FeishuMessage(
                receiveId = if (rnd.nextInt(4) == 0) rnd.weird(40) else "oc_${rnd.nextInt(1000)}",
                text = rnd.weird(80),
                receiveIdType = listOf("chat_id", "open_id", "union_id", "user_id", "email", " CHAT_ID ", "Open_Id")
                    .let { it[rnd.nextInt(it.size)] },
            )
            1 -> WorkspaceWriteAction.SlackMessage(
                channel = if (rnd.nextInt(4) == 0) rnd.weird(30) else "C${rnd.nextInt(1000)}",
                text = rnd.weird(80),
                threadTs = if (rnd.nextBoolean()) null else "1700000000.00${rnd.nextInt(100)}",
            )
            else -> WorkspaceWriteAction.NotionPage(
                parentId = if (rnd.nextInt(4) == 0) rnd.weird(30) else "p${rnd.nextInt(1000)}",
                title = rnd.weird(80),
                body = rnd.weird(120),
                parentType = if (rnd.nextBoolean()) NotionParentType.PAGE else NotionParentType.DATABASE,
                titleProperty = listOf("title", " 标题 ", "Name", rnd.weird(20)).let { it[rnd.nextInt(it.size)] },
            )
        }

        // Preserve the original seeded rounds before exercising the additional action variants.
        repeat(900) { round ->
            val action = randomAction(round)
            val target1 = WriteApproval.targetHash(action)
            val target2 = WriteApproval.targetHash(action)
            val content1 = WriteApproval.contentHash(action)
            val content2 = WriteApproval.contentHash(action)
            defects.check(target1 == target2 && content1 == content2, "hash-determinism") {
                "round=$round target/content hash not deterministic for $action"
            }
            defects.check(hex64.matches(target1) && hex64.matches(content1), "hash-format") {
                "round=$round non-hex-64 hash target=$target1 content=$content1"
            }

            val now = rnd.nextLong(-10_000L, 1_000_000L)
            val expires = now + rnd.nextLong(1L, 100_000L)
            val issued = runCatching {
                WriteApproval.issue(action.provider, action, "tester", now, expires, "ap-$round")
            }
            if (issued.isFailure) {
                defects.add("issue-valid-rejected", "round=$round threw ${issued.exceptionOrNull()}")
            } else {
                val ap = issued.getOrThrow()
                defects.check(
                    ap.targetHash == target1 && ap.contentHash == content1 &&
                        ap.provider == action.provider && ap.kind == action.kind,
                    "issue-binding",
                ) { "round=$round issue fields not bound to action" }
            }

            // Mutating canonical target or content must change the corresponding hash.
            val changedTarget: WorkspaceWriteAction? = when (action) {
                is WorkspaceWriteAction.FeishuTask, is WorkspaceWriteAction.DingTalkTodo,
                is WorkspaceWriteAction.DingTalkCalendarEvent -> null // Fixed self/primary destination
                is WorkspaceWriteAction.FeishuCalendarEvent -> action.copy(calendarId = action.calendarId + "x")
                is WorkspaceWriteAction.GoogleGmailSend -> action.copy(to = action.to + "x")
                is WorkspaceWriteAction.FeishuMessage ->
                    if (action.receiveId != "mutated-receive-id") action.copy(receiveId = "mutated-receive-id") else null
                is WorkspaceWriteAction.SlackMessage ->
                    if (action.channel != "mutated-channel") action.copy(channel = "mutated-channel") else null
                is WorkspaceWriteAction.NotionPage ->
                    if (action.parentId != "mutated-parent") action.copy(parentId = "mutated-parent") else null
                is WorkspaceWriteAction.GoogleGmailDraft ->
                    if (action.to != "mutated@example.com") action.copy(to = "mutated@example.com") else null
                is WorkspaceWriteAction.GoogleCalendarEvent ->
                    if (action.calendarId != "mutated-cal") action.copy(calendarId = "mutated-cal") else null
                is WorkspaceWriteAction.GoogleDriveFile ->
                    if (action.parentFolderId != "mutated-folder") action.copy(parentFolderId = "mutated-folder") else null
            }
            if (changedTarget != null) {
                defects.check(
                    WriteApproval.targetHash(changedTarget) != target1,
                    "target-hash-collision",
                ) { "round=$round target mutation did not change targetHash ($action)" }
            }
            val changedContent: WorkspaceWriteAction? = when (action) {
                is WorkspaceWriteAction.FeishuTask -> action.copy(dueTimestampSec = null)
                is WorkspaceWriteAction.DingTalkTodo -> action.copy(dueTimeMillis = null)
                is WorkspaceWriteAction.DingTalkCalendarEvent -> action.copy(startIso = action.startIso + "x")
                is WorkspaceWriteAction.FeishuCalendarEvent -> action.copy(endTimestampSec = action.endTimestampSec.inv())
                is WorkspaceWriteAction.GoogleGmailSend -> action.copy(subject = action.subject + "x")
                is WorkspaceWriteAction.FeishuMessage ->
                    if (action.text != "mutated-text") action.copy(text = "mutated-text") else null
                is WorkspaceWriteAction.SlackMessage ->
                    if (action.text != "mutated-text") action.copy(text = "mutated-text") else null
                is WorkspaceWriteAction.NotionPage ->
                    if (action.title != "mutated-title") action.copy(title = "mutated-title") else null
                is WorkspaceWriteAction.GoogleGmailDraft ->
                    if (action.body != "mutated-body") action.copy(body = "mutated-body") else null
                is WorkspaceWriteAction.GoogleCalendarEvent ->
                    if (action.summary != "mutated-summary") action.copy(summary = "mutated-summary") else null
                is WorkspaceWriteAction.GoogleDriveFile ->
                    if (action.name != "mutated-name") action.copy(name = "mutated-name") else null
            }
            if (changedContent != null) {
                defects.check(
                    WriteApproval.contentHash(changedContent) != content1,
                    "content-hash-collision",
                ) { "round=$round content mutation did not change contentHash ($action)" }
            }

            // Issue validation must reject invalid inputs with IllegalArgumentException.
            val other = ConnectorProvider.entries[(action.provider.ordinal + 1) % ConnectorProvider.entries.size]
            val badIssue = runCatching {
                WriteApproval.issue(other, action, "tester", now, expires, "ap-bad")
            }
            defects.check(badIssue.exceptionOrNull() is IllegalArgumentException, "issue-provider") {
                "round=$round mismatched provider not rejected: ${badIssue.exceptionOrNull()}"
            }
            val blankApprover = runCatching {
                WriteApproval.issue(action.provider, action, " \u3000", now, expires, "ap-bad")
            }
            defects.check(blankApprover.exceptionOrNull() is IllegalArgumentException, "issue-approver") {
                "round=$round blank approvedBy not rejected: ${blankApprover.exceptionOrNull()}"
            }
            val blankId = runCatching {
                WriteApproval.issue(action.provider, action, "tester", now, expires, " ")
            }
            defects.check(blankId.exceptionOrNull() is IllegalArgumentException, "issue-id") {
                "round=$round blank approvalId not rejected: ${blankId.exceptionOrNull()}"
            }
            val badExpiry = runCatching {
                WriteApproval.issue(action.provider, action, "tester", now, now, "ap-bad")
            }
            defects.check(badExpiry.exceptionOrNull() is IllegalArgumentException, "issue-expiry") {
                "round=$round expires==now not rejected: ${badExpiry.exceptionOrNull()}"
            }
        }

        // UTF-8 encoding is lossy for unpaired surrogates: distinct contents collapse to the same hash.
        val loneHigh = WorkspaceWriteAction.FeishuMessage("oc_1", "\uD800")
        val question = WorkspaceWriteAction.FeishuMessage("oc_1", "?")
        if (WriteApproval.contentHash(loneHigh) == WriteApproval.contentHash(question)) {
            defects.add(
                "surrogate-content-hash-collision",
                "FeishuMessage text \"\\uD800\" and \"?\" share contentHash=${WriteApproval.contentHash(loneHigh)}",
            )
        }
        val slackLoneLow = WorkspaceWriteAction.SlackMessage("C1", "\uDC00")
        val slackQuestion = WorkspaceWriteAction.SlackMessage("C1", "?")
        if (WriteApproval.contentHash(slackLoneLow) == WriteApproval.contentHash(slackQuestion)) {
            defects.add(
                "surrogate-content-hash-collision-slack",
                "SlackMessage text \"\\uDC00\" and \"?\" share contentHash",
            )
        }
        val notionLone = WorkspaceWriteAction.NotionPage("p1", "\uD800", "")
        val notionQuestion = WorkspaceWriteAction.NotionPage("p1", "?", "")
        if (WriteApproval.contentHash(notionLone) == WriteApproval.contentHash(notionQuestion)) {
            defects.add(
                "surrogate-content-hash-collision-notion",
                "NotionPage title \"\\uD800\" and \"?\" share contentHash",
            )
        }

        defects.finish()
    }

    // -----------------------------------------------------------------------
    // 2. redactSecrets fuzz + credential redaction invariants
    // -----------------------------------------------------------------------

    @Test
    fun fuzzRedactSecrets() {
        val rnd = Random(0x7A23_0002)
        val defects = Defects("RedactSecrets")

        repeat(400) { round ->
            val token = if (rnd.nextInt(5) == 0) null else rnd.printableToken()
            val raw = rnd.weird(220)
            val first = runCatching { redactSecrets(raw, token) }
            if (first.isFailure) {
                defects.add("exception", "round=$round threw ${first.exceptionOrNull()}")
                return@repeat
            }
            val out = first.getOrThrow()
            val second = redactSecrets(raw, token)
            defects.check(out == second, "determinism") { "round=$round non-deterministic output" }
            defects.check(out.length <= 160, "max-length") { "round=$round output length=${out.length} > 160" }
            defects.check(
                out.none { it == '\r' || it == '\n' || it == '\t' },
                "control-collapse",
            ) { "round=$round output contains CR/LF/TAB" }
            if (token != null && token.length >= 6 && !"[redacted]".contains(token)) {
                defects.check(!out.contains(token), "token-leak") {
                    "round=$round output leaked token=$token raw=${raw.take(40)}"
                }
            }
            if (token != null) {
                val encoded = URLEncoder.encode(token, "UTF-8")
                val rawWithToken = "pre $token mid $encoded post"
                val redacted = redactSecrets(rawWithToken, token)
                if (encoded.length >= 6 && !"[redacted]".contains(encoded)) {
                    defects.check(!redacted.contains(encoded), "encoded-token-leak") {
                        "round=$round URL-encoded token leaked: $encoded -> $redacted"
                    }
                }
            }
        }

        // Credential suffixes after delimiters leak because regex value class stops at , ; " ' }.
        val commaLeak = redactSecrets("{\"access_token\":\"s3cr3t,part2\"}", null)
        defects.check(!commaLeak.contains("part2"), "comma-suffix-leak") {
            "access_token JSON value after comma not redacted: $commaLeak"
        }
        val semicolonLeak = redactSecrets("access_token=s3cr3t;part2", null)
        defects.check(!semicolonLeak.contains("part2"), "semicolon-suffix-leak") {
            "access_token value after semicolon not redacted: $semicolonLeak"
        }
        val quoteLeak = redactSecrets("access_token='supersecret'", null)
        defects.check(!quoteLeak.contains("supersecret"), "single-quote-leak") {
            "single-quoted access_token field not redacted: $quoteLeak"
        }

        // Placeholder "[redacted]" itself contains token spellings such as "red", "redact", "redacted".
        val placeholderLeak = redactSecrets("prefix redact suffix", "redact")
        defects.check(!placeholderLeak.contains("redact"), "placeholder-self-leak") {
            "token 'redact' still present in redacted output: $placeholderLeak"
        }

        // take(160) can cut a surrogate pair in half.
        val cutInput = "a".repeat(159) + "😀"
        val cutOutput = redactSecrets(cutInput, null)
        defects.check(isWellFormedUtf16(cutOutput), "truncated-surrogate") {
            "take(160) produced ill-formed UTF-16 (unpaired surrogate) at tail"
        }

        defects.finish()
    }

    // -----------------------------------------------------------------------
    // 3. BaseWorkspaceClient validation / officialUrl / parseObject fuzz
    // -----------------------------------------------------------------------

    private class ProbeClient(
        provider: ConnectorProvider,
        baseUrl: String,
        now: () -> Long = { 1_000L },
    ) : BaseWorkspaceClient(provider, OkHttpClient(), baseUrl, now) {
        fun token(t: String) = requireToken(t)
        fun limit(l: Int) = validateLimit(l)
        fun ident(v: String) = requireSafeIdentifier(v, "id")
        fun text(v: String, label: String = "text", max: Int = 8_000) = requireWriteText(v, label, max)
        fun approval(token: String, action: WorkspaceWriteAction, approval: WriteApproval) =
            validateWriteApproval(token, action, approval)
        fun url(vararg segments: String, query: Map<String, String> = emptyMap()): HttpUrl =
            officialUrl(*segments, query = query)
        fun parse(body: String, token: String = "tok"): JsonObject = parseObject(body, token)

        override suspend fun listRecentItems(token: String, limit: Int): Result<List<WorkspaceItem>> =
            Result.success(emptyList<WorkspaceItem>())

        override suspend fun submitApprovedWrite(
            token: String,
            action: WorkspaceWriteAction,
            approval: WriteApproval,
        ): Result<WorkspaceWriteReceipt> =
            Result.failure<WorkspaceWriteReceipt>(UnsupportedOperationException("not used"))
    }

    private fun expectedSafeIdentifier(value: String): Boolean {
        if (value.isEmpty() || value.length > 200 || value.contains("..")) return false
        val first = value[0]
        if (!(first in 'A'..'Z' || first in 'a'..'z' || first in '0'..'9')) return false
        return value.all { c ->
            c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c == '.' || c == '_' || c == '@' || c == '-'
        }
    }

    @Test
    fun fuzzBaseWorkspaceClientValidationAndOfficialUrl() {
        val rnd = Random(0x7A23_0003)
        val defects = Defects("BaseWorkspaceClient")
        val probe = ProbeClient(ConnectorProvider.FEISHU, "https://open.feishu.cn")
        val testJson = Json {
            isLenient = true
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        repeat(400) { round ->
            // requireToken
            val token = when (rnd.nextInt(4)) {
                0 -> rnd.weird(40)
                1 -> "a".repeat(rnd.nextInt(4080, 4100))
                2 -> "tok_${rnd.nextInt(1000)}"
                else -> buildString {
                    repeat(rnd.nextInt(1, 20)) {
                        append((0x21 + rnd.nextInt(0x7e - 0x21 + 1)).toChar())
                    }
                }
            }
            val expectedTokenOk = token.length in 1..4096 && token.all { it.code in 0x21..0x7e }
            val tokenRes = runCatching { probe.token(token) }
            if (expectedTokenOk) {
                defects.check(tokenRes.isSuccess, "token-valid-rejected") {
                    "round=$round valid token rejected: ${tokenRes.exceptionOrNull()}"
                }
            } else {
                defects.check(tokenRes.exceptionOrNull() is ConnectorSecurityException, "token-invalid-accepted") {
                    "round=$round invalid token not ConnectorSecurityException: ${tokenRes.exceptionOrNull()}"
                }
            }

            // validateLimit
            val limit = when (rnd.nextInt(5)) {
                0 -> rnd.nextInt(-100, 400)
                1 -> listOf(Int.MIN_VALUE, -1, 0, 1, 100, 101, Int.MAX_VALUE)[rnd.nextInt(7)]
                else -> rnd.nextInt(-5, 110)
            }
            val limitRes = runCatching { probe.limit(limit) }
            if (limit in 1..100) {
                defects.check(limitRes.isSuccess, "limit-valid-rejected") {
                    "round=$round limit=$limit rejected: ${limitRes.exceptionOrNull()}"
                }
            } else {
                defects.check(limitRes.exceptionOrNull() is ConnectorValidationException, "limit-invalid-accepted") {
                    "round=$round limit=$limit not ConnectorValidationException: ${limitRes.exceptionOrNull()}"
                }
            }

            // requireSafeIdentifier
            val ident = when (rnd.nextInt(5)) {
                0 -> rnd.weird(230)
                1 -> "id_${rnd.nextInt(1000)}"
                2 -> INVALID_IDENTIFIERS[rnd.nextInt(INVALID_IDENTIFIERS.size)]
                3 -> "a".repeat(rnd.nextInt(190, 210))
                else -> rnd.weird(20)
            }
            val expectedSafe = expectedSafeIdentifier(ident)
            val identRes = runCatching { probe.ident(ident) }
            if (expectedSafe) {
                defects.check(identRes.isSuccess && identRes.getOrNull() == ident, "identifier-valid-rejected") {
                    "round=$round valid identifier rejected: '${ident.take(40)}' -> ${identRes.exceptionOrNull()}"
                }
            } else {
                defects.check(identRes.exceptionOrNull() is ConnectorValidationException, "identifier-invalid-accepted") {
                    "round=$round unsafe identifier accepted: '${ident.take(60)}'"
                }
            }

            // requireWriteText
            val max = listOf(1, 10, 2000, 8000)[rnd.nextInt(4)]
            val text = when (rnd.nextInt(4)) {
                0 -> rnd.weird(minOf(max + 5, 120))
                1 -> "x".repeat(max + 1)
                2 -> "x".repeat(max)
                else -> listOf("", " ", "\u3000\u3000", "\u0000")[rnd.nextInt(4)]
            }
            val expectedTextOk = !text.isBlank() && text.length <= max
            val textRes = runCatching { probe.text(text, "text", max) }
            if (expectedTextOk) {
                defects.check(textRes.isSuccess, "text-valid-rejected") {
                    "round=$round text len=${text.length} max=$max rejected: ${textRes.exceptionOrNull()}"
                }
            } else {
                defects.check(textRes.exceptionOrNull() is ConnectorValidationException, "text-invalid-accepted") {
                    "round=$round invalid text len=${text.length} max=$max accepted/other: ${textRes.exceptionOrNull()}"
                }
            }

            // officialUrl with random path segments and query parameters
            val segCount = rnd.nextInt(1, 4)
            val segments = List(segCount) {
                when (rnd.nextInt(6)) {
                    0 -> listOf("", ".", "..", "a/b", "a\\b", "../x")[rnd.nextInt(6)]
                    else -> rnd.weird(24)
                }
            }.toTypedArray()
            val validSegments = segments.all {
                it.isNotEmpty() && it != "." && it != ".." && !it.contains('/') && !it.contains('\\')
            }
            val query = linkedMapOf<String, String>()
            repeat(rnd.nextInt(0, 4)) {
                query[rnd.weird(10)] = rnd.weird(24)
            }
            val urlRes = runCatching { probe.url(*segments, query = query) }
            if (validSegments) {
                val url = urlRes.getOrNull()
                if (url == null) {
                    defects.add("official-url-valid-rejected", "round=$round segments=${segments.toList()} err=${urlRes.exceptionOrNull()}")
                } else {
                    defects.check(
                        url.isHttps && url.host == "open.feishu.cn" && url.port == 443 &&
                            url.encodedUsername.isEmpty() && url.encodedPassword.isEmpty() &&
                            url.encodedPath.startsWith("/") && !url.encodedPath.contains("/../"),
                        "official-url-shape",
                    ) { "round=$round unsafe built url=$url" }
                }
            } else {
                defects.check(urlRes.exceptionOrNull() is ConnectorSecurityException, "official-url-invalid-accepted") {
                    "round=$round bad segments=${segments.toList()} -> $urlRes"
                }
            }

            // parseObject on random strings / objects
            val body = if (rnd.nextBoolean()) {
                buildJsonObject {
                    put("k${rnd.nextInt(5)}", JsonPrimitive(rnd.weird(80)))
                    if (rnd.nextBoolean()) put("nested", buildJsonObject { put("n", JsonPrimitive(rnd.nextInt())) })
                }.toString()
            } else {
                rnd.weird(120)
            }
            val reference = runCatching { testJson.parseToJsonElement(body) }.getOrNull()
            val expectedObject = reference is JsonObject
            val parseRes = runCatching { probe.parse(body, "tok") }
            if (expectedObject) {
                defects.check(parseRes.isSuccess, "parse-valid-object-rejected") {
                    "round=$round valid object rejected: body=${body.take(80)} err=${parseRes.exceptionOrNull()}"
                }
            } else {
                defects.check(parseRes.exceptionOrNull() is ConnectorProtocolException, "parse-invalid-accepted") {
                    "round=$round non-object accepted or wrong exception: body=${body.take(80)} -> ${parseRes.exceptionOrNull()}"
                }
            }
        }

        // Deep JSON nesting must not escape parseObject as an Error (StackOverflowError).
        for (depth in listOf(100, 500, 1500)) {
            val deepArray = "[".repeat(depth) + "0" + "]".repeat(depth)
            val res = runCatching { probe.parse(deepArray) }
            val ex = res.exceptionOrNull()
            defects.check(ex == null || ex is ConnectorException, "parse-deep-error") {
                "depth=$depth parseObject escaped as ${ex?.javaClass?.name}: ${ex?.message?.take(80)}"
            }
            val deepObject = "{\"a\":" + "[".repeat(depth) + "0" + "]".repeat(depth) + "}"
            val objRes = runCatching { probe.parse(deepObject) }
            val objEx = objRes.exceptionOrNull()
            defects.check(objEx == null || objEx is ConnectorException, "parse-deep-object-error") {
                "depth=$depth parseObject(object) escaped as ${objEx?.javaClass?.name}: ${objEx?.message?.take(80)}"
            }
        }

        // Base URL origin pinning.
        val invalidBaseUrls = listOf(
            "",
            " ",
            "http://open.feishu.cn",
            "https://open.feishu.cn.evil.com",
            "https://evil.com",
            "https://open.feishu.cn:8443",
            java.net.URI("https", "user:pass", "open.feishu.cn", -1, null, null, null).toASCIIString(),
            "https://user@open.feishu.cn",
            "https://open.feishu.cn/open-apis",
            "https://open.feishu.cn//",
            "https://open.feishu.cn?x=1",
            "https://open.feishu.cn#frag",
            "https://open.feishu.cn.",
            "https://open.feishu.cn\\@evil.com",
            "file:///etc/passwd",
        )
        for (bad in invalidBaseUrls) {
            val badProbe = ProbeClient(ConnectorProvider.FEISHU, bad)
            val res = runCatching { badProbe.url("v1", "search") }
            defects.check(res.exceptionOrNull() is ConnectorSecurityException, "base-url-not-rejected") {
                "baseUrl='$bad' not rejected: $res"
            }
        }
        val validBaseUrls = listOf(
            "https://open.feishu.cn",
            "https://open.feishu.cn/",
            "https://OPEN.FEISHU.CN/",
            "https://open.feishu.cn:443/",
        )
        for (good in validBaseUrls) {
            val goodProbe = ProbeClient(ConnectorProvider.FEISHU, good)
            val res = runCatching { goodProbe.url("v1", "search") }
            defects.check(res.isSuccess, "base-url-valid-rejected") {
                "baseUrl='$good' rejected: ${res.exceptionOrNull()}"
            }
        }

        defects.finish()
    }

    // -----------------------------------------------------------------------
    // 4. Client pre-network validation (approval + action validation)
    // -----------------------------------------------------------------------

    private suspend fun expectFailureType(
        defects: Defects,
        key: String,
        label: String,
        expected: Class<out Throwable>,
        block: suspend () -> Result<*>,
    ) {
        val res = try {
            block()
        } catch (t: Throwable) {
            defects.add("$key-threw", "$label threw synchronously: ${t.javaClass.name}: ${t.message}")
            return
        }
        val ex = res.exceptionOrNull()
        if (ex == null || !expected.isInstance(ex)) {
            defects.add(key, "$label expected ${expected.simpleName} but got ${ex?.javaClass?.name}: ${ex?.message}")
        }
    }

    @Test
    fun fuzzClientPreNetworkValidation() = runTest {
        val rnd = Random(0x7A23_0004)
        val defects = Defects("ConnectorClients")
        var clock = 1_700_000_000_000L
        val now = clock
        val expires = now + 60_000L
        val tokenOk = "demo-valid_token.123"

        val feishu = FeishuWorkspaceClient(
            httpClient = OkHttpClient(),
            defaultChatId = null,
            baseUrl = "https://open.feishu.cn",
            nowMillis = { clock },
        )
        val slack = SlackWorkspaceClient(
            httpClient = OkHttpClient(),
            defaultChannelId = null,
            baseUrl = "https://slack.com",
            nowMillis = { clock },
        )
        val notion = NotionWorkspaceClient(
            httpClient = OkHttpClient(),
            baseUrl = "https://api.notion.com",
            nowMillis = { clock },
        )

        fun badToken(): String = when (rnd.nextInt(5)) {
            0 -> ""
            1 -> "   "
            2 -> "tok en"
            3 -> "tok\u0000en"
            4 -> "\uD83D\uDE00"
            else -> "a".repeat(4097)
        }

        val invalidReceiveIdTypes = listOf(
            "", "chatid", "chat_id2", "openid", "channel", "chat id", "chat/id",
            "邮箱", "\u0000", "chat\u0000id", "a".repeat(64),
        )
        val invalidThreadTs = listOf(
            "", " ", "123", "123.", ".456", "123.456.789",
            "123456789012345678901.1", "1.12345678901", " 123.456", "123.456 ",
            "-1.0", "1e3.4", "abc.def", "١٢٣.٤",
        )
        val invalidTitleProps = listOf(
            "", "   ", "a".repeat(101), "a\u0000b", "a\nb", "a\rb", "\t\n", "a".repeat(80) + "\u0001",
        )
        val longText = "x".repeat(8_001)
        val longTitle = "t".repeat(2_001)
        val longBody = "b".repeat(20_001)
        val tooManyParagraphs = (1..91).joinToString("\n") { "p$it" }

        fun safeFeishu(): WorkspaceWriteAction.FeishuMessage =
            WorkspaceWriteAction.FeishuMessage("oc_123", "hello", "chat_id")
        fun safeSlack(): WorkspaceWriteAction.SlackMessage =
            WorkspaceWriteAction.SlackMessage("C123", "hello", null)
        fun safeNotion(): WorkspaceWriteAction.NotionPage =
            WorkspaceWriteAction.NotionPage("p123", "title", "body")

        fun clientFor(provider: ConnectorProvider): BaseWorkspaceClient = when (provider) {
            ConnectorProvider.FEISHU -> feishu
            ConnectorProvider.SLACK -> slack
            ConnectorProvider.NOTION -> notion
            else -> error("unexpected provider in 3-client fixture: $provider")
        }

        repeat(300) { round ->
            when (rnd.nextInt(12)) {
                0 -> {
                    val provider = ConnectorProvider.entries[rnd.nextInt(3)]
                    expectFailureType(
                        defects, "list-bad-token", "round=$round provider=$provider badToken",
                        ConnectorSecurityException::class.java,
                    ) { clientFor(provider).listRecentItems(badToken(), 5) }
                }
                1 -> {
                    val provider = ConnectorProvider.entries[rnd.nextInt(3)]
                    val limit = listOf(Int.MIN_VALUE, -1, 0, 101, 1000, Int.MAX_VALUE)[rnd.nextInt(6)]
                    expectFailureType(
                        defects, "list-bad-limit", "round=$round provider=$provider limit=$limit",
                        ConnectorValidationException::class.java,
                    ) { clientFor(provider).listRecentItems(tokenOk, limit) }
                }
                2 -> {
                    val provider = ConnectorProvider.entries[rnd.nextInt(3)]
                    val badBase = listOf(
                        "https://evil.com", "http://open.feishu.cn", "https://slack.com.evil.com",
                        "https://api.notion.com/v1", "https://api.notion.com:8443",
                    )[rnd.nextInt(5)]
                    val c = when (provider) {
                        ConnectorProvider.FEISHU -> FeishuWorkspaceClient(OkHttpClient(), null, badBase) { clock }
                        ConnectorProvider.SLACK -> SlackWorkspaceClient(OkHttpClient(), null, badBase) { clock }
                        ConnectorProvider.NOTION -> NotionWorkspaceClient(OkHttpClient(), badBase) { clock }
                        else -> error("unexpected provider in 3-client fixture: $provider")
                    }
                    expectFailureType(
                        defects, "list-bad-base", "round=$round provider=$provider base=$badBase",
                        ConnectorSecurityException::class.java,
                    ) { c.listRecentItems(tokenOk, 5) }
                }
                3 -> {
                    val badId = when (rnd.nextInt(3)) {
                        0 -> INVALID_IDENTIFIERS[rnd.nextInt(INVALID_IDENTIFIERS.size)]
                        1 -> "../" + rnd.weird(12)
                        else -> "x/y" + rnd.weird(12)
                    }
                    if (badId.isBlank()) {
                        // blank defaultChatId falls back to list-all (network path), use a guaranteed non-blank bad id
                    }
                    val nonBlankBad = if (badId.isBlank()) "../blank" else badId
                    val c = FeishuWorkspaceClient(OkHttpClient(), nonBlankBad, "https://open.feishu.cn") { clock }
                    expectFailureType(
                        defects, "feishu-bad-chat", "round=$round chatId='${nonBlankBad.take(40)}'",
                        ConnectorValidationException::class.java,
                    ) { c.listRecentItems(tokenOk, 5) }
                }
                4 -> {
                    val badId = INVALID_IDENTIFIERS[rnd.nextInt(INVALID_IDENTIFIERS.size)]
                    val nonBlankBad = if (badId.isBlank()) "bad id" else badId
                    val c = SlackWorkspaceClient(OkHttpClient(), nonBlankBad, "https://slack.com") { clock }
                    expectFailureType(
                        defects, "slack-bad-channel-config", "round=$round channel='${nonBlankBad.take(40)}'",
                        ConnectorValidationException::class.java,
                    ) { c.listRecentItems(tokenOk, 5) }
                }
                5 -> {
                    // Approval validation failures (must happen before any action-specific check / network).
                    val action: WorkspaceWriteAction = when (rnd.nextInt(3)) {
                        0 -> safeFeishu()
                        1 -> safeSlack()
                        else -> safeNotion()
                    }
                    val provider = action.provider
                    val client = clientFor(provider)
                    val issued = WriteApproval.issue(provider, action, "tester", now, expires, "ap-1")
                    val mode = rnd.nextInt(9)
                    when (mode) {
                        0 -> {
                            val otherAction = when (provider) {
                                ConnectorProvider.FEISHU -> safeSlack()
                                ConnectorProvider.SLACK -> safeNotion()
                                ConnectorProvider.NOTION -> safeFeishu()
                                else -> error("unexpected provider in 3-client fixture: $provider")
                            }
                            val otherApproval = WriteApproval.issue(otherAction.provider, otherAction, "tester", now, expires, "ap-x")
                            expectFailureType(
                                defects, "approval-action-provider", "round=$round mode=action-provider",
                                ConnectorApprovalException::class.java,
                            ) { client.submitApprovedWrite(tokenOk, otherAction, otherApproval) }
                        }
                        1 -> {
                            val badAp = issued.copy(provider = ConnectorProvider.entries[(provider.ordinal + 1) % 3])
                            expectFailureType(
                                defects, "approval-provider", "round=$round mode=approval.provider",
                                ConnectorApprovalException::class.java,
                            ) { client.submitApprovedWrite(tokenOk, action, badAp) }
                        }
                        2 -> {
                            val badAp = issued.copy(kind = if (issued.kind == io.sunaro.app.core.connectors.providers.WorkspaceWriteKind.SEND_MESSAGE) io.sunaro.app.core.connectors.providers.WorkspaceWriteKind.CREATE_PAGE else io.sunaro.app.core.connectors.providers.WorkspaceWriteKind.SEND_MESSAGE)
                            expectFailureType(
                                defects, "approval-kind", "round=$round mode=approval.kind",
                                ConnectorApprovalException::class.java,
                            ) { client.submitApprovedWrite(tokenOk, action, badAp) }
                        }
                        3 -> {
                            val badAp = issued.copy(approvalId = " ", approvedBy = "")
                            expectFailureType(
                                defects, "approval-identity", "round=$round mode=approval.blank",
                                ConnectorApprovalException::class.java,
                            ) { client.submitApprovedWrite(tokenOk, action, badAp) }
                        }
                        4 -> {
                            val badAp = issued.copy(expiresAtEpochMillis = issued.issuedAtEpochMillis)
                            expectFailureType(
                                defects, "approval-validity", "round=$round mode=approval.expires<=issued",
                                ConnectorApprovalException::class.java,
                            ) { client.submitApprovedWrite(tokenOk, action, badAp) }
                        }
                        5 -> {
                            clock = expires
                            try {
                                expectFailureType(
                                    defects, "approval-expired", "round=$round mode=expired",
                                    ConnectorApprovalException::class.java,
                                ) { client.submitApprovedWrite(tokenOk, action, issued) }
                            } finally {
                                clock = now
                            }
                        }
                        6 -> {
                            val badAp = issued.copy(targetHash = "0".repeat(64))
                            expectFailureType(
                                defects, "approval-target-hash", "round=$round mode=targetHash",
                                ConnectorApprovalException::class.java,
                            ) { client.submitApprovedWrite(tokenOk, action, badAp) }
                        }
                        7 -> {
                            val badAp = issued.copy(contentHash = "f".repeat(64))
                            expectFailureType(
                                defects, "approval-content-hash", "round=$round mode=contentHash",
                                ConnectorApprovalException::class.java,
                            ) { client.submitApprovedWrite(tokenOk, action, badAp) }
                        }
                        else -> {
                            expectFailureType(
                                defects, "approval-bad-token", "round=$round mode=badToken",
                                ConnectorSecurityException::class.java,
                            ) { client.submitApprovedWrite(badToken(), action, issued) }
                        }
                    }
                }
                6 -> {
                    // Feishu action validation (approval is valid and bound to the malformed action).
                    val action: WorkspaceWriteAction.FeishuMessage = when (rnd.nextInt(3)) {
                        0 -> WorkspaceWriteAction.FeishuMessage(
                            receiveId = "../" + rnd.weird(12),
                            text = "hello",
                            receiveIdType = "chat_id",
                        )
                        1 -> WorkspaceWriteAction.FeishuMessage(
                            receiveId = "oc_123",
                            text = "hello",
                            receiveIdType = invalidReceiveIdTypes[rnd.nextInt(invalidReceiveIdTypes.size)],
                        )
                        else -> WorkspaceWriteAction.FeishuMessage(
                            receiveId = "oc_123",
                            text = if (rnd.nextBoolean()) "" else longText,
                            receiveIdType = "chat_id",
                        )
                    }
                    val ap = WriteApproval.issue(ConnectorProvider.FEISHU, action, "tester", now, expires, "ap-f")
                    expectFailureType(
                        defects, "feishu-action-invalid", "round=$round malformed FeishuMessage should fail validation first",
                        ConnectorValidationException::class.java,
                    ) { feishu.submitApprovedWrite(tokenOk, action, ap) }
                }
                7 -> {
                    // Slack action validation.
                    val action: WorkspaceWriteAction.SlackMessage = when (rnd.nextInt(3)) {
                        0 -> WorkspaceWriteAction.SlackMessage("../bad channel", "hello", null)
                        1 -> WorkspaceWriteAction.SlackMessage(
                            "C123",
                            "hello",
                            invalidThreadTs[rnd.nextInt(invalidThreadTs.size)],
                        )
                        else -> WorkspaceWriteAction.SlackMessage(
                            "C123",
                            if (rnd.nextBoolean()) "  \u3000" else longText,
                            null,
                        )
                    }
                    val ap = WriteApproval.issue(ConnectorProvider.SLACK, action, "tester", now, expires, "ap-s")
                    expectFailureType(
                        defects, "slack-action-invalid", "round=$round malformed SlackMessage should fail validation first",
                        ConnectorValidationException::class.java,
                    ) { slack.submitApprovedWrite(tokenOk, action, ap) }
                }
                8 -> {
                    // Notion action validation.
                    val action: WorkspaceWriteAction.NotionPage = when (rnd.nextInt(6)) {
                        0 -> WorkspaceWriteAction.NotionPage("../bad parent", "title", "body")
                        1 -> WorkspaceWriteAction.NotionPage("p123", if (rnd.nextBoolean()) "   " else longTitle, "body")
                        2 -> WorkspaceWriteAction.NotionPage("p123", "title", longBody)
                        3 -> WorkspaceWriteAction.NotionPage(
                            "p123", "title", "body",
                            titleProperty = invalidTitleProps[rnd.nextInt(invalidTitleProps.size)],
                        )
                        4 -> WorkspaceWriteAction.NotionPage("p123", "title", tooManyParagraphs)
                        else -> WorkspaceWriteAction.NotionPage(
                            "p123", "title", "body",
                            parentType = if (rnd.nextBoolean()) NotionParentType.PAGE else NotionParentType.DATABASE,
                            titleProperty = "a".repeat(101),
                        )
                    }
                    val ap = WriteApproval.issue(ConnectorProvider.NOTION, action, "tester", now, expires, "ap-n")
                    expectFailureType(
                        defects, "notion-action-invalid", "round=$round malformed NotionPage should fail validation first",
                        ConnectorValidationException::class.java,
                    ) { notion.submitApprovedWrite(tokenOk, action, ap) }
                }
                9 -> {
                    // Tampering with an approved action must invalidate the approval.
                    val action = safeFeishu()
                    val ap = WriteApproval.issue(ConnectorProvider.FEISHU, action, "tester", now, expires, "ap-t")
                    val tampered = action.copy(text = action.text + rnd.weird(8))
                    if (tampered != action) {
                        expectFailureType(
                            defects, "approval-tamper-content", "round=$round tampered text",
                            ConnectorApprovalException::class.java,
                        ) { feishu.submitApprovedWrite(tokenOk, tampered, ap) }
                    }
                }
                10 -> {
                    val action = safeSlack()
                    val ap = WriteApproval.issue(ConnectorProvider.SLACK, action, "tester", now, expires, "ap-t2")
                    val tampered = action.copy(threadTs = "1700000000.000001")
                    expectFailureType(
                        defects, "approval-tamper-target", "round=$round tampered threadTs",
                        ConnectorApprovalException::class.java,
                    ) { slack.submitApprovedWrite(tokenOk, tampered, ap) }
                }
                else -> {
                    // Feishu configured chat with non-blank valid id would hit network; only test invalid ids.
                    val badId = INVALID_IDENTIFIERS[rnd.nextInt(INVALID_IDENTIFIERS.size)]
                    if (badId.isNotBlank()) {
                        val c = FeishuWorkspaceClient(OkHttpClient(), badId, "https://open.feishu.cn") { clock }
                        expectFailureType(
                            defects, "feishu-bad-chat-2", "round=$round chat='${badId.take(30)}'",
                            ConnectorValidationException::class.java,
                        ) { c.listRecentItems(tokenOk, 1) }
                    }
                }
            }
        }

        defects.finish()
    }

    // -----------------------------------------------------------------------
    // 5. Private response parsers (Feishu / Slack / Notion) via reflection
    // -----------------------------------------------------------------------

    private fun privateMethod(clazz: Class<*>, name: String, vararg params: Class<*>): Method =
        clazz.getDeclaredMethod(name, *params).apply { isAccessible = true }

    private fun callPrivate(target: Any, method: Method, vararg args: Any?): Any? = try {
        method.invoke(target, *args)
    } catch (e: InvocationTargetException) {
        throw e.targetException ?: e
    }

    private fun Random.postContentJson(): String {
        val locale = buildJsonObject {
            if (nextBoolean()) put("title", JsonPrimitive(weird(20)))
            put(
                "content",
                buildJsonArray {
                    add(
                        buildJsonArray {
                            add(
                                buildJsonObject {
                                    put("tag", JsonPrimitive("text"))
                                    if (nextInt(4) != 0) put("text", JsonPrimitive(weird(40)))
                                },
                            )
                        },
                    )
                },
            )
        }
        val key = listOf("zh_cn", "en_us", "ja_jp", "fr_fr")[nextInt(4)]
        return buildJsonObject { put(key, locale) }.toString()
    }

    @Test
    fun fuzzPrivateResponseParsers() {
        val rnd = Random(0x7A23_0005)
        val defects = Defects("ResponseParsers")

        val feishu = FeishuWorkspaceClient(OkHttpClient(), null, "https://open.feishu.cn") { 0L }
        val slack = SlackWorkspaceClient(OkHttpClient(), null, "https://slack.com") { 0L }
        val notion = NotionWorkspaceClient(OkHttpClient(), "https://api.notion.com") { 0L }

        val mParseFeishuMessage = privateMethod(
            FeishuWorkspaceClient::class.java, "parseFeishuMessage",
            JsonElement::class.java, String::class.java,
        )
        val mParseFeishuChat = privateMethod(
            FeishuWorkspaceClient::class.java, "parseFeishuChat", JsonElement::class.java,
        )
        val mExtractFeishuText = privateMethod(
            FeishuWorkspaceClient::class.java, "extractFeishuText",
            String::class.java, String::class.java,
        )
        val mEnsureFeishuOk = privateMethod(
            FeishuWorkspaceClient::class.java, "ensureFeishuOk",
            JsonObject::class.java, String::class.java,
        )
        val mParseSlackMessage = privateMethod(
            SlackWorkspaceClient::class.java, "parseSlackMessage",
            JsonElement::class.java, Int::class.javaPrimitiveType!!, String::class.java,
        )
        val mParseSlackChannel = privateMethod(
            SlackWorkspaceClient::class.java, "parseSlackChannel", JsonElement::class.java,
        )
        val mEnsureSlackOk = privateMethod(
            SlackWorkspaceClient::class.java, "ensureSlackOk",
            JsonObject::class.java, String::class.java,
        )
        val mParseNotionPage = privateMethod(
            NotionWorkspaceClient::class.java, "parseNotionPage", JsonElement::class.java,
        )
        val mEnsureNotionOk = privateMethod(
            NotionWorkspaceClient::class.java, "ensureNotionOk",
            JsonObject::class.java, String::class.java,
        )
        val mNotionRichText = privateMethod(
            NotionWorkspaceClient::class.java, "notionRichText", String::class.java,
        )

        repeat(320) { round ->
            // --- Feishu message parser ---
            val feishuEl: JsonElement = when (rnd.nextInt(12)) {
                0 -> JsonPrimitive(rnd.weird(30))
                1 -> JsonNull
                2 -> JsonArray(listOf(JsonPrimitive("x")))
                else -> {
                    val content = when (rnd.nextInt(7)) {
                        0 -> ""
                        1 -> buildJsonObject { put("text", JsonPrimitive(rnd.weird(50))) }.toString()
                        2 -> rnd.postContentJson()
                        3 -> rnd.weird(80)
                        4 -> "{not json"
                        5 -> buildJsonArray { add(buildJsonObject { put("text", JsonPrimitive(rnd.weird(30))) }) }.toString()
                        else -> buildJsonObject {
                            put("text", JsonPrimitive(rnd.weird(120)))
                            put("nested", JsonArray(listOf(JsonPrimitive("x"))))
                        }.toString()
                    }
                    val msgType = when (rnd.nextInt(6)) {
                        0 -> "text"
                        1 -> "post"
                        2 -> "image"
                        3 -> rnd.weird(30)
                        4 -> if (rnd.nextInt(10) == 0) "T".repeat(300) else "text"
                        else -> "post"
                    }
                    buildJsonObject {
                        if (rnd.nextInt(6) != 0) {
                            put("message_id", JsonPrimitive(if (rnd.nextInt(5) == 0) "m-$round" else rnd.weird(30)))
                        }
                        put("msg_type", JsonPrimitive(msgType))
                        if (rnd.nextInt(5) != 0) {
                            put("body", buildJsonObject {
                                if (rnd.nextInt(4) != 0) put("content", JsonPrimitive(content))
                            })
                        }
                        if (rnd.nextBoolean()) put("chat_id", JsonPrimitive(rnd.weird(20)))
                        if (rnd.nextBoolean()) put("create_time", JsonPrimitive(rnd.weird(20)))
                        if (rnd.nextInt(3) == 0) put("sender", buildJsonObject { put("id", JsonPrimitive(rnd.weird(20))) })
                    }
                }
            }
            val fMsgRes = runCatching {
                callPrivate(feishu, mParseFeishuMessage, feishuEl, "chat-$round") as WorkspaceItem?
            }
            if (fMsgRes.isFailure) {
                defects.add("feishu-msg-throw", "round=$round threw ${fMsgRes.exceptionOrNull()}")
            } else {
                val item = fMsgRes.getOrNull()
                if (item != null) {
                    defects.check(
                        item.provider == ConnectorProvider.FEISHU && item.kind == WorkspaceItemKind.MESSAGE &&
                            item.id.isNotBlank() && item.summary.length <= 280,
                        "feishu-msg-shape",
                    ) { "round=$round bad WorkspaceItem shape id=${item.id.take(20)} summaryLen=${item.summary.length}" }
                    defects.check(item.title.length <= 80, "feishu-title-overflow") {
                        "round=$round title len=${item.title.length} > 80 (msg_type fallback not truncated): '${item.title.take(40)}'"
                    }
                }
            }

            // Explicit Feishu long msg_type fallback trigger.
            if (round == 0) {
                val longType = buildJsonObject {
                    put("message_id", JsonPrimitive("m-long-type"))
                    put("msg_type", JsonPrimitive("X".repeat(200)))
                }
                val item = callPrivate(feishu, mParseFeishuMessage, longType, "chat") as WorkspaceItem?
                if (item != null && item.title.length > 80) {
                    defects.add(
                        "feishu-title-overflow-explicit",
                        "parseFeishuMessage line 468: msg_type='X'*200 + empty content yields title length=${item.title.length} (>80)",
                    )
                }
            }

            // --- Feishu chat parser ---
            val chatEl: JsonElement = if (rnd.nextInt(8) == 0) {
                JsonPrimitive(rnd.weird(20))
            } else {
                buildJsonObject {
                    if (rnd.nextInt(5) != 0) put("chat_id", JsonPrimitive(if (rnd.nextBoolean()) "oc-$round" else rnd.weird(25)))
                    if (rnd.nextBoolean()) put("name", JsonPrimitive(rnd.weird(60)))
                    if (rnd.nextBoolean()) put("description", JsonPrimitive(rnd.weird(120)))
                    if (rnd.nextBoolean()) put("owner_id", JsonPrimitive(rnd.weird(18)))
                }
            }
            val chatRes = runCatching {
                callPrivate(feishu, mParseFeishuChat, chatEl) as WorkspaceItem?
            }
            if (chatRes.isFailure) {
                defects.add("feishu-chat-throw", "round=$round threw ${chatRes.exceptionOrNull()}")
            } else {
                chatRes.getOrNull()?.let { item ->
                    defects.check(
                        item.provider == ConnectorProvider.FEISHU && item.kind == WorkspaceItemKind.CONVERSATION &&
                            item.id.isNotBlank() && item.title.isNotBlank() && item.summary.length <= 280,
                        "feishu-chat-shape",
                    ) { "round=$round bad chat item titleLen=${item.title.length} summaryLen=${item.summary.length}" }
                }
            }

            // --- extractFeishuText ---
            val rawContent = if (rnd.nextBoolean()) rnd.weird(120) else buildJsonObject {
                put("text", JsonPrimitive(rnd.weird(80)))
                put("content", JsonPrimitive(rnd.postContentJson()))
            }.toString()
            val msgType = listOf("text", "post", "image", rnd.weird(12))[rnd.nextInt(4)]
            val textRes = runCatching {
                callPrivate(feishu, mExtractFeishuText, rawContent, msgType) as? String
            }
            if (textRes.isFailure) {
                defects.add("feishu-extract-throw", "round=$round raw=${rawContent.take(50)} err=${textRes.exceptionOrNull()}")
            } else if (textRes.getOrNull() == null) {
                defects.add("feishu-extract-null", "round=$round returned null")
            }

            // --- ensureFeishuOk ---
            val feishuCode = when (rnd.nextInt(7)) {
                0 -> JsonPrimitive(0)
                1 -> JsonPrimitive("0")
                2 -> JsonPrimitive(rnd.nextInt(1, 1000))
                3 -> JsonPrimitive(rnd.weird(12))
                4 -> JsonNull
                5 -> JsonArray(listOf(JsonPrimitive(1)))
                else -> buildJsonObject { put("x", JsonPrimitive(1)) }
            }
            val feishuRoot = buildJsonObject {
                put("code", feishuCode)
                if (rnd.nextBoolean()) put("msg", JsonPrimitive(rnd.weird(40)))
            }
            val codeStr = (feishuCode as? JsonPrimitive)?.contentOrNullCompat()
            val shouldFeishuThrow = feishuCode !is JsonPrimitive || codeStr?.trim()?.toIntOrNull() != 0
            val fOkRes = runCatching { callPrivate(feishu, mEnsureFeishuOk, feishuRoot, "tok-secret") }
            if (shouldFeishuThrow && fOkRes.isSuccess) {
                defects.add(
                    "feishu-code-malformed-accepted",
                    "round=$round ensureFeishuOk accepted malformed/non-zero code element=${feishuCode.toString().take(40)}",
                )
            }
            if (!shouldFeishuThrow) {
                defects.check(fOkRes.isSuccess, "feishu-code-zero-rejected") {
                    "round=$round ensureFeishuOk rejected code=0: ${fOkRes.exceptionOrNull()}"
                }
            }

            // --- Slack message parser ---
            val slackEl: JsonElement = when (rnd.nextInt(10)) {
                0 -> JsonPrimitive(rnd.weird(20))
                1 -> JsonNull
                2 -> JsonArray(emptyList())
                else -> buildJsonObject {
                    if (rnd.nextBoolean()) put("ts", JsonPrimitive(if (rnd.nextBoolean()) "${rnd.nextInt(1000)}.${rnd.nextInt(1000)}" else rnd.weird(20)))
                    if (rnd.nextBoolean()) put("client_msg_id", JsonPrimitive(rnd.weird(20)))
                    if (rnd.nextInt(5) != 0) put("text", JsonPrimitive(rnd.weird(160)))
                    if (rnd.nextBoolean()) put("user", JsonPrimitive(rnd.weird(16)))
                    if (rnd.nextBoolean()) put("bot_id", JsonPrimitive(rnd.weird(16)))
                    if (rnd.nextBoolean()) put("username", JsonPrimitive(rnd.weird(16)))
                }
            }
            val sMsgRes = runCatching {
                callPrivate(slack, mParseSlackMessage, slackEl, round, "C-$round") as WorkspaceItem?
            }
            if (sMsgRes.isFailure) {
                defects.add("slack-msg-throw", "round=$round threw ${sMsgRes.exceptionOrNull()}")
            } else {
                sMsgRes.getOrNull()?.let { item ->
                    defects.check(
                        item.provider == ConnectorProvider.SLACK && item.kind == WorkspaceItemKind.MESSAGE &&
                            item.id.isNotBlank() && item.title.length <= 80 && item.summary.length <= 280,
                        "slack-msg-shape",
                    ) { "round=$round bad slack item titleLen=${item.title.length} summaryLen=${item.summary.length}" }
                }
            }

            // --- Slack channel parser ---
            val slackChEl: JsonElement = if (rnd.nextInt(8) == 0) {
                JsonPrimitive(rnd.weird(20))
            } else {
                buildJsonObject {
                    if (rnd.nextInt(5) != 0) put("id", JsonPrimitive(if (rnd.nextBoolean()) "C$round" else rnd.weird(20)))
                    if (rnd.nextBoolean()) put("name", JsonPrimitive(rnd.weird(30)))
                    if (rnd.nextBoolean()) put("purpose", buildJsonObject { put("value", JsonPrimitive(rnd.weird(140))) })
                    if (rnd.nextBoolean()) put("topic", buildJsonObject { put("value", JsonPrimitive(rnd.weird(140))) })
                    if (rnd.nextBoolean()) put("user", JsonPrimitive(rnd.weird(16)))
                }
            }
            val sChRes = runCatching {
                callPrivate(slack, mParseSlackChannel, slackChEl) as WorkspaceItem?
            }
            if (sChRes.isFailure) {
                defects.add("slack-channel-throw", "round=$round threw ${sChRes.exceptionOrNull()}")
            } else {
                sChRes.getOrNull()?.let { item ->
                    defects.check(
                        item.provider == ConnectorProvider.SLACK && item.kind == WorkspaceItemKind.CONVERSATION &&
                            item.id.isNotBlank() && item.title.isNotBlank() && item.summary.length <= 280,
                        "slack-channel-shape",
                    ) { "round=$round bad slack channel summaryLen=${item.summary.length}" }
                }
            }

            // --- ensureSlackOk ---
            val slackRoot = buildJsonObject {
                put("ok", when (rnd.nextInt(5)) {
                    0 -> JsonPrimitive(true)
                    1 -> JsonPrimitive(false)
                    2 -> JsonNull
                    3 -> JsonPrimitive("true")
                    else -> JsonPrimitive(rnd.nextInt())
                })
                put("error", JsonPrimitive("Bearer ${rnd.printableToken()}"))
            }
            val sOkRes = runCatching { callPrivate(slack, mEnsureSlackOk, slackRoot, "tok") }
            val okPrimitive = (slackRoot["ok"] as? JsonPrimitive)?.contentOrNullCompat()
            val isOkTrue = okPrimitive == "true"
            if (isOkTrue) {
                defects.check(sOkRes.isSuccess, "slack-ok-true-rejected") {
                    "round=$round ensureSlackOk rejected ok=true: ${sOkRes.exceptionOrNull()}"
                }
            } else {
                defects.check(sOkRes.exceptionOrNull() is ConnectorProtocolException, "slack-ok-false-not-rejected") {
                    "round=$round ensureSlackOk failed to reject ok=${slackRoot["ok"]}: ${sOkRes.exceptionOrNull()}"
                }
            }

            // --- Notion page parser ---
            val notionEl: JsonElement = when (rnd.nextInt(10)) {
                0 -> JsonPrimitive(rnd.weird(20))
                1 -> JsonNull
                2 -> JsonArray(emptyList())
                else -> buildJsonObject {
                    if (rnd.nextInt(5) != 0) put("id", JsonPrimitive(if (rnd.nextBoolean()) "p-$round" else rnd.weird(25)))
                    if (rnd.nextBoolean()) put("archived", JsonPrimitive(rnd.nextBoolean()))
                    if (rnd.nextBoolean()) put("in_trash", JsonPrimitive(rnd.nextBoolean()))
                    if (rnd.nextInt(3) == 0) {
                        put("title", JsonPrimitive(rnd.weird(120)))
                    } else if (rnd.nextBoolean()) {
                        put("properties", buildJsonObject {
                            put("title", buildJsonObject {
                                if (rnd.nextBoolean()) put("type", JsonPrimitive("title"))
                                put("title", buildJsonArray {
                                    if (rnd.nextBoolean()) {
                                        add(buildJsonObject {
                                            if (rnd.nextBoolean()) put("plain_text", JsonPrimitive(rnd.weird(80)))
                                            else put("text", buildJsonObject { put("content", JsonPrimitive(rnd.weird(80))) })
                                        })
                                    }
                                })
                            })
                            if (rnd.nextBoolean()) put("desc", buildJsonObject {
                                put("rich_text", buildJsonArray {
                                    add(buildJsonObject { put("plain_text", JsonPrimitive(rnd.weird(120))) })
                                })
                            })
                        })
                    }
                    if (rnd.nextBoolean()) put("parent", buildJsonObject {
                        when (rnd.nextInt(3)) {
                            0 -> put("page_id", JsonPrimitive(rnd.weird(20)))
                            1 -> put("database_id", JsonPrimitive(rnd.weird(20)))
                            else -> put("workspace", JsonPrimitive(true))
                        }
                    })
                    if (rnd.nextBoolean()) put("last_edited_by", buildJsonObject { put("id", JsonPrimitive(rnd.weird(16))) })
                    if (rnd.nextBoolean()) put("last_edited_time", JsonPrimitive(rnd.weird(20)))
                    if (rnd.nextBoolean()) put("url", JsonPrimitive(rnd.weird(30)))
                }
            }
            val nPageRes = runCatching {
                callPrivate(notion, mParseNotionPage, notionEl) as WorkspaceItem?
            }
            if (nPageRes.isFailure) {
                defects.add("notion-page-throw", "round=$round threw ${nPageRes.exceptionOrNull()}")
            } else {
                nPageRes.getOrNull()?.let { item ->
                    defects.check(
                        item.provider == ConnectorProvider.NOTION && item.kind == WorkspaceItemKind.PAGE &&
                            item.id.isNotBlank() && item.title.isNotBlank() && item.summary.length <= 280,
                        "notion-page-shape",
                    ) { "round=$round bad notion page titleLen=${item.title.length} summaryLen=${item.summary.length}" }
                }
            }

            // Explicit Notion long-title fallback => summary overflow.
            if (round == 0) {
                val longTitlePage = buildJsonObject {
                    put("id", JsonPrimitive("p-long-title"))
                    put("title", JsonPrimitive("A".repeat(500)))
                }
                val item = callPrivate(notion, mParseNotionPage, longTitlePage) as WorkspaceItem?
                if (item != null && item.summary.length > 280) {
                    defects.add(
                        "notion-summary-overflow-explicit",
                        "parseNotionPage line 821: 500-char title with no properties yields summary length=${item.summary.length} (>280)",
                    )
                }
            }

            // --- notionRichText chunking ---
            val richText = when (rnd.nextInt(5)) {
                0 -> rnd.weird(120)
                1 -> "a".repeat(rnd.nextInt(0, 4500))
                2 -> ("x".repeat(1999) + "😀").repeat(rnd.nextInt(1, 3))
                3 -> "😀".repeat(rnd.nextInt(1, 2500))
                else -> buildString {
                    repeat(rnd.nextInt(0, 400)) {
                        when (rnd.nextInt(6)) {
                            0 -> append("😀")
                            1 -> append('\uD83D')
                            2 -> append('\uDE00')
                            3 -> append(rnd.weird(8))
                            else -> append('k')
                        }
                    }
                }
            }
            val rtRes = runCatching {
                callPrivate(notion, mNotionRichText, richText) as JsonArray
            }
            if (rtRes.isFailure) {
                defects.add("notion-richtext-throw", "round=$round threw ${rtRes.exceptionOrNull()}")
            } else {
                val array = rtRes.getOrThrow()
                val chunks = array.map { el ->
                    val obj = el as JsonObject
                    val textObj = obj["text"] as JsonObject
                    (textObj["content"] as JsonPrimitive).content
                }
                defects.check(chunks.all { it.length <= 2000 }, "notion-chunk-size") {
                    "round=$round chunk exceeds 2000 chars: ${chunks.map { it.length }}"
                }
                defects.check(chunks.joinToString("") == richText, "notion-chunk-roundtrip") {
                    "round=$round richText chunks did not round-trip original text"
                }
                if (isWellFormedUtf16(richText)) {
                    defects.check(chunks.all { isWellFormedUtf16(it) }, "notion-chunk-surrogate-split") {
                        "round=$round well-formed text split into chunks with lone surrogate at 2000-char boundary (len=${richText.length})"
                    }
                }
            }
            if (round == 0) {
                val splitText = "a".repeat(1999) + "😀" + "b".repeat(10)
                val chunks = (callPrivate(notion, mNotionRichText, splitText) as JsonArray).map { el ->
                    (((el as JsonObject)["text"] as JsonObject)["content"] as JsonPrimitive).content
                }
                if (!chunks.all { isWellFormedUtf16(it) }) {
                    defects.add(
                        "notion-chunk-surrogate-explicit",
                        "notionRichText line 880: 1999 'a' + emoji split into lone-surrogate chunks lengths=${chunks.map { it.length }}",
                    )
                }
            }

            // --- ensureNotionOk ---
            val notionRoot = when (rnd.nextInt(6)) {
                0 -> buildJsonObject { put("object", JsonPrimitive("error")); put("code", JsonPrimitive("unauthorized")); put("message", JsonPrimitive("bad token ${rnd.printableToken()}")) }
                1 -> buildJsonObject { put("status", JsonPrimitive(rnd.nextInt(400, 600))); put("message", JsonPrimitive("err")) }
                2 -> buildJsonObject { put("status", JsonPrimitive(200)); put("object", JsonPrimitive("page")) }
                3 -> buildJsonObject { put("status", JsonPrimitive(400.5)); put("message", JsonPrimitive("malformed status")) }
                4 -> buildJsonObject { put("status", JsonPrimitive("400")); put("message", JsonPrimitive("string status")) }
                else -> buildJsonObject { put("results", JsonArray(emptyList())) }
            }
            val nOkRes = runCatching { callPrivate(notion, mEnsureNotionOk, notionRoot, "tok") }
            val statusEl = notionRoot["status"]
            val statusNum = (statusEl as? JsonPrimitive)?.contentOrNullCompat()?.trim()?.toDoubleOrNull()
            val objectType = (notionRoot["object"] as? JsonPrimitive)?.contentOrNullCompat()
            val shouldNotionThrow = objectType == "error" ||
                (statusNum != null && (statusNum.isNaN() || statusNum >= 400.0))
            if (shouldNotionThrow) {
                defects.check(nOkRes.exceptionOrNull() is ConnectorProtocolException, "notion-error-not-rejected") {
                    "round=$round ensureNotionOk failed to reject error root $notionRoot -> ${nOkRes.exceptionOrNull()}"
                }
            } else {
                defects.check(nOkRes.isSuccess, "notion-ok-rejected") {
                    "round=$round ensureNotionOk rejected non-error root $notionRoot: ${nOkRes.exceptionOrNull()}"
                }
            }
        }

        defects.finish()
    }

    private fun JsonPrimitive.contentOrNullCompat(): String? =
        if (this is JsonNull) null else content

    // -----------------------------------------------------------------------
    // 6. ProactiveFollowupEngine state machine fuzz
    // -----------------------------------------------------------------------

    private fun Random.normalTime(now: Long, spanForward: Long = 8 * DAY): Long =
        now + nextLong(-2 * DAY, spanForward)

    private fun Random.normalSignal(now: Long, index: Int): EmailSummarySignal {
        val kind = EmailSignalKind.entries[nextInt(3)]
        val id = when (nextInt(10)) {
            0 -> "email-$index"
            1 -> "a:b"
            2 -> "x:y:z"
            3 -> weird(12)
            else -> "sig-$index-${nextInt(4)}"
        }
        val start = if (kind == EmailSignalKind.INVITATION && nextInt(3) != 0) normalTime(now, 5 * DAY) else null
        val end = if (start != null && nextInt(2) == 0) {
            if (nextInt(6) == 0) start - nextLong(0, HOUR) else start + nextLong(MINUTE, 4 * HOUR)
        } else null
        val deadline = if (nextInt(3) == 0) null else normalTime(now, 8 * DAY)
        return EmailSummarySignal(
            id = id,
            sender = weird(20),
            subject = weird(30),
            summary = weird(30),
            kind = kind,
            receivedAt = normalTime(now, 2 * DAY),
            deadlineAt = deadline,
            proposedStartAt = start,
            proposedEndAt = end,
            needsReply = nextInt(4) != 0,
            replied = nextInt(6) == 0,
            handled = nextInt(8) == 0,
        )
    }

    private fun Random.normalTodo(now: Long, index: Int): FollowupTodo {
        val id = when (nextInt(6)) {
            0 -> "todo-$index"
            1 -> "a:b"
            2 -> "x:y:z"
            else -> weird(12)
        }
        return FollowupTodo(
            id = id,
            title = weird(25),
            dueAt = normalTime(now, 8 * DAY),
            estimatedMinutes = listOf(-10, 0, 1, 30, 60, 180, 10_000)[nextInt(7)],
            done = nextInt(8) == 0,
            handled = nextInt(8) == 0,
            linkedEmailId = if (nextInt(3) == 0) weird(12) else null,
        )
    }

    private fun validateResult(
        defects: Defects,
        scope: String,
        result: ProactiveFollowupResult,
        now: Long,
        inputIgnored: Set<String>,
        inputHandled: Set<String>,
        suppressedIds: Set<String>,
        snoozeExpectations: Map<String, Long>,
        maxBuffered: Int,
    ) {
        defects.check(result.suggestions.size <= 3, "$scope-max-suggestions") {
            "suggestions=${result.suggestions.size} exceeds hard max 3"
        }
        defects.check(result.buffered.size <= maxBuffered, "$scope-max-buffered") {
            "buffered=${result.buffered.size} exceeds maxBuffered=$maxBuffered"
        }
        if (result.quietHoursActive) {
            defects.check(result.suggestions.isEmpty(), "$scope-quiet-suggestions") {
                "quietHoursActive=true but suggestions=${result.suggestions.size}"
            }
        } else {
            defects.check(result.buffered.isEmpty(), "$scope-nonquiet-buffer") {
                "quietHoursActive=false but buffered=${result.buffered.size}"
            }
        }
        val all = result.suggestions + result.buffered
        defects.check(all.map { it.id }.toSet().size == all.size, "$scope-duplicate-ids") {
            "duplicate suggestion ids in result: ${all.map { it.id }}"
        }
        for (s in all) {
            defects.check(
                s.requiresUserConfirm && s.status == SuggestionStatus.PENDING_USER_CONFIRM &&
                    s.availableActions.isNotEmpty() && s.action in s.availableActions,
                "$scope-invariants",
            ) { "suggestion ${s.id} violated confirm/status/action invariants" }
            defects.check(s.score.isFinite(), "$scope-score") { "suggestion ${s.id} score not finite: ${s.score}" }
        }
        for (s in result.suggestions) {
            defects.check(
                s.id !in inputIgnored && s.sourceId !in inputIgnored &&
                    s.id !in inputHandled && s.sourceId !in inputHandled,
                "$scope-input-suppressed-delivered",
            ) { "delivered ignored/handled suggestion id=${s.id} source=${s.sourceId}" }
            defects.check(
                s.id !in suppressedIds && s.sourceId !in suppressedIds,
                "$scope-marked-suppressed-delivered",
            ) { "delivered suppressed suggestion id=${s.id} source=${s.sourceId}" }
            for ((key, until) in snoozeExpectations) {
                if ((key == s.id || key == s.sourceId) && now < until) {
                    defects.add(
                        "$scope-snooze-violated",
                        "suggestion id=${s.id} source=${s.sourceId} resurfaced at now=$now before snoozeUntil=$until (key=$key)",
                    )
                }
            }
            val suggestedSlot = s.suggestedSlot
            if (suggestedSlot != null) {
                defects.check(suggestedSlot.startAt < suggestedSlot.endAt, "$scope-slot-order") {
                    "delivered suggestion ${s.id} has inverted suggestedSlot $suggestedSlot"
                }
            }
        }
    }

    @Test
    fun fuzzProactiveEngineStateMachine() {
        val rnd = Random(0x7A23_0006)
        val defects = Defects("ProactiveState")
        val baseNow = Instant.parse("2026-01-15T12:00:00Z").toEpochMilli()
        val config = ProactiveConfig()
        var engine = ProactiveFollowupEngine(config)
        val suppressedIds = linkedSetOf<String>()
        val snoozeExpectations = linkedMapOf<String, Long>()
        var lastResult: ProactiveFollowupResult? = null
        var clock = baseNow

        fun quietFor(zone: ZoneId, now: Long): QuietHours = when (rnd.nextInt(5)) {
            0 -> QuietHours.DISABLED
            1 -> QuietHours(22 * 60, 7 * 60)
            2 -> QuietHours(0, 1439)
            3 -> QuietHours(8 * 60, 18 * 60)
            else -> {
                val localMinute = Instant.ofEpochMilli(now).atZone(zone).toLocalTime().let { it.hour * 60 + it.minute }
                QuietHours(localMinute, (localMinute + 1 + rnd.nextInt(120)) % 1440)
            }
        }

        repeat(320) { round ->
            if (round % 25 == 0) {
                engine = ProactiveFollowupEngine(config)
                suppressedIds.clear()
                snoozeExpectations.clear()
                lastResult = null
            }
            val zone = VALID_ZONES[rnd.nextInt(VALID_ZONES.size)]
            // Advance clock by a small amount so snoozes can expire or remain active.
            clock += rnd.nextLong(-10 * MINUTE, 90 * MINUTE)
            val qh = quietFor(zone, clock)
            val signals = List(rnd.nextInt(0, 5)) { i -> rnd.normalSignal(clock, i) }
            val todos = List(rnd.nextInt(0, 5)) { i -> rnd.normalTodo(clock, i) }
            val gaps = List(rnd.nextInt(0, 5)) {
                val start = clock + rnd.nextLong(-2 * HOUR, 7 * DAY)
                val duration = rnd.nextLong(-HOUR, 5 * HOUR)
                CalendarGap(start, start + duration)
            }
            val ignored = linkedSetOf<String>()
            val handled = linkedSetOf<String>()
            lastResult?.let { lr ->
                (lr.suggestions + lr.buffered).take(2).forEach { s ->
                    when (rnd.nextInt(5)) {
                        0 -> ignored.add(s.id)
                        1 -> ignored.add(s.sourceId)
                        2 -> handled.add(s.id)
                        3 -> handled.add(s.sourceId)
                        else -> Unit
                    }
                }
            }
            // Occasionally inject arbitrary ids into ignored/handled sets.
            repeat(rnd.nextInt(0, 3)) {
                val id = when (rnd.nextInt(4)) {
                    0 -> "email:${rnd.weird(8)}"
                    1 -> "todo:${rnd.weird(8)}"
                    2 -> "a:b"
                    else -> rnd.weird(10)
                }
                if (rnd.nextBoolean()) ignored.add(id) else handled.add(id)
            }
            val input = ProactiveInput(
                now = clock,
                emailSignals = signals,
                calendarGaps = gaps,
                todos = todos,
                quietHours = qh,
                zone = zone,
                ignoredIds = ignored,
                handledIds = handled,
            )
            when (rnd.nextInt(10)) {
                in 0..5 -> {
                    // evaluate() purges snoozes that have expired at input.now.
                    snoozeExpectations.entries.removeAll { it.value <= input.now }
                    val res = runCatching { engine.evaluate(input) }
                    if (res.isFailure) {
                        defects.add("evaluate-throw", "round=$round threw ${res.exceptionOrNull()}")
                    } else {
                        val out = res.getOrThrow()
                        validateResult(
                            defects, "evaluate", out, clock, ignored, handled,
                            suppressedIds, snoozeExpectations, config.maxBufferedSuggestions,
                        )
                        lastResult = out
                    }
                }
                6 -> {
                    snoozeExpectations.entries.removeAll { it.value <= input.now }
                    val res = runCatching { engine.evaluate(input) }
                    if (res.isSuccess) {
                        val out = res.getOrThrow()
                        validateResult(
                            defects, "evaluate-before-suppress", out, clock, ignored, handled,
                            suppressedIds, snoozeExpectations, config.maxBufferedSuggestions,
                        )
                        val picked = (out.suggestions + out.buffered).firstOrNull()
                        val id = picked?.let {
                            if (rnd.nextBoolean()) it.id else it.sourceId
                        } ?: when (rnd.nextInt(3)) {
                            0 -> "email:${rnd.weird(8)}"
                            1 -> "a:b"
                            else -> rnd.weird(10)
                        }
                        if (id.isNotBlank()) {
                            if (rnd.nextBoolean()) engine.markIgnored(id) else engine.markHandled(id)
                            suppressedIds.add(id)
                            // Expected: suppress(id) only clears snoozes bound to that exact id or its email:/todo: keys.
                            val keysToRemove = snoozeExpectations.keys.filter {
                                it == id || it == "email:$id" || it == "todo:$id"
                            }
                            keysToRemove.forEach { snoozeExpectations.remove(it) }
                        }
                    }
                }
                7 -> {
                    snoozeExpectations.entries.removeAll { it.value <= input.now }
                    val res = runCatching { engine.evaluate(input) }
                    if (res.isSuccess) {
                        val out = res.getOrThrow()
                        validateResult(
                            defects, "evaluate-before-snooze", out, clock, ignored, handled,
                            suppressedIds, snoozeExpectations, config.maxBufferedSuggestions,
                        )
                        val picked = (out.suggestions + out.buffered).firstOrNull()
                        val id = picked?.let {
                            when (rnd.nextInt(3)) {
                                0 -> it.id
                                1 -> it.sourceId
                                else -> "a:b"
                            }
                        } ?: "a:b"
                        val until = when (rnd.nextInt(5)) {
                            0 -> 0L
                            1 -> -1L
                            2 -> Long.MAX_VALUE
                            3 -> clock - 1
                            else -> clock + rnd.nextLong(1L, 3 * DAY)
                        }
                        engine.snooze(id, until)
                        // snooze() ignores blank ids and non-positive deadlines; otherwise it overwrites
                        // the pending snooze (including replacing a future snooze with an already-past one).
                        if (id.isNotBlank() && until > 0L) {
                            if (until > clock) {
                                snoozeExpectations[id] = until
                            } else {
                                snoozeExpectations.remove(id)
                            }
                        }
                    }
                }
                else -> {
                    val drainNow = clock + rnd.nextLong(-2 * HOUR, 14 * HOUR)
                    val drainQh = quietFor(zone, drainNow)
                    // drainBuffered() also purges snoozes expired at the simulated drain time.
                    snoozeExpectations.entries.removeAll { it.value <= drainNow }
                    val res = runCatching { engine.drainBuffered(drainNow, zone, drainQh) }
                    if (res.isFailure) {
                        defects.add("drain-throw", "round=$round threw ${res.exceptionOrNull()}")
                    } else {
                        val out = res.getOrThrow()
                        validateResult(
                            defects, "drain", out, drainNow, emptySet(), emptySet(),
                            suppressedIds, snoozeExpectations, config.maxBufferedSuggestions,
                        )
                        lastResult = out
                    }
                }
            }
        }

        // Explicit colon-id snooze/suppress cross-talk check.
        val e2 = ProactiveFollowupEngine()
        val now2 = Instant.parse("2026-01-15T12:00:00Z").toEpochMilli()
        val deadline = now2 + 2 * HOUR
        val signal = EmailSummarySignal(
            id = "a:b", sender = "s", subject = "sub", summary = "sum",
            kind = EmailSignalKind.DEADLINE, receivedAt = now2, deadlineAt = deadline,
        )
        val future = now2 + 6 * HOUR
        e2.snooze("a:b", future)
        e2.markIgnored("b")
        val res = e2.evaluate(
            ProactiveInput(
                now = now2,
                emailSignals = listOf(signal),
                quietHours = QuietHours.DISABLED,
                zone = ZoneOffset.UTC,
            ),
        )
        if (res.suggestions.any { it.sourceId == "a:b" }) {
            defects.add(
                "colon-id-snooze-cleared",
                "snooze('a:b', until=$future) was cleared by markIgnored('b') via substringAfter(':'); suggestion resurfaced at now=$now2",
            )
        }

        defects.finish()
    }

    // -----------------------------------------------------------------------
    // 7. Proactive extreme arithmetic + QuietHours + ProactiveConfig fuzz
    // -----------------------------------------------------------------------

    @Test
    fun fuzzProactiveExtremeInputsQuietHoursAndConfig() {
        val rnd = Random(0x7A23_0007)
        val defects = Defects("ProactiveExtreme")

        // --- QuietHours validation + isQuiet reference + nextEnd contract ---
        repeat(400) { round ->
            val start = when (rnd.nextInt(5)) {
                0 -> listOf(-1, 0, 1, 1439, 1440, Int.MIN_VALUE, Int.MAX_VALUE)[rnd.nextInt(7)]
                else -> rnd.nextInt(-20, 1500)
            }
            val end = when (rnd.nextInt(5)) {
                0 -> listOf(-1, 0, 1, 1439, 1440, Int.MIN_VALUE, Int.MAX_VALUE)[rnd.nextInt(7)]
                else -> rnd.nextInt(-20, 1500)
            }
            val expectedValid = start in 0 until 1440 && end in 0 until 1440
            val qhRes = runCatching { QuietHours(start, end) }
            if (expectedValid) {
                defects.check(qhRes.isSuccess, "quiet-valid-rejected") {
                    "round=$round QuietHours($start,$end) rejected: ${qhRes.exceptionOrNull()}"
                }
            } else {
                defects.check(qhRes.exceptionOrNull() is IllegalArgumentException, "quiet-invalid-accepted") {
                    "round=$round invalid QuietHours($start,$end) not rejected: ${qhRes.exceptionOrNull()}"
                }
            }
            if (qhRes.isSuccess) {
                val qh = qhRes.getOrThrow()
                val zone = VALID_ZONES[rnd.nextInt(VALID_ZONES.size)]
                val at = if (rnd.nextInt(4) == 0) {
                    EXTREME_TIMES[rnd.nextInt(EXTREME_TIMES.size)]
                } else {
                    rnd.nextLong(-10_000_000_000_000L, 3_000_000_000_000L)
                }
                val quietRes = runCatching { qh.isQuiet(at, zone) }
                val endRes = runCatching { qh.nextEnd(at, zone) }
                if (quietRes.isFailure) {
                    defects.add("isQuiet-throw", "round=$round qh=($start,$end) at=$at zone=$zone err=${quietRes.exceptionOrNull()}")
                }
                if (endRes.isFailure) {
                    defects.add("nextEnd-throw", "round=$round qh=($start,$end) at=$at zone=$zone err=${endRes.exceptionOrNull()}")
                }
                if (quietRes.isSuccess && endRes.isSuccess) {
                    val quiet = quietRes.getOrThrow()
                    val next = endRes.getOrThrow()
                    defects.check(next >= at, "nextEnd-ordering") {
                        "round=$round nextEnd($at)=$next not at-or-after at for qh=($start,$end)"
                    }
                    if (start == end) {
                        defects.check(!quiet, "disabled-quiet") {
                            "round=$round QuietHours($start,$end) disabled but isQuiet($at)=true"
                        }
                    }
                    val localMinute = Instant.ofEpochMilli(at).atZone(zone).toLocalTime().let { it.hour * 60 + it.minute }
                    val expectedQuiet = if (start == end) false else if (start < end) {
                        localMinute >= start && localMinute < end
                    } else {
                        localMinute >= start || localMinute < end
                    }
                    defects.check(quiet == expectedQuiet, "isQuiet-reference") {
                        "round=$round qh=($start,$end) zone=$zone at=$at localMinute=$localMinute quiet=$quiet expected=$expectedQuiet"
                    }
                }
            }
        }

        val utc = ZoneOffset.UTC
        val qhCross = QuietHours(22 * 60, 7 * 60)
        val atStart = Instant.parse("2026-01-02T22:00:00Z").toEpochMilli()
        val atEnd = Instant.parse("2026-01-02T07:00:00Z").toEpochMilli()
        defects.check(qhCross.isQuiet(atStart, utc), "quiet-start-inclusive") {
            "start boundary 22:00 should be quiet (inclusive)"
        }
        defects.check(!qhCross.isQuiet(atEnd, utc), "quiet-end-exclusive") {
            "end boundary 07:00 should not be quiet (exclusive)"
        }
        val nextFromEnd = qhCross.nextEnd(atEnd, utc)
        if (nextFromEnd != atEnd) {
            defects.add(
                "nextEnd-exact-boundary-off-by-one-day",
                "QuietHours.nextEnd line 622 uses !isAfter: at exact end 07:00 (at=$atEnd) returns $nextFromEnd (+${(nextFromEnd - atEnd) / DAY}d) instead of at (contract says at or after)",
            )
        }
        // DST spring-forward end time does not exist; check behavior does not throw and is after at.
        val ny = ZoneId.of("America/New_York")
        val springQh = QuietHours(22 * 60, 2 * 60 + 30)
        val dstAt = Instant.parse("2024-03-10T06:00:00Z").toEpochMilli() // 01:00 EST, before spring-forward
        val dstEndRes = runCatching { springQh.nextEnd(dstAt, ny) }
        defects.check(dstEndRes.isSuccess, "dst-nextEnd-throw") {
            "nextEnd threw on DST spring-forward: ${dstEndRes.exceptionOrNull()}"
        }

        // --- ProactiveConfig validation ---
        val invalidConfigs: List<Pair<String, () -> ProactiveConfig>> = listOf(
            "maxSuggestions=0" to { ProactiveConfig(maxSuggestions = 0) },
            "maxSuggestions=4" to { ProactiveConfig(maxSuggestions = 4) },
            "maxSuggestions=MIN" to { ProactiveConfig(maxSuggestions = Int.MIN_VALUE) },
            "maxBuffered<max" to { ProactiveConfig(maxSuggestions = 3, maxBufferedSuggestions = 2) },
            "horizon=0" to { ProactiveConfig(horizonMillis = 0L) },
            "horizon=-1" to { ProactiveConfig(horizonMillis = -1L) },
            "horizon=MIN" to { ProactiveConfig(horizonMillis = Long.MIN_VALUE) },
            "urgent=0" to { ProactiveConfig(urgentWithinMillis = 0L) },
            "urgent=-1" to { ProactiveConfig(urgentWithinMillis = -1L) },
            "urgent>high" to { ProactiveConfig(urgentWithinMillis = 25 * HOUR, highWithinMillis = 24 * HOUR) },
            "high=0" to { ProactiveConfig(urgentWithinMillis = 1L, highWithinMillis = 0L) },
            "high=-5" to { ProactiveConfig(highWithinMillis = -5L) },
            "invitationMinutes=0" to { ProactiveConfig(invitationMinutes = 0) },
            "invitationMinutes=-1" to { ProactiveConfig(invitationMinutes = -1) },
            "deadlineWork=0" to { ProactiveConfig(deadlineWorkMinutes = 0) },
            "deadlineWork=-1" to { ProactiveConfig(deadlineWorkMinutes = -1) },
            "minimumGap=0" to { ProactiveConfig(minimumGapMinutes = 0) },
            "minimumGap=-1" to { ProactiveConfig(minimumGapMinutes = -1) },
            "replyWindow=0" to { ProactiveConfig(invitationReplyWindowMillis = 0L) },
            "replyWindow=-1" to { ProactiveConfig(invitationReplyWindowMillis = -1L) },
        )
        for ((name, factory) in invalidConfigs) {
            val res = runCatching { factory() }
            defects.check(res.exceptionOrNull() is IllegalArgumentException, "config-invalid-$name") {
                "invalid ProactiveConfig ($name) not rejected: ${res.exceptionOrNull()}"
            }
        }

        // --- Explicit overflow scenarios in ProactiveFollowupEngine ---
        val negNow = Long.MIN_VALUE
        val farDeadline = Long.MAX_VALUE
        val deadlineSignal = EmailSummarySignal(
            id = "far-deadline", sender = "s", subject = "sub", summary = "sum",
            kind = EmailSignalKind.DEADLINE, receivedAt = negNow, deadlineAt = farDeadline,
        )
        val farRes = ProactiveFollowupEngine().evaluate(
            ProactiveInput(
                now = negNow,
                emailSignals = listOf(deadlineSignal),
                quietHours = QuietHours.DISABLED,
                zone = utc,
            ),
        )
        val horizonBI = BigInteger.valueOf(ProactiveConfig().horizonMillis)
        for (s in farRes.suggestions) {
            val d = s.deadlineAt
            if (d != null) {
                val actualRemaining = BigInteger.valueOf(d).subtract(BigInteger.valueOf(negNow))
                if (actualRemaining > horizonBI) {
                    defects.add(
                        "horizon-overflow-deadline",
                        "deadline-now overflow: now=$negNow deadline=$d actualRemaining=$actualRemaining > horizon; suggestion urgency=${s.urgency} delivered",
                    )
                }
                val expectedUrgency = when {
                    actualRemaining <= BigInteger.valueOf(ProactiveConfig().urgentWithinMillis) -> "CRITICAL"
                    actualRemaining <= BigInteger.valueOf(ProactiveConfig().highWithinMillis) -> "HIGH"
                    else -> "NORMAL"
                }
                if (s.urgency.name != expectedUrgency) {
                    defects.add(
                        "urgency-overflow",
                        "urgencyFor overflow: actualRemaining=$actualRemaining expected=$expectedUrgency got=${s.urgency}",
                    )
                }
            }
        }

        // Overflow in findSlotInGaps => inverted slot, and quiet branch buffers already-expired suggestion.
        val nowQ = Instant.parse("2026-01-01T12:00:00Z").toEpochMilli()
        val gapStart = Long.MAX_VALUE - 400_000L
        val gapEnd = Long.MAX_VALUE
        val due = nowQ + HOUR
        val gapOverflowInput = ProactiveInput(
            now = nowQ,
            calendarGaps = listOf(CalendarGap(gapStart, gapEnd)),
            todos = listOf(FollowupTodo("t-overflow", "task", dueAt = due, estimatedMinutes = 30)),
            quietHours = QuietHours(0, 1439),
            zone = utc,
        )
        val qRes = ProactiveFollowupEngine().evaluate(gapOverflowInput)
        for (s in qRes.buffered + qRes.suggestions) {
            s.suggestedSlot?.let { slot ->
                if (slot.startAt >= slot.endAt) {
                    defects.add(
                        "slot-end-overflow",
                        "findSlotInGaps line 463 start+requiredMs overflow: now=$nowQ gap=($gapStart,$gapEnd) suggestedSlot=(${slot.startAt},${slot.endAt}) inverted",
                    )
                }
            }
            val validUntil = s.validUntil
            if (validUntil != null && validUntil <= nowQ) {
                defects.add(
                    "quiet-buffer-expired-fresh",
                    "evaluate quiet branch buffered already-expired suggestion validUntil=$validUntil <= now=$nowQ (expiry only filtered in non-quiet path)",
                )
            }
        }
        // Non-quiet path should drop the same invalid/expired candidate (assert it does not deliver inverted slot).
        val nonQuietInput = gapOverflowInput.copy(quietHours = QuietHours.DISABLED)
        val nqRes = runCatching { ProactiveFollowupEngine().evaluate(nonQuietInput) }
        if (nqRes.isFailure) {
            defects.add("nonquiet-overflow-throw", "evaluate non-quiet threw ${nqRes.exceptionOrNull()}")
        } else {
            for (s in nqRes.getOrThrow().suggestions) {
                s.suggestedSlot?.let { slot ->
                    defects.check(slot.startAt < slot.endAt, "nonquiet-slot-overflow") {
                        "non-quiet delivered inverted slot (${slot.startAt},${slot.endAt})"
                    }
                }
            }
        }

        // --- Randomized extreme input fuzz ---
        fun extremeTime(r: Random): Long = when (r.nextInt(4)) {
            0 -> EXTREME_TIMES[r.nextInt(EXTREME_TIMES.size)]
            1 -> listOf(Long.MIN_VALUE, Long.MAX_VALUE)[r.nextInt(2)] - r.nextLong(0L, 5_000_000L)
            2 -> listOf(Long.MIN_VALUE, Long.MAX_VALUE)[r.nextInt(2)] + r.nextLong(0L, 5_000_000L)
            else -> r.nextLong(-10_000_000_000_000_000L, 10_000_000_000_000_000L)
        }

        repeat(300) { round ->
            val now = extremeTime(rnd)
            val zone = listOf(ZoneOffset.UTC, ZoneId.of("America/New_York"), ZoneId.of("Asia/Shanghai"))[rnd.nextInt(3)]
            val qh = if (rnd.nextBoolean()) QuietHours.DISABLED else QuietHours(22 * 60, 7 * 60)
            val signals = List(rnd.nextInt(0, 3)) { i ->
                val kind = EmailSignalKind.entries[rnd.nextInt(3)]
                EmailSummarySignal(
                    id = if (rnd.nextInt(4) == 0) "a:b" else "e$i",
                    sender = "s$i",
                    subject = if (rnd.nextInt(4) == 0) "" else "sub",
                    summary = "sum",
                    kind = kind,
                    receivedAt = extremeTime(rnd),
                    deadlineAt = if (rnd.nextInt(3) == 0) null else extremeTime(rnd),
                    proposedStartAt = if (kind == EmailSignalKind.INVITATION && rnd.nextInt(3) != 0) extremeTime(rnd) else null,
                    proposedEndAt = if (kind == EmailSignalKind.INVITATION && rnd.nextInt(3) == 0) extremeTime(rnd) else null,
                    needsReply = rnd.nextBoolean(),
                    replied = rnd.nextInt(5) == 0,
                    handled = rnd.nextInt(6) == 0,
                )
            }
            val todos = List(rnd.nextInt(0, 3)) { i ->
                FollowupTodo(
                    id = "t$i",
                    title = if (rnd.nextInt(4) == 0) "" else "task",
                    dueAt = extremeTime(rnd),
                    estimatedMinutes = listOf(-10, 0, 1, 30, 100_000, Int.MAX_VALUE)[rnd.nextInt(6)],
                    done = rnd.nextInt(6) == 0,
                    handled = rnd.nextInt(6) == 0,
                    linkedEmailId = if (rnd.nextBoolean()) "e0" else null,
                )
            }
            val gaps = List(rnd.nextInt(0, 3)) {
                CalendarGap(extremeTime(rnd), extremeTime(rnd))
            }
            val input = ProactiveInput(
                now = now,
                emailSignals = signals,
                calendarGaps = gaps,
                todos = todos,
                quietHours = qh,
                zone = zone,
            )
            val res = runCatching { ProactiveFollowupEngine().evaluate(input) }
            if (res.isFailure) {
                defects.add("extreme-evaluate-throw", "round=$round threw ${res.exceptionOrNull()}")
            } else {
                val out = res.getOrThrow()
                defects.check(out.suggestions.size <= 3, "extreme-max-suggestions") {
                    "round=$round suggestions=${out.suggestions.size} > 3"
                }
                if (out.quietHoursActive) {
                    defects.check(out.suggestions.isEmpty(), "extreme-quiet-nonempty") {
                        "round=$round quietHoursActive but suggestions non-empty"
                    }
                }
                val seen = mutableSetOf<String>()
                for (s in out.suggestions + out.buffered) {
                    defects.check(seen.add(s.id), "extreme-duplicate-id") {
                        "round=$round duplicate suggestion id=${s.id}"
                    }
                    defects.check(
                        s.requiresUserConfirm && s.status == SuggestionStatus.PENDING_USER_CONFIRM &&
                            s.availableActions.isNotEmpty() && s.action in s.availableActions,
                        "extreme-suggestion-invariants",
                    ) { "round=$round suggestion ${s.id} violated invariants" }
                    defects.check(s.score.isFinite(), "extreme-score") {
                        "round=$round suggestion ${s.id} non-finite score=${s.score}"
                    }
                    s.suggestedSlot?.let { slot ->
                        if (slot.startAt >= slot.endAt) {
                            defects.add(
                                "extreme-slot-inverted",
                                "round=$round now=$now gapStartMax=${Long.MAX_VALUE - 400_000L} slot=(${slot.startAt},${slot.endAt}) inverted",
                            )
                        }
                        if (slot.startAt < slot.endAt) {
                            defects.check(slot.startAt >= now, "extreme-slot-past") {
                                "round=$round now=$now slot.startAt=${slot.startAt} < now"
                            }
                        }
                    }
                    s.matchedGap?.let { gap ->
                        defects.check(gap.startAt < gap.endAt, "extreme-gap-inverted") {
                            "round=$round matchedGap=${gap} inverted"
                        }
                    }
                    val deadlineAt = s.deadlineAt
                    if (deadlineAt != null) {
                        val rem = BigInteger.valueOf(deadlineAt).subtract(BigInteger.valueOf(now))
                        if (rem > horizonBI) {
                            defects.add(
                                "extreme-horizon-bypass",
                                "round=$round now=$now deadline=$deadlineAt actualRemaining=$rem > horizon=${ProactiveConfig().horizonMillis}",
                            )
                        }
                        if (rem <= BigInteger.ZERO) {
                            defects.add(
                                "extreme-expired-deadline-delivered",
                                "round=$round now=$now deadline=$deadlineAt actualRemaining=$rem <= 0",
                            )
                        }
                        val cfg = ProactiveConfig()
                        val expectedUrgency = when {
                            rem <= BigInteger.valueOf(cfg.urgentWithinMillis) -> "CRITICAL"
                            rem <= BigInteger.valueOf(cfg.highWithinMillis) -> "HIGH"
                            else -> "NORMAL"
                        }
                        if (s.urgency.name != expectedUrgency) {
                            defects.add(
                                "extreme-urgency-mismatch",
                                "round=$round now=$now deadline=$deadlineAt rem=$rem expected=$expectedUrgency got=${s.urgency}",
                            )
                        }
                    }
                    val validUntil = s.validUntil
                    if (out.quietHoursActive && validUntil != null && validUntil <= now) {
                        defects.add(
                            "extreme-quiet-buffered-expired",
                            "round=$round quiet buffered expired suggestion validUntil=$validUntil <= now=$now",
                        )
                    }
                    if (!out.quietHoursActive && out.suggestions.any { it.id == s.id }) {
                        if (validUntil != null && validUntil <= now) {
                            defects.add(
                                "extreme-delivered-expired",
                                "round=$round delivered expired suggestion validUntil=$validUntil <= now=$now",
                            )
                        }
                    }
                }
            }
        }

        defects.finish()
    }
}
