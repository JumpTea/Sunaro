// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.world.DefaultLamp
import io.sunaro.app.core.world.HomeAssistantConfig
import io.sunaro.app.core.world.HomeGrant
import io.sunaro.app.core.world.HomeTemplate
import io.sunaro.app.core.world.LampOperation
import io.sunaro.app.core.world.NodeKind
import io.sunaro.app.core.world.PhysicalNode
import io.sunaro.app.core.world.SunaroActionDraft
import io.sunaro.app.core.world.WorldProtocol
import io.sunaro.app.core.world.canControlLight
import io.sunaro.app.core.world.describeAction
import io.sunaro.app.core.world.eligibleForDefault
import io.sunaro.app.core.world.exampleLamp
import io.sunaro.app.core.world.homeOffers
import io.sunaro.app.core.world.isAvailableLamp
import io.sunaro.app.core.world.planLights
import io.sunaro.app.core.world.secureHomeAddress
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlin.random.Random

/**
 * Cycle 1 / C2Early_T40_CoreWorld_1_ReDoS_
 *
 * Focused adversarial fuzzing for:
 * - catastrophic regex backtracking (ReDoS)
 * - extreme repeated strings
 * - Unicode surrogate pairs / lone surrogates / supplementary FORMAT controls
 * - RTL bidi controls and Unicode line separators
 * - NUL / C0 / C1 control bytes and malformed UTF-8 boundaries
 *
 * Only pure-JVM public/internal APIs from the six target files are exercised.
 * Every loop uses a fixed seed Random(0x01D00 + idx), 300..500 deterministic rounds.
 */
class Fuzz_C2Early_T40_CoreWorld_1_ReDoS__Test {

    private val validAddress = "https://example.com"
    private val canonicalClientId = "http://127.0.0.1:12345/sunaro"

    private fun lamp(
        id: String = "light.desk",
        name: String = "台灯",
        state: Map<String, String> = mapOf("state" to "on"),
        adapterId: String = "ha",
        protocol: WorldProtocol = WorldProtocol.HOME_ASSISTANT,
        kind: NodeKind = NodeKind.LIGHT,
        connection: Long = 1L
    ) = PhysicalNode(
        id = id,
        adapterId = adapterId,
        protocol = protocol,
        kind = kind,
        name = name,
        state = state,
        connection = connection
    )

    private fun hasNoControlFormatOrSurrogate(value: String): Boolean {
        var offset = 0
        while (offset < value.length) {
            val code = value.codePointAt(offset)
            val type = Character.getType(code)
            if (Character.isISOControl(code) || type == Character.FORMAT.toInt() || type == Character.SURROGATE.toInt()) {
                return false
            }
            offset += Character.charCount(code)
        }
        return true
    }

    private fun hasUnicodeLineSeparator(value: String): Boolean =
        value.any { it == '\u2028' || it == '\u2029' }

    private fun visible(value: String): String = buildString {
        for (ch in value) {
            when {
                ch == '\n' -> append("\\n")
                ch == '\r' -> append("\\r")
                ch == '\t' -> append("\\t")
                ch.code < 0x20 || ch.code in 0x7F..0x9F ||
                    ch.code in 0xD800..0xDFFF ||
                    Character.getType(ch.code) == Character.FORMAT.toInt() ||
                    ch == '\u2028' || ch == '\u2029' ->
                    append("\\u%04X".format(ch.code))
                else -> append(ch)
            }
        }
    }

    private fun Random.pickString(atoms: List<String>, maxAtoms: Int): String {
        val count = nextInt(0, maxAtoms + 1)
        return buildString {
            repeat(count) { append(atoms[nextInt(atoms.size)]) }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // 1) Regex backtracking / extreme repetition across LightRequest, HomeGrant, HomeTemplate, NSD
    // ---------------------------------------------------------------------------------------------
    @Test(timeout = 30_000L)
    fun fuzzRegexBacktrackingAndExtremeRepetition() {
        val rnd = Random(0x01D00)
        val tokens = listOf(
            "a", "Z", "0", "9", "_", ".", "灯", "台灯", "客厅", "所有", "全部", "全屋",
            "每一盏", "一切", "打开", "关闭", "开", "关", "把", "的", "请", "帮我", " ",
            "？", "\u202E", "\uD83C\uDF19", "\uD800", "\u0000", "\\", "\"", ":"
        )
        val redoSeeds = listOf(
            "http://127.0.0.1:" + "1".repeat(4096) + "/sunaro",
            "http://127.0.0.1:" + "9".repeat(8192),
            "light." + "a".repeat(16_384),
            "light." + "a_".repeat(8192),
            "所有".repeat(8192) + "灯",
            "客厅".repeat(8192) + "灯",
            "台".repeat(8192) + "灯",
            "\"".repeat(511),
            "\\\"".repeat(250),
            ":".repeat(512)
        )
        val idRegex = Regex("light[.][a-z0-9_]+")

        repeat(360) { i ->
            val seed = redoSeeds[i % redoSeeds.size]
            val tail = buildString {
                repeat(rnd.nextInt(0, 4)) {
                    append(if (rnd.nextBoolean()) tokens[rnd.nextInt(tokens.size)] else seed.take(16))
                }
            }
            val longText = seed + tail

            // planLights() -> genericLight / commonLamp regexes with huge repeated prefixes.
            val nodeName = when (i % 4) {
                0 -> "台灯" + seed.take(120)
                1 -> longText.take(512)
                2 -> seed.take(300)
                else -> "a".repeat(rnd.nextInt(1, 400)) + "灯"
            }
            val longNode = lamp(
                id = "light." + "a".repeat(rnd.nextInt(1, 200)),
                name = nodeName,
                state = mapOf("state" to "on")
            )
            val command = when (i % 5) {
                0 -> "打开" + longText
                1 -> "把" + longText + "打开"
                2 -> "关闭" + "所有".repeat(rnd.nextInt(1, 300)) + "灯"
                3 -> "打开" + "客厅".repeat(rnd.nextInt(1, 300)) + "灯"
                else -> longText
            }
            val planOutcome = runCatching { planLights(command, listOf(longNode)) }
            assertTrue("planLights threw for len=${command.length}: ${planOutcome.exceptionOrNull()}", planOutcome.isSuccess)
            planOutcome.getOrNull()?.let { plan ->
                assertTrue("plan options must be controllable lights", plan.options.all { it.kind == NodeKind.LIGHT && it.canControlLight() })
                if (plan.direct) {
                    assertEquals(1, plan.options.size)
                    assertFalse(plan.simple)
                }
            }

            // eligibleForDefault() -> individualLight / genericLight regexes on extreme ids and names.
            val candidateId = when (i % 5) {
                0 -> "light." + "a".repeat(rnd.nextInt(1, 700))
                1 -> "light." + "a_".repeat(rnd.nextInt(1, 350))
                2 -> "LIGHT." + "a".repeat(rnd.nextInt(1, 300))
                3 -> "light." + longText.take(120).filter { it in 'a'..'z' || it in '0'..'9' || it == '_' }
                else -> "light." + rnd.nextInt(0, 100_000)
            }
            val candidateName = when (i % 5) {
                0 -> "所有".repeat(rnd.nextInt(1, 250))
                1 -> "全部".repeat(rnd.nextInt(1, 250)) + "灯"
                2 -> "台灯" + "a".repeat(rnd.nextInt(0, 400))
                3 -> "客厅".repeat(rnd.nextInt(1, 250)) + "灯"
                else -> "灯" + longText.take(150)
            }
            val candidate = lamp(id = candidateId, name = candidateName)
            val eligibleOutcome = runCatching { candidate.eligibleForDefault(listOf(candidate)) }
            assertTrue("eligibleForDefault threw: ${eligibleOutcome.exceptionOrNull()}", eligibleOutcome.isSuccess)
            if (eligibleOutcome.getOrThrow()) {
                assertTrue("eligible id must match individualLight regex", idRegex.matches(candidateId))
                assertTrue("eligible name must not be blank", candidateName.isNotBlank())
            }

            // HomeGrant.parse() -> CLIENT_ID regex on long digit runs and leading-zero port candidates.
            val clientId = when (i % 4) {
                0 -> "http://127.0.0.1:" + "1".repeat(rnd.nextInt(1, 6000)) + "/sunaro"
                1 -> "http://127.0.0.1:" + rnd.nextInt(1, 70_000) + "/sunaro"
                2 -> "http://127.0.0.1:" + "0".repeat(rnd.nextInt(1, 120)) + "1/sunaro"
                else -> "http://127.0.0.1:" + "9".repeat(rnd.nextInt(1, 6)) + "/sunaro"
            }
            val grant = HomeGrant(validAddress, clientId, "refresh-ok", "access-ok", 1000L)
            val sealed = grant.sealInput()
            val parsedOutcome = runCatching { HomeGrant.parse(sealed, validAddress) }
            assertTrue("HomeGrant.parse threw: ${parsedOutcome.exceptionOrNull()}", parsedOutcome.isSuccess)
            parsedOutcome.getOrNull()?.let { parsed ->
                val port = parsed.clientId
                    .removePrefix("http://127.0.0.1:")
                    .removeSuffix("/sunaro")
                    .toIntOrNull()
                assertNotNull("parsed loopback port must fit Int", port)
                assertTrue("parsed port must be in 1..65535", port!! in 1..65535)
                assertTrue(HomeGrant.validToken(parsed.refresh))
            }

            // HomeTemplate.parse() -> manual quote/escape/colon scanner at the 512-char boundary.
            val templateRaw = when (i % 6) {
                0 -> "\"" + "\\".repeat(rnd.nextInt(1, 511)) + "\""
                1 -> "{\"version\":1,\"title\":\"" + "\\\\".repeat(rnd.nextInt(1, 240)) + "\",\"operation\":\"ON\"}"
                2 -> "{\"version\":1,\"title\":\"" + "a".repeat(rnd.nextInt(1, 420)) + "\",\"operation\":\"ON\"}"
                3 -> "{\"version\":1,\"title\":\"" + "\\\"".repeat(rnd.nextInt(1, 120)) + "\",\"operation\":\"ON\"}"
                4 -> ":".repeat(rnd.nextInt(1, 513))
                else -> "{\"version\":1,\"title\":\"a\",\"operation\":\"ON\"}" + "\u0000".repeat(rnd.nextInt(0, 40))
            }
            val templateOutcome = runCatching { HomeTemplate.parse(templateRaw) }
            assertTrue("HomeTemplate.parse threw for len=${templateRaw.length}: ${templateOutcome.exceptionOrNull()}", templateOutcome.isSuccess)
            templateOutcome.getOrNull()?.let { template ->
                assertEquals(template, HomeTemplate.parse(template.export()))
            }

            // validToken() must reject oversize strings without scanning the entire payload after length check.
            val token = when (i % 4) {
                0 -> "a".repeat(rnd.nextInt(8175, 8200))
                1 -> "a".repeat(rnd.nextInt(8190, 8200))
                2 -> "a".repeat(rnd.nextInt(1, 200))
                else -> longText.take(10_000)
            }
            val expectedToken = token.length in 1..8192 && token.all { it.code in 33..126 }
            assertEquals(expectedToken, HomeGrant.validToken(token))

            // homeOffers()/secureHomeAddress() length boundary with huge repeated NSD address payloads.
            val payload = when (i % 3) {
                0 -> "https://example.com/" + "a".repeat(rnd.nextInt(0, 3000))
                1 -> "https://" + "a".repeat(rnd.nextInt(0, 1200)) + ".example"
                else -> "http://example.com/" + "b".repeat(rnd.nextInt(0, 3000))
            }
            val properties = mapOf("internal_url" to payload.toByteArray())
            val offersOutcome = runCatching { homeOffers(properties) }
            assertTrue("homeOffers threw: ${offersOutcome.exceptionOrNull()}", offersOutcome.isSuccess)
            offersOutcome.getOrThrow().addresses.forEach { addr ->
                assertTrue(addr.startsWith("https://"))
                assertEquals(addr, secureHomeAddress(addr))
            }
        }

        // Explicit extreme single-shot probes: if any regex is super-linear these would stall before timeout.
        assertNull(HomeGrant.parse(HomeGrant(validAddress, "http://127.0.0.1:" + "1".repeat(50_000) + "/sunaro", "r", "a", 1L).sealInput(), validAddress))
        assertNull(HomeGrant.parse(HomeGrant(validAddress, "http://127.0.0.1:" + "9".repeat(50_000), "r", "a", 1L).sealInput(), validAddress))
        assertNull(HomeTemplate.parse("\"".repeat(512)))
        assertNull(planLights("打开" + "所有".repeat(20_000), listOf(lamp(name = "台灯"))))
        val longIdLamp = lamp(id = "light." + "a".repeat(20_000), name = "台灯")
        assertTrue(longIdLamp.eligibleForDefault(listOf(longIdLamp)))
    }

    // ---------------------------------------------------------------------------------------------
    // 2) Unicode surrogate pairs, lone surrogates, supplementary FORMAT, bidi and line separators
    // ---------------------------------------------------------------------------------------------
    @Test(timeout = 30_000L)
    fun fuzzSurrogatePairsAndBidiTitleSanitizers() {
        val rnd = Random(0x01D01)
        val atoms = listOf(
            "a", "Z", "1", "汉", "灯", "台", "🌙", "é", "\u0301", "\uFE0F",
            "\uD800", "\uDC00", "\uDBFF", "\uDFFF", "\uD83C\uDF19",
            "\u202A", "\u202B", "\u202C", "\u202D", "\u202E",
            "\u2066", "\u2067", "\u2068", "\u2069",
            "\u200E", "\u200F", "\u061C", "\u200B", "\u200C", "\u200D",
            "\uFEFF", "\uDB40\uDC01", // U+E0001 LANGUAGE TAG (supplementary FORMAT)
            "\u0000", "\u0001", "\u0007", "\t", "\n", "\r", "\u001B", "\u001F",
            "\u007F", "\u0085", "\u009F", "\u2028", "\u2029", "\"", "\\", ":", "/"
        )

        repeat(380) { i ->
            val title = rnd.pickString(atoms, 18)
            val operation = if (rnd.nextBoolean()) LampOperation.ON else LampOperation.OFF
            val ctorOutcome = runCatching { HomeTemplate(1, title, operation) }
            val ctorError = ctorOutcome.exceptionOrNull()
            assertTrue(
                "HomeTemplate constructor must only throw IllegalArgumentException, got $ctorError for <${visible(title)}>",
                ctorError == null || ctorError is IllegalArgumentException
            )
            ctorOutcome.getOrNull()?.let { template ->
                assertTrue(
                    "accepted template title contains ISO/FORMAT/SURROGATE: <${visible(template.title)}>",
                    hasNoControlFormatOrSurrogate(template.title)
                )
                assertEquals(template, HomeTemplate.parse(template.export()))
                val bytes = template.export().toByteArray(Charsets.UTF_8)
                assertEquals(template, HomeTemplate.read(ByteArrayInputStream(bytes)))
            }

            val verb = when (i % 3) {
                0 -> "alarm"
                1 -> "timer"
                else -> "calendar"
            }
            val draft = SunaroActionDraft(
                kind = "schedule",
                verb = verb,
                hour = rnd.nextInt(0, 24),
                minute = rnd.nextInt(0, 60),
                seconds = rnd.nextInt(5, 86_401),
                title = title
            )
            val suggestionOutcome = runCatching { describeAction(draft, emptyList()) }
            assertTrue("describeAction threw for <${visible(title)}>: ${suggestionOutcome.exceptionOrNull()}", suggestionOutcome.isSuccess)
            suggestionOutcome.getOrNull()?.let { suggestion ->
                assertTrue(
                    "accepted schedule label contains ISO/FORMAT/SURROGATE: <${visible(suggestion.label)}>",
                    hasNoControlFormatOrSurrogate(suggestion.label)
                )
            }

            // Token validator must reject every non-ASCII-printable, surrogate, bidi and control form.
            val token = if (rnd.nextBoolean()) {
                rnd.pickString(atoms, 40)
            } else {
                "a".repeat(rnd.nextInt(8185, 8200)) + atoms[rnd.nextInt(atoms.size)]
            }
            val expectedToken = token.length in 1..8192 && token.all { it.code in 33..126 }
            assertEquals("validToken mismatch for <${visible(token)}>", expectedToken, HomeGrant.validToken(token))

            // secureHomeAddress must never throw on bidi/surrogate/control soup.
            val rawAddress = when (i % 4) {
                0 -> "https://example.com/" + title
                1 -> "https://" + title + ".example"
                2 -> title
                else -> "  HTTPS://Example.COM/" + title + "  "
            }
            val addrOutcome = runCatching { secureHomeAddress(rawAddress) }
            assertTrue("secureHomeAddress threw for <${visible(rawAddress)}>: ${addrOutcome.exceptionOrNull()}", addrOutcome.isSuccess)
            addrOutcome.getOrNull()?.let { parsed ->
                assertEquals(parsed, secureHomeAddress(parsed))
                assertTrue(parsed.startsWith("https://"))
                assertFalse(parsed.endsWith("/"))
                assertTrue("normalized address has control", parsed.none { it.isISOControl() })
                assertNotNull(parsed.toHttpUrlOrNull())
            }
        }

        // Defect probes: U+2028 / U+2029 are Unicode line/paragraph separators (Zl/Zp), not ISO controls.
        // Single-line titles and confirmation labels must not allow line injection.
        val violations = mutableListOf<String>()
        val lineSep = "a\u2028b"
        val paraSep = "a\u2029b"

        runCatching { HomeTemplate(1, lineSep, LampOperation.ON) }.getOrNull()?.let { template ->
            violations.add("HomeTemplate(1, \"$lineSep\", ON) accepted title U+2028; export=${visible(template.export())}")
        }
        runCatching { HomeTemplate(1, paraSep, LampOperation.ON) }.getOrNull()?.let { template ->
            violations.add("HomeTemplate(1, \"$paraSep\", ON) accepted title U+2029; export=${visible(template.export())}")
        }
        val lineSuggestion = describeAction(
            SunaroActionDraft(kind = "schedule", verb = "calendar", title = lineSep),
            emptyList()
        )
        if (lineSuggestion != null && hasUnicodeLineSeparator(lineSuggestion.label)) {
            violations.add("describeAction(schedule/calendar, U+2028) accepted label=<${visible(lineSuggestion.label)}>")
        }
        val paraSuggestion = describeAction(
            SunaroActionDraft(kind = "schedule", verb = "alarm", hour = 8, minute = 0, title = paraSep),
            emptyList()
        )
        if (paraSuggestion != null && hasUnicodeLineSeparator(paraSuggestion.label)) {
            violations.add("describeAction(schedule/alarm, U+2029) accepted label=<${visible(paraSuggestion.label)}>")
        }
        assertTrue(
            "Unicode line/paragraph separator boundary violations:\n" + violations.joinToString("\n"),
            violations.isEmpty()
        )
    }

    // ---------------------------------------------------------------------------------------------
    // 3) RTL bidi / NUL / lone surrogates in node suggestion labels and default-lamp selection
    // ---------------------------------------------------------------------------------------------
    @Test(timeout = 30_000L)
    fun fuzzBidiControlInNodeSuggestionAndDefaultLamp() {
        val rnd = Random(0x01D02)
        val atoms = listOf(
            "台灯", "灯", "a", "Z", "0", "🌙", "\u0301",
            "\u202E", "\u202D", "\u2069", "\u200F", "\u061C", "\uDB40\uDC01",
            "\u0000", "\u0001", "\t", "\n", "\r", "\u001B", "\u007F", "\u0085", "\u009F",
            "\uD800", "\uDC00", "\"", "\\", " ", "？"
        )
        val states = listOf("on", "off", "unavailable", "unknown", "\u0000", "")
        val kinds = NodeKind.values()
        val protocols = WorldProtocol.values()

        repeat(340) { i ->
            val weird = rnd.pickString(atoms, 12)
            val name = when (i % 7) {
                0 -> "\u202Egnp.exe"
                1 -> "台灯\u0000"
                2 -> "台灯\uD800"
                3 -> "🌙灯"
                4 -> "所有灯"
                5 -> weird
                else -> "台灯$i"
            }
            val id = when (i % 5) {
                0 -> "switch.lamp$i"
                1 -> "light.desk$i"
                2 -> "light." + weird.take(20)
                3 -> "\u202E$i"
                else -> "switch." + "a".repeat(rnd.nextInt(0, 60))
            }
            val adapter = when (i % 4) {
                0 -> "ha"
                1 -> "ha\u0000"
                2 -> "\u202Eha"
                else -> weird.take(8)
            }
            val node = PhysicalNode(
                id = id,
                adapterId = adapter,
                protocol = protocols[rnd.nextInt(protocols.size)],
                kind = kinds[rnd.nextInt(kinds.size)],
                name = name,
                state = if (rnd.nextBoolean()) mapOf("state" to states[rnd.nextInt(states.size)])
                else mapOf("state" to states[rnd.nextInt(states.size)], "group" to if (rnd.nextBoolean()) "true" else "false"),
                connection = rnd.nextLong(0, 4)
            )
            val nodes = if (rnd.nextInt(5) == 0) listOf(node, node.copy(connection = node.connection + 1)) else listOf(node)

            // ActionSuggestion node branch: only switch/scene-on can produce a suggestion.
            val draft = SunaroActionDraft(
                kind = "node",
                verb = if (rnd.nextBoolean()) "on" else "off",
                nodeId = node.id,
                adapterId = node.adapterId
            )
            val suggestionOutcome = runCatching { describeAction(draft, nodes) }
            assertTrue("describeAction(node) threw: ${suggestionOutcome.exceptionOrNull()}", suggestionOutcome.isSuccess)
            suggestionOutcome.getOrNull()?.let { suggestion ->
                assertEquals(draft, suggestion.action)
                assertTrue("node suggestion label must not be empty", suggestion.label.isNotEmpty())
                assertNotNull("node suggestion must carry connection", suggestion.connection)
            }

            // DefaultLamp.eligibleForDefault / resolve / exampleLamp must stay exception-free on hostile names.
            val eligibleOutcome = runCatching { node.eligibleForDefault(nodes) }
            assertTrue("eligibleForDefault threw: ${eligibleOutcome.exceptionOrNull()}", eligibleOutcome.isSuccess)
            if (eligibleOutcome.getOrThrow()) {
                assertTrue(node.isAvailableLamp())
                assertTrue(node.name.isNotBlank())
            }
            val home = HomeAssistantConfig(
                enabled = rnd.nextInt(4) != 0,
                baseUrl = validAddress,
                connection = node.connection
            )
            val resolvedOutcome = runCatching { DefaultLamp(node.id, node.name).resolve(nodes, home) }
            assertTrue("DefaultLamp.resolve threw: ${resolvedOutcome.exceptionOrNull()}", resolvedOutcome.isSuccess)
            resolvedOutcome.getOrNull()?.let { resolved ->
                assertEquals(node.id, resolved.id)
                assertEquals(node.name, resolved.name)
                assertEquals(home.connection, resolved.connection)
            }
            val exampleOutcome = runCatching { exampleLamp(nodes) }
            assertTrue("exampleLamp threw: ${exampleOutcome.exceptionOrNull()}", exampleOutcome.isSuccess)
            exampleOutcome.getOrNull()?.let { example ->
                assertTrue(example.isAvailableLamp())
                assertTrue(example.name.isNotBlank())
            }
            val planOutcome = runCatching { planLights("打开${node.name}", nodes) }
            assertTrue("planLights(node name) threw: ${planOutcome.exceptionOrNull()}", planOutcome.isSuccess)
        }

        val violations = mutableListOf<String>()
        val badNames = listOf(
            "\u202Egnp.exe\u202C",
            "台灯\u0000",
            "台灯\u0001",
            "台灯\u202E",
            "台灯\uDB40\uDC01",
            "台灯\uD800"
        )

        // Defect A: ActionSuggestion node label copies n.name / n.id / adapterId verbatim (ActionSuggestion.kt:49).
        badNames.forEach { badName ->
            val node = PhysicalNode(
                id = "switch.lamp",
                adapterId = "ha",
                protocol = WorldProtocol.HOME_ASSISTANT,
                kind = NodeKind.SWITCH,
                name = badName,
                state = mapOf("state" to "on"),
                connection = 1L
            )
            val draft = SunaroActionDraft(kind = "node", verb = "on", nodeId = node.id, adapterId = node.adapterId)
            val suggestion = describeAction(draft, listOf(node))
            if (suggestion != null && !hasNoControlFormatOrSurrogate(suggestion.label)) {
                violations.add(
                    "ActionSuggestion.kt:49 node label keeps unsafe chars for name=<${visible(badName)}>: label=<${visible(suggestion.label)}>"
                )
            }
        }
        val bidiIdNode = PhysicalNode(
            id = "switch.\u202Eevil",
            adapterId = "ha\u0000",
            protocol = WorldProtocol.HOME_ASSISTANT,
            kind = NodeKind.SWITCH,
            name = "台灯",
            state = mapOf("state" to "on"),
            connection = 1L
        )
        describeAction(
            SunaroActionDraft(kind = "node", verb = "on", nodeId = bidiIdNode.id, adapterId = bidiIdNode.adapterId),
            listOf(bidiIdNode)
        )?.let { suggestion ->
            if (!hasNoControlFormatOrSurrogate(suggestion.label)) {
                violations.add(
                    "ActionSuggestion.kt:49 node label keeps unsafe id/adapter chars: label=<${visible(suggestion.label)}>"
                )
            }
        }

        // Defect B: LightRequest accepts bidi/control/surrogate device names into default-lamp eligibility,
        // persisted DefaultLamp resolution and exampleLamp (LightRequest.kt:34, :48-49).
        val home = HomeAssistantConfig(enabled = true, baseUrl = validAddress, connection = 1L)
        badNames.forEach { badName ->
            val node = lamp(id = "light.desk", name = badName, state = mapOf("state" to "on"))
            if (node.eligibleForDefault(listOf(node))) {
                violations.add("LightRequest.kt:34 eligibleForDefault accepts unsafe name=<${visible(badName)}>")
            }
            if (DefaultLamp(node.id, badName).resolve(listOf(node), home) != null) {
                violations.add("LightRequest.kt:24 DefaultLamp.resolve accepts unsafe name=<${visible(badName)}>")
            }
            if (exampleLamp(listOf(node)) != null) {
                violations.add("LightRequest.kt:48 exampleLamp accepts unsafe name=<${visible(badName)}>")
            }
        }

        assertTrue(
            "Bidi/control device-name boundary violations:\n" + violations.joinToString("\n"),
            violations.isEmpty()
        )
    }

    // ---------------------------------------------------------------------------------------------
    // 4) NUL/C0/C1 bytes and malformed UTF-8 / stream boundaries in HomeDiscovery and HomeTemplate
    // ---------------------------------------------------------------------------------------------
    @Test(timeout = 30_000L)
    fun fuzzNulControlBytesAndUtf8TemplateBoundaries() {
        val rnd = Random(0x01D03)
        val badBytes = listOf(
            byteArrayOf(0x00),
            byteArrayOf(0x01),
            byteArrayOf(0x1B),
            byteArrayOf(0x7F),
            byteArrayOf(0x80.toByte()),
            byteArrayOf(0xC0.toByte(), 0x80.toByte()),
            byteArrayOf(0xC1.toByte(), 0xBF.toByte()),
            byteArrayOf(0xE0.toByte(), 0x80.toByte(), 0x80.toByte()),
            byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()),
            byteArrayOf(0xED.toByte(), 0xB0.toByte(), 0x80.toByte()),
            byteArrayOf(0xF4.toByte(), 0x90.toByte(), 0x80.toByte(), 0x80.toByte()),
            byteArrayOf(0xF5.toByte(), 0x80.toByte(), 0x80.toByte(), 0x80.toByte()),
            byteArrayOf(0xE4.toByte(), 0xB8.toByte()),
            byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x41),
            byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) // UTF-8 BOM
        )
        val atoms = listOf(
            "https://example.com", "http://example.com", "example.com", "localhost:8123",
            "/", "\u0000", "\u0001", "\u001B", "\u007F", "\u0085", "\u009F", "\t", "\n", " ",
            "\u202E", "\u200F", "\u061C", "\uD800", "\uDC00", "🌙", "a", "?"
        )

        repeat(360) { i ->
            val raw = when (i % 5) {
                0 -> "https://example.com/" + rnd.pickString(atoms, 20)
                1 -> rnd.pickString(atoms, 24)
                2 -> "http://" + rnd.pickString(atoms, 16)
                3 -> "https://" + rnd.pickString(atoms, 16) + ".example:8443/"
                else -> "  HTTPS://Example.COM/" + rnd.pickString(atoms, 18) + "  "
            }
            val addrOutcome = runCatching { secureHomeAddress(raw) }
            assertTrue("secureHomeAddress threw for <${visible(raw)}>: ${addrOutcome.exceptionOrNull()}", addrOutcome.isSuccess)
            addrOutcome.getOrNull()?.let { parsed ->
                assertEquals("secureHomeAddress must be idempotent", parsed, secureHomeAddress(parsed))
                assertTrue(parsed.startsWith("https://"))
                assertFalse(parsed.endsWith("/"))
                assertTrue(
                    "normalized address must not retain whitespace/controls/@/\\",
                    parsed.none { it.isWhitespace() || it.isISOControl() || it == '@' || it == '\\' }
                )
                val url = parsed.toHttpUrlOrNull()
                assertNotNull("normalized address must stay parseable", url)
                assertTrue(url!!.isHttps)
                assertNull(url.query)
                assertNull(url.fragment)
                assertTrue(url.username.isEmpty() && url.password.isEmpty())
            }

            // NSD TXT record byte boundaries: arbitrary invalid/control bytes must never throw.
            val properties = mutableMapOf<String, ByteArray>()
            repeat(rnd.nextInt(0, 4)) {
                val key = listOf("internal_url", "base_url", "external_url", "other", "")[rnd.nextInt(5)]
                properties[key] = when (rnd.nextInt(4)) {
                    0 -> badBytes[rnd.nextInt(badBytes.size)]
                    1 -> badBytes[rnd.nextInt(badBytes.size)] + ("https://example.com/" + rnd.pickString(atoms, 12)).toByteArray()
                    2 -> ByteArray(rnd.nextInt(1, 600)) { rnd.nextInt(0, 256).toByte() }
                    else -> ("https://example.com/" + rnd.pickString(atoms, 14)).toByteArray()
                }
            }
            val offersOutcome = runCatching { homeOffers(properties) }
            assertTrue("homeOffers threw: ${offersOutcome.exceptionOrNull()}", offersOutcome.isSuccess)
            val offers = offersOutcome.getOrThrow()
            assertEquals("offers must be distinct", offers.addresses.distinct(), offers.addresses)
            offers.addresses.forEach { addr ->
                assertTrue(addr.startsWith("https://"))
                assertEquals(addr, secureHomeAddress(addr))
            }
            val advertised = listOf("internal_url", "base_url", "external_url")
                .mapNotNull { properties[it]?.decodeToString()?.trim() }
            val expectedPlain = advertised.any { it.startsWith("http://", ignoreCase = true) }
            assertEquals(expectedPlain, offers.plain)

            // HomeTemplate.read(): malformed UTF-8 / control bytes -> null, never throw.
            val invalidBytes = when (i % 5) {
                0 -> badBytes[rnd.nextInt(badBytes.size)]
                1 -> badBytes[rnd.nextInt(badBytes.size)] + badBytes[rnd.nextInt(badBytes.size)]
                2 -> ("{\"version\":1,\"title\":\"a\u0000b\",\"operation\":\"ON\"}").toByteArray()
                3 -> ("{\"version\":1,\"title\":\"\\u0000\",\"operation\":\"ON\"}").toByteArray()
                else -> validateBytes(rnd)
            }
            val readOutcome = runCatching { HomeTemplate.read(ByteArrayInputStream(invalidBytes)) }
            assertTrue("HomeTemplate.read threw for len=${invalidBytes.size}: ${readOutcome.exceptionOrNull()}", readOutcome.isSuccess)
            val readTemplate = readOutcome.getOrNull()
            if (readTemplate != null) {
                assertTrue(readTemplate.title.length in 1..24 && readTemplate.title.isNotBlank())
                assertTrue(
                    "decoded template title contains ISO/FORMAT/SURROGATE: <${visible(readTemplate.title)}>",
                    hasNoControlFormatOrSurrogate(readTemplate.title)
                )
            }

            // HomeTemplate.parse(): raw control / bidi / unpaired surrogate JSON escapes must be rejected or sanitized.
            val escaped = when (i % 6) {
                0 -> "\\u0000"
                1 -> "\\u001F"
                2 -> "\\u007F"
                3 -> "\\u202E"
                4 -> "\\uD800"
                else -> "\\uDFFF"
            }
            val rawJson = "{\"version\":1,\"title\":\"a${escaped}b\",\"operation\":\"ON\"}"
            val parseOutcome = runCatching { HomeTemplate.parse(rawJson) }
            assertTrue("HomeTemplate.parse threw for <$rawJson>: ${parseOutcome.exceptionOrNull()}", parseOutcome.isSuccess)
            assertNull("escaped control/format/surrogate title must be rejected: <$rawJson>", parseOutcome.getOrNull())

            // Valid surrogate-pair title must survive UTF-8 stream read/write roundtrip.
            val emojiTitle = when (i % 3) {
                0 -> "🌙灯"
                1 -> "🌙🌙"
                else -> "a🌙b"
            }
            val template = HomeTemplate(1, emojiTitle, if (rnd.nextBoolean()) LampOperation.ON else LampOperation.OFF)
            val exported = template.export().toByteArray(Charsets.UTF_8)
            assertEquals(template, HomeTemplate.read(ByteArrayInputStream(exported)))
        }

        // Stream returning 0 before EOF must not spin or throw.
        val zeroStream = object : InputStream() {
            override fun read(): Int = -1
            override fun read(b: ByteArray, off: Int, len: Int): Int = 0
        }
        assertNull(HomeTemplate.read(zeroStream))

        // 1-byte chunking stream must parse a valid template.
        val valid = HomeTemplate(1, "🌙灯", LampOperation.OFF)
        val bytes = valid.export().toByteArray(Charsets.UTF_8)
        val oneByte = object : InputStream() {
            private var index = 0
            override fun read(): Int = if (index < bytes.size) bytes[index++].toInt() and 0xFF else -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (index >= bytes.size) return -1
                b[off] = bytes[index++]
                return 1
            }
        }
        assertEquals(valid, HomeTemplate.read(oneByte))

        // Oversized stream (>2049 bytes) must be rejected without reading unbounded data.
        val oversized = (((("{\"version\":1,\"title\":\"a\",\"operation\":\"ON\"}") + " ".repeat(3000))).toByteArray())
        assertNull(HomeTemplate.read(ByteArrayInputStream(oversized)))
    }

    private fun validateBytes(rnd: Random): ByteArray {
        // Prefix a syntactically valid template with random invalid UTF-8 bytes.
        val prefix = when (rnd.nextInt(6)) {
            0 -> byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte())
            1 -> byteArrayOf(0xC0.toByte(), 0x80.toByte())
            2 -> byteArrayOf(0xF4.toByte(), 0x90.toByte(), 0x80.toByte(), 0x80.toByte())
            3 -> byteArrayOf(0x00)
            4 -> byteArrayOf(0xFF.toByte())
            else -> byteArrayOf(0xE4.toByte(), 0xB8.toByte())
        }
        val json = "{\"version\":1,\"title\":\"a\",\"operation\":\"ON\"}".toByteArray()
        return prefix + json
    }

    // ---------------------------------------------------------------------------------------------
    // 5) HomeGrant JSON / port-regex / token length boundaries under malformed & huge payloads
    // ---------------------------------------------------------------------------------------------
    @Test(timeout = 30_000L)
    fun fuzzHomeGrantRegexAndJsonBoundaries() {
        val rnd = Random(0x01D04)
        val portRegex = Regex("^http://127\\.0\\.0\\.1:([1-9][0-9]{0,4})/sunaro$")
        val tokenAtoms = listOf(
            "a", "Z", "0", "~", "!", " ", "\t", "\n", "\u0000", "\u001F", "\u007F",
            "\u0080", "\u202E", "\u200F", "\uD800", "\uDC00", "🌙", "中"
        )

        repeat(420) { i ->
            // Port/clientId regex boundary: canonical loopback URL only, 1..65535, no leading zeroes.
            val portText = when (i % 8) {
                0 -> rnd.nextInt(0, 70_000).toString()
                1 -> "0" + rnd.nextInt(1, 9999)
                2 -> "1".repeat(rnd.nextInt(1, 20_000))
                3 -> "9".repeat(rnd.nextInt(1, 7))
                4 -> "１２３４５" // full-width digits
                5 -> "١٢٣٤" // Arabic-Indic digits
                6 -> rnd.nextInt(1, 65_536).toString() + "\u0000"
                else -> rnd.nextInt(1, 65_536).toString() + rnd.pickString(tokenAtoms, 3)
            }
            val clientId = "http://127.0.0.1:$portText/sunaro"
            val match = portRegex.matchEntire(clientId)
            val parsedPort = match?.groupValues?.get(1)?.toIntOrNull()
            val expectedValid = parsedPort != null && parsedPort in 1..65535
            val grant = HomeGrant(validAddress, clientId, "refresh-ok", "access-ok", 1000L)
            val sealed = grant.sealInput()
            val parseOutcome = runCatching { HomeGrant.parse(sealed, validAddress) }
            assertTrue("HomeGrant.parse threw on clientId len=${clientId.length}: ${parseOutcome.exceptionOrNull()}", parseOutcome.isSuccess)
            val parsed = parseOutcome.getOrNull()
            if (expectedValid) {
                assertNotNull("valid canonical port clientId must parse: <${visible(clientId)}>", parsed)
                assertEquals(clientId, parsed!!.clientId)
            } else {
                assertNull("non-canonical/out-of-range port must be rejected: <${visible(clientId)}>", parsed)
            }

            // Token boundaries: exact length 8192/8193 and control/bidi/surrogate content.
            val refresh = when (i % 6) {
                0 -> "a".repeat(8191)
                1 -> "a".repeat(8192)
                2 -> "a".repeat(8193)
                3 -> "r" + tokenAtoms[rnd.nextInt(tokenAtoms.size)] + "x"
                4 -> buildString { repeat(rnd.nextInt(0, 200)) { append(rnd.nextInt(33, 127).toChar()) } }
                else -> rnd.pickString(tokenAtoms, 50)
            }
            val access = when (i % 5) {
                0 -> "a".repeat(8192)
                1 -> "a".repeat(8193)
                2 -> "a" + tokenAtoms[rnd.nextInt(tokenAtoms.size)]
                3 -> ""
                else -> "access-ok"
            }
            val refreshValid = refresh.length in 1..8192 && refresh.all { it.code in 33..126 }
            val accessValid = access.length in 1..8192 && access.all { it.code in 33..126 }
            assertEquals(refreshValid, HomeGrant.validToken(refresh))
            assertEquals(accessValid, HomeGrant.validToken(access))
            val tokenGrant = HomeGrant(validAddress, canonicalClientId, refresh, access, 1000L)
            val tokenOutcome = runCatching { HomeGrant.parse(tokenGrant.sealInput(), validAddress) }
            assertTrue("HomeGrant.parse threw on token boundary: ${tokenOutcome.exceptionOrNull()}", tokenOutcome.isSuccess)
            if (refreshValid && accessValid) {
                assertNotNull("valid token grant must parse", tokenOutcome.getOrNull())
            } else {
                assertNull("invalid token grant must be rejected", tokenOutcome.getOrNull())
            }

            // Malformed JSON / marker / escape / quote soup must be swallowed by runCatching.
            val marker = HomeGrant.MARKER
            val raw = when (i % 7) {
                0 -> marker + "{".repeat(rnd.nextInt(1, 300)) + "}".repeat(rnd.nextInt(0, 301))
                1 -> marker + "\"" + "\\".repeat(rnd.nextInt(0, 600)) + "\""
                2 -> marker + "{\"address\":\"https://example.com\",\"clientId\":\"" +
                    "1".repeat(rnd.nextInt(1, 6000)) + "\",\"refresh\":\"r\",\"access\":\"a\",\"expires\":1}"
                3 -> marker + " ".repeat(rnd.nextInt(0, 3000)) + "\u0000"
                4 -> marker + "\uFEFF" + sealed.removePrefix(marker)
                5 -> marker + "a".repeat(rnd.nextInt(1, 5000))
                else -> {
                    val body = sealed.removePrefix(marker)
                    marker + (if (rnd.nextBoolean()) body.replace("\"", "") else body.replace(":", ""))
                }
            }
            val rawOutcome = runCatching { HomeGrant.parse(raw, validAddress) }
            assertTrue("HomeGrant.parse threw on raw len=${raw.length}: ${rawOutcome.exceptionOrNull()}", rawOutcome.isSuccess)
            rawOutcome.getOrNull()?.let { ok ->
                assertEquals(validAddress, ok.address)
                assertTrue(HomeGrant.validToken(ok.refresh))
                assertTrue(HomeGrant.validToken(ok.access))
                assertTrue(ok.expires > 0L)
            }

            // Invalid / hostile address argument must be rejected without throwing.
            val badAddress = when (i % 4) {
                0 -> validAddress + "\u0000"
                1 -> "http://example.com"
                2 -> "https://example.com/\u202E"
                else -> "https://" + "\uD800"
            }
            val badAddrOutcome = runCatching { HomeGrant.parse(sealed, badAddress) }
            assertTrue("HomeGrant.parse threw on bad address: ${badAddrOutcome.exceptionOrNull()}", badAddrOutcome.isSuccess)
            if (secureHomeAddress(badAddress) != badAddress) {
                assertNull("non-canonical address must reject grant", badAddrOutcome.getOrNull())
            }

            // Deeply nested / huge payloads must return null via runCatching, not escape an Error.
            if (i % 70 == 0) {
                val nested = marker + "{\"x\":" + "[".repeat(300) + "]".repeat(300) + "}"
                val nestedOutcome = runCatching { HomeGrant.parse(nested, validAddress) }
                assertTrue("nested JSON must not escape parse: ${nestedOutcome.exceptionOrNull()}", nestedOutcome.isSuccess)
                assertNull(nestedOutcome.getOrNull())
            }
        }

        // Huge repeated secret payload: must terminate quickly and return null.
        val huge = HomeGrant.MARKER + " ".repeat(64 * 1024)
        val hugeOutcome = runCatching { HomeGrant.parse(huge, validAddress) }
        assertTrue("huge HomeGrant payload threw: ${hugeOutcome.exceptionOrNull()}", hugeOutcome.isSuccess)
        assertNull(hugeOutcome.getOrNull())

        // Loopback IPv4 literal must be exact; alternate numeric forms, IPv6 and userinfo must be rejected.
        val badClientIds = listOf(
            "http://127.0.0.1:00001/sunaro",
            "http://127.0.0.1:+1/sunaro",
            "http://127.0.0.1: 1/sunaro",
            "http://127.0.0.1:1/sunaro\u0000",
            "http://127.0.0.1:1/sunaro\u202E",
            "http://127.0.0.1:65536/sunaro",
            "http://127.0.0.1:/sunaro",
            "http://127.1:12345/sunaro",
            "http://[::1]:12345/sunaro",
            "http://user@127.0.0.1:12345/sunaro",
            "http://127.0.0.1:12345/sunaro/"
        )
        badClientIds.forEach { bad ->
            val outcome = runCatching {
                HomeGrant.parse(HomeGrant(validAddress, bad, "refresh-ok", "access-ok", 1000L).sealInput(), validAddress)
            }
            assertTrue("HomeGrant.parse threw for bad clientId <${visible(bad)}>", outcome.isSuccess)
            assertNull("bad clientId must be rejected: <${visible(bad)}>", outcome.getOrNull())
        }
    }
}
