// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.digest.InfoItem
import io.sunaro.app.core.digest.InfoSourceKind
import io.sunaro.app.core.hub.Cue
import io.sunaro.app.core.hub.DraftParser
import io.sunaro.app.core.hub.Entry
import io.sunaro.app.core.hub.FollowLogic
import io.sunaro.app.core.hub.Hint
import io.sunaro.app.core.hub.HubConfig
import io.sunaro.app.core.hub.LocalSignals
import io.sunaro.app.core.hub.NoticePrivacy
import io.sunaro.app.core.hub.Scene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import kotlin.random.Random

/**
 * Cycle 1 / C2Early_T26_CoreHub_2_ReDoS_
 *
 * 对抗重点：
 *  - 正则回溯 / 超线性重复串处理（ReDoS 倾向）
 *  - 超长重复串
 *  - Unicode 代理对与孤立代理码元（Cs）
 *  - RTL / bidi / Cf 双向控制符
 *  - NUL、C0/C1 控制字节边界
 *
 * 只调用纯 JVM 可运行的 internal/public API。
 * 种子固定为 Random(0x01D00 + idx)。
 */
class Fuzz_C2Early_T26_CoreHub_2_ReDoS__Test {

    private companion object {
        const val BASE_SEED = 0x01D00
        val UTC: ZoneId = ZoneId.of("UTC")
        val FIXED_NOW: Long = Instant.parse("2026-12-16T12:00:00Z").toEpochMilli()

        val CONTROL_POOL = listOf(
            "\u0000", "\u0001", "\u0007", "\u0008", "\u000B", "\u000C",
            "\u000E", "\u001B", "\u001F", "\u007F", "\u0085", "\u009F",
            "\u00AD", "\u061C", "\u200B", "\u200C", "\u200D", "\u200E",
            "\u200F", "\u202A", "\u202B", "\u202C", "\u202D", "\u202E",
            "\u2060", "\u2066", "\u2067", "\u2068", "\u2069", "\uFEFF"
        )

        val REPEAT_UNITS = listOf(
            "《", "【", "(", "（", "a", "1", "a1", "请", "已取消", "验证码",
            "明天", ":", "：", "/", "-", ".", ",", "，", "\u0000", "\u202E",
            "😀", "《a》", "ab\uD83D", "\uDE00cd", "1条新消息", "12月"
        )
    }

    private fun record(failures: MutableList<String>, message: String, cap: Int = 16) {
        if (failures.size < cap) failures += message
    }

    private fun ms(nanos: Long): Double = nanos / 1_000_000.0

    private inline fun <T> timed(block: () -> T): Pair<Result<T>, Double> {
        val start = System.nanoTime()
        val result = runCatching(block)
        return result to ms(System.nanoTime() - start)
    }

    private fun hasOrphanSurrogate(value: String): Boolean {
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

    private fun randomToken(
        rand: Random,
        minLen: Int,
        maxLen: Int,
        alphabet: String = "ABCXYZabcxyz0123456789_-"
    ): String {
        val len = rand.nextInt(minLen, maxLen + 1)
        return buildString(len) {
            repeat(len) { append(alphabet[rand.nextInt(alphabet.length)]) }
        }
    }

    private fun repeatedFromSeed(rand: Random, targetLen: Int): String {
        val unit = REPEAT_UNITS[rand.nextInt(REPEAT_UNITS.size)]
        val sb = StringBuilder()
        while (sb.length < targetLen + unit.length) sb.append(unit)
        // 故意按 UTF-16 长度截断，可能切开代理对。
        return sb.substring(0, targetLen)
    }

    private fun sprinkleControls(rand: Random, text: String): String {
        val sb = StringBuilder()
        sb.append(CONTROL_POOL[rand.nextInt(CONTROL_POOL.size)])
        for (ch in text) {
            if (rand.nextInt(3) == 0) sb.append(CONTROL_POOL[rand.nextInt(CONTROL_POOL.size)])
            sb.append(ch)
            if (rand.nextInt(5) == 0) sb.append(CONTROL_POOL[rand.nextInt(CONTROL_POOL.size)])
        }
        return sb.toString()
    }

    private fun notice(
        id: String,
        title: String,
        body: String,
        pkg: String = "org.example",
        label: String = "Example",
        ts: Long = FIXED_NOW
    ) = InfoItem(id, InfoSourceKind.NOTIFICATION, pkg, label, title, body, ts)

    // ---------------------------------------------------------------------
    // 1. ReDoS / 超长重复串：所有正则入口限时且不得抛出异常
    // ---------------------------------------------------------------------

    @Test
    fun fuzzRedos_longRepeatedStrings_boundedTimeAndNoThrow() {
        val rand = Random(BASE_SEED + 1)
        val failures = mutableListOf<String>()
        val categories = listOf(null, "missed_call", "event", "reminder", "alarm", "message")
        val lengthChoices = listOf(
            0, 1, 2, 3, 7, 15, 21, 22, 31, 32, 64, 100, 159, 160, 219, 220, 512, 2048, 4096
        )

        repeat(420) { iter ->
            val len = lengthChoices[rand.nextInt(lengthChoices.size)]
            val repeated = repeatedFromSeed(rand, len)
            val title = repeated.take(160)
            val body = repeated.take(4096)
            val item = notice("notif:redos$iter:$iter", title, body)

            val calls = listOf<Pair<String, () -> Any?>>(
                "DraftParser.parse" to {
                    DraftParser.parse(item.copy(body = body.take(219)), FIXED_NOW, UTC)
                },
                "DraftParser.fromMailbox" to {
                    DraftParser.fromMailbox(title, body.take(219), FIXED_NOW, UTC)
                },
                "FollowLogic.reference" to { FollowLogic.reference(item) },
                "LocalSignals.analyze" to {
                    LocalSignals.analyze(item, categories[rand.nextInt(categories.size)])
                },
                "NoticePrivacy.safe" to { NoticePrivacy.safe("通知", body) },
                "FollowLogic.advance" to {
                    FollowLogic.advance(item, null, Cue(Hint.TASK, 4), FIXED_NOW)
                }
            )

            for ((name, call) in calls) {
                val (result, elapsed) = timed(call)
                if (result.isFailure) {
                    record(
                        failures,
                        "$name threw ${result.exceptionOrNull()} iter=$iter len=$len " +
                            "sample='${repeated.take(60).replace("\u0000", "\\0")}'"
                    )
                } else {
                    if (elapsed > 1500.0) {
                        record(
                            failures,
                            "$name slow iter=$iter len=$len cost=${"%.1f".format(elapsed)}ms"
                        )
                    }
                    val value = result.getOrNull()
                    if (value is Cue && value.score !in 0..10) {
                        record(failures, "LocalSignals score out of range iter=$iter score=${value.score}")
                    }
                }
            }
        }

        val pathological = listOf(
            "1".repeat(218) + "月",
            "1".repeat(120) + "月" + "1".repeat(90) + "日",
            "《" + "a".repeat(5000),
            "《".repeat(5000),
            "【".repeat(5000),
            "请" + "a".repeat(5000),
            "1,".repeat(2000),
            "1".repeat(180) + "，".repeat(180) + "2",
            "a".repeat(4095) + "!",
            ("a".repeat(21) + "!").repeat(180).take(4096),
            "《a》".repeat(1000),
            "\u202E\u0000".repeat(2000),
            "pass".repeat(1000),
            "key-proj-" + "a".repeat(4090)
        )
        pathological.forEachIndexed { index, sample ->
            val bounded = sample.take(4096)
            val item = notice("notif:path$index:$index", bounded.take(160), bounded)
            val (result, elapsed) = timed {
                DraftParser.fromMailbox("评审", bounded.take(219), FIXED_NOW, UTC)
                DraftParser.parse(item.copy(body = bounded.take(219)), FIXED_NOW, UTC)
                LocalSignals.analyze(item, null)
                NoticePrivacy.safe("通知", bounded)
                FollowLogic.reference(item)
                FollowLogic.advance(item, null, Cue(Hint.TASK, 4), FIXED_NOW)
            }
            if (result.isFailure) {
                record(failures, "pathological #$index threw ${result.exceptionOrNull()}")
            } else if (elapsed > 2500.0) {
                record(
                    failures,
                    "pathological #$index too slow: ${"%.1f".format(elapsed)}ms len=${bounded.length}"
                )
            }
        }

        // FollowLogic.reference 的 anchor 正则接收未截断 body。
        val hugeAnchorBody = "《".repeat(50_000)
        val hugeItem = notice("notif:huge:1", "《标题》", hugeAnchorBody)
        val (anchorResult, anchorElapsed) = timed { FollowLogic.reference(hugeItem) }
        if (anchorResult.isFailure) {
            record(failures, "huge anchor reference threw ${anchorResult.exceptionOrNull()}")
        } else {
            assertEquals(43, anchorResult.getOrThrow().length)
            if (anchorElapsed > 3000.0) {
                record(
                    failures,
                    "FollowLogic.reference huge anchor too slow: ${"%.1f".format(anchorElapsed)}ms"
                )
            }
        }

        assertTrue(
            "ReDoS/long-repeat fuzz failures:\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 2. 孤立代理码元（Cs）：NoticePrivacy 关键词绕过 + DraftParser 取消词绕过
    // ---------------------------------------------------------------------

    @Test
    fun fuzzOrphanSurrogates_privacyAndDraftCancellationBypass() {
        val rand = Random(BASE_SEED + 2)
        val failures = mutableListOf<String>()
        val sensitive = listOf(
            "验证码", "动态密码", "安全码", "密码", "口令", "密钥", "银行卡",
            "otp", "passcode", "password", "token", "secret", "bearer", "api-key",
            "credit card", "cvv", "2fa", "demo-token-123456", "私钥", "登录码",
            "校验码", "PIN码"
        )
        val cancellation = listOf(
            "取消", "延期", "推迟", "作废", "无需", "不用", "撤销", "忽略",
            "改期", "改到", "改为", "延后", "提前", "顺延", "截止"
        )

        repeat(400) { iter ->
            val keyword = sensitive[rand.nextInt(sensitive.size)]
            val idx = rand.nextInt(keyword.length)
            val surrogate = (0xD800 + rand.nextInt(0x800)).toChar()
            val obfuscated = keyword.substring(0, idx) + surrogate + keyword.substring(idx)

            val safeRes = runCatching { NoticePrivacy.safe("通知", obfuscated) }
            if (safeRes.isFailure) {
                record(failures, "NoticePrivacy surrogate threw ${safeRes.exceptionOrNull()} iter=$iter")
            } else if (safeRes.getOrThrow()) {
                record(
                    failures,
                    "REPRO HubInbox.kt:134-147 orphan surrogate bypassed keyword '$keyword' " +
                        "iter=$iter surrogate=U+${surrogate.code.toString(16)}"
                )
            }

            val word = cancellation[rand.nextInt(cancellation.size)]
            val cut = rand.nextInt(word.length)
            val badWord = word.substring(0, cut) + surrogate + word.substring(cut)
            val body = "$badWord 明天 18:30 开会"
            val item = notice("notif:surDraft$iter:0", "评审", body)
            val parseRes = runCatching { DraftParser.parse(item, FIXED_NOW, UTC) }
            if (parseRes.isFailure) {
                record(failures, "DraftParser surrogate threw ${parseRes.exceptionOrNull()} iter=$iter")
            } else if (parseRes.getOrThrow() != null) {
                record(
                    failures,
                    "REPRO HubDetails.kt:23/31-33 orphan surrogate hid cancellation '$word' " +
                        "iter=$iter surrogate=U+${surrogate.code.toString(16)} draft=${parseRes.getOrThrow()?.start}"
                )
            }

            if (iter % 2 == 0) {
                val mailRes = runCatching {
                    DraftParser.fromMailbox(
                        "评审" + surrogate,
                        "$badWord 会议 2026年12月24日 11:00",
                        FIXED_NOW, UTC
                    )
                }
                if (mailRes.isFailure) {
                    record(failures, "fromMailbox surrogate threw ${mailRes.exceptionOrNull()} iter=$iter")
                } else if (mailRes.getOrThrow() != null) {
                    record(
                        failures,
                        "REPRO HubDetails.kt:44-45 orphan surrogate in title/body accepted by fromMailbox iter=$iter"
                    )
                }
            }

            // 对照组：Cf/Cc 控制符必须被拒绝（当前实现应通过）。
            val control = CONTROL_POOL[rand.nextInt(CONTROL_POOL.size)]
            val controlBody = word.substring(0, cut) + control + word.substring(cut) +
                " 明天 18:30 开会"
            val controlRes = runCatching {
                DraftParser.parse(notice("notif:ctrlDraft$iter:1", "评审", controlBody), FIXED_NOW, UTC)
            }
            if (controlRes.isFailure) {
                record(failures, "DraftParser control threw ${controlRes.exceptionOrNull()} iter=$iter")
            } else if (controlRes.getOrThrow() != null) {
                record(
                    failures,
                    "REPRO HubDetails.kt:31 control U+${control[0].code.toString(16)} hid cancellation iter=$iter"
                )
            }
        }

        // 显式最小复现。
        if (NoticePrivacy.safe("通知", "密\uD83D码")) {
            failures += "EXPLICIT HubInbox.kt:143-147 NoticePrivacy.safe(\"通知\", \"密\\uD83D码\") returned true"
        }
        val explicitItem = notice("notif:explicitSurDraft:1", "评审", "取\uD83D消 明天 18:30 开会")
        if (DraftParser.parse(explicitItem, FIXED_NOW, UTC) != null) {
            failures += "EXPLICIT HubDetails.kt:23/31-33 DraftParser accepted \"取\\uD83D消 明天 18:30 开会\""
        }

        assertTrue(
            "Orphan surrogate boundary failures:\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 3. FollowLogic.reference 的 NUL/UTF-8 编码碰撞 + Card.source 代理对截断
    // ---------------------------------------------------------------------

    @Test
    fun fuzzFollowReference_nulAndSurrogateCollisions_andCardSourceTruncation() {
        val rand = Random(BASE_SEED + 3)
        val failures = mutableListOf<String>()
        val cardConfig = HubConfig(grants = setOf(Scene.INBOX, Scene.PRIORITY), since = 1)
        val emojis = listOf("😀", "🚀", "🧪", "𝄞", "𠀀", "𐐷")

        repeat(400) { iter ->
            when (iter % 5) {
                0 -> {
                    // NUL 分隔符碰撞：Title 内 NUL vs anchor topic 内 NUL。
                    val p = randomToken(rand, 1, 6)
                    val q = randomToken(rand, 1, 8)
                    val r = randomToken(rand, 3, 8)
                    val a = notice("notif:nul$iter:a", "$p\u0000$q", "《$r》")
                    val b = notice("notif:nul$iter:b", p, "《$q\u0000$r》")
                    val ra = FollowLogic.reference(a)
                    val rb = FollowLogic.reference(b)
                    if (ra == rb) {
                        record(
                            failures,
                            "REPRO HubFollow.kt:36 NUL delimiter collision iter=$iter p='$p' q='$q' " +
                                "r='$r' reference=$ra (HubInbox.kt:194-196 may evict unrelated row)"
                        )
                    }
                }
                1 -> {
                    // 孤立代理 UTF-8 有损编码为 '?' 导致 reference 碰撞。
                    val prefix = randomToken(rand, 0, 5, "abcXYZ")
                    val surrogate = (0xD800 + rand.nextInt(0x800)).toChar()
                    val a = notice("notif:sur$iter:a", prefix + surrogate, "普通内容")
                    val b = notice("notif:sur$iter:b", prefix + "?", "普通内容")
                    val ra = FollowLogic.reference(a)
                    val rb = FollowLogic.reference(b)
                    if (ra == rb) {
                        record(
                            failures,
                            "REPRO HubFollow.kt:36 surrogate UTF-8 '?' collision iter=$iter " +
                                "prefix='$prefix' surrogate=U+${surrogate.code.toString(16)} reference=$ra"
                        )
                    }
                }
                2 -> {
                    // 对照组：足够不同的 ASCII 标题不应碰撞。
                    val p = randomToken(rand, 4, 10)
                    val q = p + randomToken(rand, 1, 4)
                    val a = notice("notif:sanity$iter:a", p, "普通内容")
                    val b = notice("notif:sanity$iter:b", q, "普通内容")
                    if (FollowLogic.reference(a) == FollowLogic.reference(b)) {
                        record(failures, "distinct ASCII titles collided unexpectedly iter=$iter")
                    }
                }
                3 -> {
                    // Card.source = sourceLabel.take(36) 可能切开代理对。
                    val offset = rand.nextInt(32, 38)
                    val emoji = emojis[rand.nextInt(emojis.size)]
                    val sourceLabel = "L".repeat(offset) + emoji +
                        if (rand.nextBoolean()) "Z" else ""
                    val item = notice(
                        "notif:card$iter:c", "测试", "内容", label = sourceLabel
                    )
                    val cardRes = runCatching {
                        Entry(iter.toLong() + 1L, item, null, false, null).card(cardConfig, emptyMap())
                    }
                    if (cardRes.isFailure) {
                        record(failures, "Entry.card surrogate threw ${cardRes.exceptionOrNull()} iter=$iter")
                    } else {
                        val source = cardRes.getOrThrow().source
                        if (source.length > 36 || hasOrphanSurrogate(source)) {
                            record(
                                failures,
                                "REPRO HubInbox.kt:82 Card.source orphan surrogate iter=$iter " +
                                    "offset=$offset len=${source.length} last=U+${source.last().code.toString(16)}"
                            )
                        }
                    }
                }
                else -> {
                    // 对照组：DraftParser 80 截断已正确避开代理对分裂。
                    val offset = rand.nextInt(76, 82)
                    val title = "好".repeat(offset) + emojis[rand.nextInt(emojis.size)] + "会"
                    val item = notice("notif:draftSur$iter:d", title, "明天 18:30 开会")
                    val draftRes = runCatching { DraftParser.parse(item, FIXED_NOW, UTC) }
                    if (draftRes.isFailure) {
                        record(failures, "DraftParser surrogate threw ${draftRes.exceptionOrNull()} iter=$iter")
                    } else {
                        val draft = draftRes.getOrNull()
                        if (draft == null) {
                            record(failures, "DraftParser unexpectedly null iter=$iter offset=$offset")
                        } else if (draft.title.length > 80 || hasOrphanSurrogate(draft.title)) {
                            record(
                                failures,
                                "REPRO HubDetails.kt:80-84 DraftParser orphan surrogate iter=$iter " +
                                    "offset=$offset len=${draft.title.length}"
                            )
                        }
                    }
                }
            }
        }

        // 显式复现两处 reference 碰撞与 Card.source 截断。
        val nulA = notice("notif:explicitNul:a", "A\u0000BC", "《DEF》")
        val nulB = notice("notif:explicitNul:b", "A", "《BC\u0000DEF》")
        val refA = FollowLogic.reference(nulA)
        val refB = FollowLogic.reference(nulB)
        if (refA == refB) {
            failures += "EXPLICIT HubFollow.kt:36 NUL collision reference=$refA"
        }
        val surA = notice("notif:explicitSur:a", "\uD83D", "普通内容")
        val surB = notice("notif:explicitSur:b", "?", "普通内容")
        val refSurA = FollowLogic.reference(surA)
        val refSurB = FollowLogic.reference(surB)
        if (refSurA == refSurB) {
            failures += "EXPLICIT HubFollow.kt:36 surrogate '?' collision reference=$refSurA"
        }
        val explicitItem = notice(
            "notif:explicitCard:c", "测试", "内容", label = "A".repeat(35) + "😀"
        )
        val source = Entry(1L, explicitItem, null, false, null).card(cardConfig, emptyMap()).source
        if (hasOrphanSurrogate(source)) {
            failures += "EXPLICIT HubInbox.kt:82 Card.source orphan surrogate len=${source.length}"
        }

        assertTrue(
            "Follow reference / Card.source boundary failures:\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 4. RTL/bidi、NUL/C0/C1/Cf 控制符混淆：隐私与草稿解析必须拒绝
    // ---------------------------------------------------------------------

    @Test
    fun fuzzRtlNulControls_privacyDraftAndLocalSignals() {
        val rand = Random(BASE_SEED + 4)
        val failures = mutableListOf<String>()
        val sensitive = listOf(
            "验证码", "动态密码", "安全码", "密码", "口令", "密钥", "银行卡",
            "otp", "passcode", "password", "token", "secret", "bearer", "api-key",
            "credit card", "cvv", "2fa", "demo-token-123456", "私钥", "登录码"
        )
        val categories = listOf(null, "missed_call", "event", "reminder", "alarm", "message")

        repeat(450) { iter ->
            val keyword = sensitive[rand.nextInt(sensitive.size)]
            val obfuscated = sprinkleControls(rand, keyword)
            val safeRes = runCatching { NoticePrivacy.safe("通知", obfuscated) }
            if (safeRes.isFailure) {
                record(failures, "NoticePrivacy control threw ${safeRes.exceptionOrNull()} iter=$iter")
            } else if (safeRes.getOrThrow()) {
                record(
                    failures,
                    "REPRO HubInbox.kt:134-147 control-obfuscated keyword '$keyword' accepted iter=$iter " +
                        "input='${obfuscated.take(80).replace("\u0000", "\\0")}'"
                )
            }

            when (iter % 3) {
                0 -> {
                    val badTitle = sprinkleControls(rand, "评审")
                    val item = notice("notif:ctrlTitle$iter:0", badTitle, "明天 18:30 开会")
                    val parseRes = runCatching { DraftParser.parse(item, FIXED_NOW, UTC) }
                    val mailRes = runCatching {
                        DraftParser.fromMailbox(badTitle, "会议 2026年12月24日 11:00", FIXED_NOW, UTC)
                    }
                    if (parseRes.isFailure || mailRes.isFailure) {
                        record(
                            failures,
                            "DraftParser control title threw ${parseRes.exceptionOrNull() ?: mailRes.exceptionOrNull()} iter=$iter"
                        )
                    } else if (parseRes.getOrNull() != null || mailRes.getOrNull() != null) {
                        record(
                            failures,
                            "REPRO HubDetails.kt:31/44 control in title accepted iter=$iter " +
                                "title='${badTitle.take(80).replace("\u0000", "\\0")}'"
                        )
                    }
                }
                1 -> {
                    val badBody = sprinkleControls(rand, "明天 18:30 开会")
                    val item = notice("notif:ctrlBody$iter:1", "评审", badBody)
                    val parseRes = runCatching { DraftParser.parse(item, FIXED_NOW, UTC) }
                    val mailRes = runCatching {
                        DraftParser.fromMailbox(
                            "评审", sprinkleControls(rand, "会议 2026年12月24日 11:00"), FIXED_NOW, UTC
                        )
                    }
                    if (parseRes.isFailure || mailRes.isFailure) {
                        record(
                            failures,
                            "DraftParser control body threw ${parseRes.exceptionOrNull() ?: mailRes.exceptionOrNull()} iter=$iter"
                        )
                    } else if (parseRes.getOrNull() != null || mailRes.getOrNull() != null) {
                        record(
                            failures,
                            "REPRO HubDetails.kt:31/45 control in body accepted iter=$iter " +
                                "body='${badBody.take(80).replace("\u0000", "\\0")}'"
                        )
                    }
                }
                else -> {
                    val title = sprinkleControls(rand, randomToken(rand, 1, 20))
                    val body = sprinkleControls(rand, "明天 18:30 开会 请回复确认")
                    val item = notice("notif:ctrlSignal$iter:2", title, body)
                    val cat = categories[rand.nextInt(categories.size)]
                    val r1 = runCatching { LocalSignals.analyze(item, cat) }
                    val r2 = runCatching { LocalSignals.analyze(item, cat) }
                    if (r1.isFailure || r2.isFailure) {
                        record(
                            failures,
                            "LocalSignals control threw ${r1.exceptionOrNull() ?: r2.exceptionOrNull()} iter=$iter"
                        )
                    } else {
                        val cue = r1.getOrThrow()
                        if (cue != r2.getOrThrow()) {
                            record(failures, "LocalSignals control not deterministic iter=$iter")
                        }
                        if (cue.score !in 0..10) {
                            record(failures, "LocalSignals score out of range iter=$iter score=${cue.score}")
                        }
                        if (cue.hint == Hint.CANCELLED && cue.score != 0) {
                            record(failures, "LocalSignals cancelled score=${cue.score} iter=$iter")
                        }
                    }
                }
            }
        }

        // 长控制符重复串。
        val longControls = CONTROL_POOL.joinToString("").repeat(80).take(4096)
        val longSafeRes = runCatching { NoticePrivacy.safe("通知", longControls) }
        if (longSafeRes.isFailure) {
            record(failures, "long control NoticePrivacy threw ${longSafeRes.exceptionOrNull()}")
        } else if (longSafeRes.getOrThrow()) {
            record(failures, "long control body accepted by NoticePrivacy")
        }
        val draftLong = runCatching {
            DraftParser.fromMailbox("评审", longControls.take(219), FIXED_NOW, UTC)
        }
        if (draftLong.isFailure) {
            record(failures, "long control fromMailbox threw ${draftLong.exceptionOrNull()}")
        } else if (draftLong.getOrThrow() != null) {
            record(failures, "REPRO HubDetails.kt:44-45 long control body accepted by fromMailbox")
        }

        assertTrue(
            "RTL/NUL/control fuzz failures:\n" + failures.joinToString("\n"),
            failures.isEmpty()
        )
    }

    // ---------------------------------------------------------------------
    // 5. 重复通知后缀导致 displayTitle 二次方处理（ReDoS 倾向 CPU 消耗）
    // ---------------------------------------------------------------------

    @Test
    fun fuzzRepeatedNotificationSuffix_displayTitleSuperLinearCost() {
        val rand = Random(BASE_SEED + 5)
        val failures = mutableListOf<String>()
        val suffixUnits = listOf(
            "（1条新消息）",
            "(2条新消息)",
            "（9+条以上新消息）",
            " (12条新消息) ",
            "(０条新消息)",
            "（1条新消息）\u0000",
            "\u202E（3条新消息）",
            "（42条以上新消息）"
        )

        repeat(320) { iter ->
            val unit = suffixUnits[rand.nextInt(suffixUnits.size)]
            val count = rand.nextInt(1, 31)
            val prefix = if (rand.nextBoolean()) randomToken(rand, 0, 8, "abcXYZ") else ""
            val suffix = if (rand.nextInt(4) == 0) randomToken(rand, 0, 4, "abcXYZ") else ""
            val title = prefix + unit.repeat(count) + suffix
            val item = notice("notif:suffix$iter:$iter", title, "普通内容")
            val r1 = runCatching { FollowLogic.reference(item) }
            val r2 = runCatching { FollowLogic.reference(item) }
            if (r1.isFailure || r2.isFailure) {
                record(
                    failures,
                    "repeated suffix reference threw ${r1.exceptionOrNull() ?: r2.exceptionOrNull()} iter=$iter"
                )
            } else {
                val ref = r1.getOrThrow()
                if (ref != r2.getOrThrow()) {
                    record(failures, "repeated suffix reference not deterministic iter=$iter")
                }
                if (ref.length != 43) {
                    record(failures, "repeated suffix reference length=${ref.length} iter=$iter")
                }
            }
        }

        if (failures.isNotEmpty()) {
            assertTrue(
                "Repeated suffix fuzz failures:\n" + failures.joinToString("\n"),
                failures.isEmpty()
            )
        }

        // FollowLogic.reference -> InfoItem.displayTitle -> stripCountSuffixes 的 while 循环，
        // 每次仅移除末尾一个后缀，并在剩余全串上重新执行 $ 锚定正则，形成 O(K^2)。
        val repeats = 6_000
        val pathologicalTitle = "（1条新消息）".repeat(repeats)
        val perfItem = notice("notif:perfSuffix:1", pathologicalTitle, "普通内容")
        val (perfRes, elapsed) = timed { FollowLogic.reference(perfItem) }
        if (perfRes.isFailure) {
            failures += "quadratic suffix repro threw ${perfRes.exceptionOrNull()}"
        }
        assertTrue(
            "REPRO HubFollow.kt:34 / InfoModels.kt:38-45 quadratic suffix stripping: " +
                "repeats=$repeats titleLen=${pathologicalTitle.length} " +
                "cost=${"%.1f".format(elapsed)}ms (budget 1000ms)",
            failures.isEmpty() && elapsed < 1000.0
        )
    }
}
