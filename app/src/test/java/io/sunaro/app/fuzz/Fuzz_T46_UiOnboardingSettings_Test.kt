// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.R
import io.sunaro.app.appearance.OfficialPresets
import io.sunaro.app.appearance.ThemeMode
import io.sunaro.app.appearance.ThemePreset
import io.sunaro.app.core.brain.ApiChange
import io.sunaro.app.core.brain.LoginState
import io.sunaro.app.ui.onboarding.ThemeChoice
import io.sunaro.app.ui.onboarding.initialThemeIndex
import io.sunaro.app.ui.onboarding.message
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.util.Locale
import kotlin.random.Random

/**
 * T46_UiOnboardingSettings fuzz suite (Cycle 1, read-only on app/src/main).
 *
 * Pure JVM/Kotlin targets reachable from the assigned files:
 *  - ui/onboarding/ThemeOnboardingScreen.kt:
 *      initialThemeIndex(List<ThemePreset>, String), ThemeChoice,
 *      private ThemeChoice.description()
 *  - ui/onboarding/ModelControls.kt: ApiChange.message()
 *  - ui/onboarding/DeepSeekSignIn.kt: private LoginState.message()
 *  - ui/settings/MemoryDreamSection.kt: private localizeMemoryCategory(String)
 *
 * The remaining assigned files are Compose/Android-bound and are audited
 * statically in the accompanying Chinese report. No Android Framework object
 * (Context/Bitmap/Uri/Intent/Log) is constructed here.
 */
class Fuzz_T46_UiOnboardingSettings_Test {

    private companion object {
        val EDGE_TOKENS = listOf(
            "", " ", "\t\n\r", "\u0000", "\u0001\u001F\u007F", "\u0085", "\u00A0", "\u3000",
            "\u202E", "\u200B", "\uFEFF", "\uFFFD", "\uD800", "\uDC00", "\uD83D\uDE00",
            "official.dusk", "official.dusk_daylight", "official.dusk_daylight ",
            "OFFICIAL.DUSK_DAYLIGHT", "official.holo_rain", "official.midnight_amber",
            "official.material_you", "official.minimal_light", "custom", "偏好", "习惯",
            "目标", "背景", "PREFERENCE", "Habit", "GoAl", "CONTEXT", "preference ",
            " preference", "pre\u0000ference", "a".repeat(300)
        )

        val PRESET_IDS = listOf(
            OfficialPresets.ID_DUSK_DAYLIGHT,
            OfficialPresets.ID_DUSK,
            OfficialPresets.ID_HOLO_RAIN,
            OfficialPresets.ID_MIDNIGHT_AMBER,
            OfficialPresets.ID_MATERIAL_YOU,
            OfficialPresets.ID_MINIMAL_LIGHT,
            "",
            " ",
            "official.dusk_daylight ",
            "OFFICIAL.DUSK_DAYLIGHT",
            "custom",
            "自定义",
            "\u0000"
        )

        fun randomWeirdString(rng: Random): String {
            if (rng.nextInt(8) == 0) return EDGE_TOKENS[rng.nextInt(EDGE_TOKENS.size)]
            val sb = StringBuilder()
            repeat(rng.nextInt(0, 8)) {
                if (rng.nextInt(3) == 0) {
                    sb.append(rng.nextInt(0, 0x80).toChar())
                } else {
                    sb.append(EDGE_TOKENS[rng.nextInt(EDGE_TOKENS.size)])
                }
            }
            return if (sb.length > 512) sb.substring(0, 512) else sb.toString()
        }

        fun randomPreset(rng: Random): ThemePreset {
            val base = OfficialPresets.all[rng.nextInt(OfficialPresets.all.size)]
            val id = if (rng.nextInt(4) == 0) {
                randomWeirdString(rng)
            } else {
                PRESET_IDS[rng.nextInt(PRESET_IDS.size)]
            }
            val mode = ThemeMode.entries[rng.nextInt(ThemeMode.entries.size)]
            val light = when (rng.nextInt(3)) {
                0 -> null
                1 -> base.light
                else -> OfficialPresets.duskDaylight.light
            }
            val name = randomWeirdString(rng).ifEmpty { "preset" }
            return base.copy(id = id, name = name, mode = mode, light = light)
        }

        fun findPrivateTopLevelMethod(className: String, name: String, param: Class<*>): Method {
            val owner = Class.forName(className)
            val method = owner.declaredMethods.firstOrNull {
                it.parameterTypes.size == 1 &&
                    it.parameterTypes[0] == param &&
                    (it.name == name || it.name.startsWith("$name\$"))
            } ?: throw AssertionError(
                "missing private method $className.$name(${param.name}); candidates=" +
                    owner.declaredMethods.filter { it.parameterTypes.size == 1 && it.parameterTypes[0] == param }
                        .joinToString { it.name }
            )
            method.isAccessible = true
            return method
        }

        fun invokeInt(method: Method, arg: Any?, round: Int, label: String): Int = try {
            method.invoke(null, arg) as Int
        } catch (e: InvocationTargetException) {
            throw AssertionError(
                "round=$round $label threw ${e.targetException::class.java.name}: ${e.targetException.message}",
                e.targetException
            )
        } catch (t: Throwable) {
            throw AssertionError("round=$round $label reflective call failed: ${t::class.java.name}", t)
        }

        fun invokeString(method: Method, arg: String, round: Int): String = try {
            method.invoke(null, arg) as String
        } catch (e: InvocationTargetException) {
            throw AssertionError(
                "round=$round localizeMemoryCategory('${preview(arg)}') threw " +
                    "${e.targetException::class.java.name}: ${e.targetException.message}",
                e.targetException
            )
        } catch (t: Throwable) {
            throw AssertionError(
                "round=$round localizeMemoryCategory('${preview(arg)}') reflective call failed: " +
                    t::class.java.name,
                t
            )
        }

        fun preview(value: String): String {
            val head = value.take(64)
                .replace("\u0000", "\\u0000")
                .replace("\n", "\\n")
                .replace("\r", "\\r")
                .replace("\t", "\\t")
            return if (value.length > 64) "$head...(len=${value.length})" else head
        }
    }

    // ---------------------------------------------------------------------
    // 1. ThemeOnboardingScreen.initialThemeIndex
    // ---------------------------------------------------------------------
    @Test
    fun fuzz_initialThemeIndex_adversarialPresetListsAndSavedIds() {
        val rng = Random(4601)

        repeat(300) { round ->
            val size = if (round == 0) 0 else rng.nextInt(1, 10)
            val presets = List(size) { randomPreset(rng) }
            val saved = when (rng.nextInt(4)) {
                0 -> if (presets.isEmpty()) randomWeirdString(rng) else presets[rng.nextInt(presets.size)].id
                1 -> OfficialPresets.ID_DUSK_DAYLIGHT
                2 -> OfficialPresets.ID_DUSK_DAYLIGHT + " "
                else -> randomWeirdString(rng)
            }

            val result = try {
                initialThemeIndex(presets, saved)
            } catch (t: Throwable) {
                throw AssertionError(
                    "round=$round initialThemeIndex threw ${t::class.java.name}: ${t.message} " +
                        "saved='${preview(saved)}' ids=${presets.map { preview(it.id) }}",
                    t
                )
            }

            val expected = if (presets.isEmpty()) {
                0
            } else {
                val active = presets.indexOfFirst { it.id == saved }
                if (active >= 0) {
                    active
                } else {
                    presets.indexOfFirst { it.id == OfficialPresets.ID_INK }.coerceAtLeast(0)
                }
            }
            assertEquals(
                "round=$round saved='${preview(saved)}' ids=${presets.map { preview(it.id) }}",
                expected,
                result
            )
            if (presets.isNotEmpty()) {
                assertTrue(
                    "round=$round result=$result must be a valid page index for size=$size",
                    result in presets.indices
                )
            }
            assertEquals(
                "round=$round initialThemeIndex must be deterministic",
                result,
                initialThemeIndex(presets, saved)
            )
        }

        // Duplicate ids: first occurrence must win; missing saved + missing fallback -> 0.
        assertEquals(0, initialThemeIndex(emptyList(), "anything"))
        val duplicated = listOf(
            OfficialPresets.holoRain.copy(id = "dup"),
            OfficialPresets.dusk.copy(id = "dup"),
            OfficialPresets.duskDaylight
        )
        assertEquals(0, initialThemeIndex(duplicated, "dup"))
        assertEquals(2, initialThemeIndex(duplicated, OfficialPresets.ID_DUSK_DAYLIGHT))
        assertEquals(0, initialThemeIndex(listOf(OfficialPresets.dusk, OfficialPresets.holoRain), "missing"))
    }

    // ---------------------------------------------------------------------
    // 2. ThemeChoice.dark / sample / paired / systemLabel invariants
    // ---------------------------------------------------------------------
    @Test
    fun fuzz_themeChoice_darkPreviewAndSampleInvariants() {
        val rng = Random(4602)

        repeat(400) { round ->
            val original = randomPreset(rng)
            val systemDark = rng.nextBoolean()
            val previewDark = when (rng.nextInt(3)) {
                0 -> null
                1 -> true
                else -> false
            }
            val choice = try {
                ThemeChoice(original, systemDark, previewDark)
            } catch (t: Throwable) {
                throw AssertionError("round=$round ThemeChoice construction threw ${t::class.java.name}", t)
            }
            val idPreview = "round=$round id=${preview(original.id)} mode=${original.mode} " +
                "hasLight=${original.light != null} systemDark=$systemDark previewDark=$previewDark"

            val expectedPaired = original.id in setOf(OfficialPresets.ID_DUSK_DAYLIGHT, OfficialPresets.ID_INK) &&
                original.mode == ThemeMode.SYSTEM && original.light != null
            assertEquals("$idPreview paired", expectedPaired, choice.paired)

            val expectedDark = if (expectedPaired) {
                previewDark ?: systemDark
            } else {
                original.mode == ThemeMode.DARK ||
                    (original.mode == ThemeMode.SYSTEM && systemDark)
            }
            assertEquals("$idPreview dark", expectedDark, choice.dark)

            if (expectedPaired) {
                val expectedMode = if (expectedDark) ThemeMode.DARK else ThemeMode.LIGHT
                assertEquals("$idPreview sample.mode", expectedMode, choice.sample.mode)
                assertEquals(
                    "$idPreview sample must only force mode on the original preset",
                    original.copy(mode = expectedMode),
                    choice.sample
                )
            } else {
                assertEquals(
                    "$idPreview unpaired preset must be preserved verbatim as sample",
                    original,
                    choice.sample
                )
            }

            assertEquals(
                "$idPreview systemLabel",
                if (original.id == OfficialPresets.ID_INK) R.string.ink_system else if (systemDark) R.string.apply_system_dusk else R.string.apply_system_day,
                choice.systemLabel
            )

            // Reconstruction determinism.
            val again = ThemeChoice(original, systemDark, previewDark)
            assertEquals(idPreview, choice, again)
        }

        // Exhaustive official preset x system/preview matrix.
        val previews = listOf<Boolean?>(null, true, false)
        for (preset in OfficialPresets.all) {
            for (systemDark in listOf(false, true)) {
                for (previewDark in previews) {
                    val choice = ThemeChoice(preset, systemDark, previewDark)
                    val expectedPaired = preset.id in setOf(OfficialPresets.ID_DUSK_DAYLIGHT, OfficialPresets.ID_INK) &&
                        preset.mode == ThemeMode.SYSTEM && preset.light != null
                    assertEquals(
                        "paired mismatch for ${preset.id} mode=${preset.mode} light=${preset.light != null}",
                        expectedPaired,
                        choice.paired
                    )
                }
            }
        }
    }

    // ---------------------------------------------------------------------
    // 3. ThemeOnboardingScreen private ThemeChoice.description()
    // ---------------------------------------------------------------------
    @Test
    fun fuzz_themeChoiceDescription_branchPrecedenceAndStability() {
        val rng = Random(4603)
        val description = findPrivateTopLevelMethod(
            "io.sunaro.app.ui.onboarding.ThemeOnboardingScreenKt",
            "description",
            ThemeChoice::class.java
        )
        val forcedIds = listOf(
            OfficialPresets.ID_DUSK,
            OfficialPresets.ID_DUSK_DAYLIGHT,
            OfficialPresets.ID_HOLO_RAIN,
            OfficialPresets.ID_MIDNIGHT_AMBER,
            OfficialPresets.ID_MATERIAL_YOU,
            OfficialPresets.ID_MINIMAL_LIGHT,
            "",
            " ",
            "\u0000",
            "custom"
        )

        repeat(250) { round ->
            val base = randomPreset(rng)
            val id = if (rng.nextInt(3) == 0) {
                forcedIds[rng.nextInt(forcedIds.size)]
            } else {
                base.id
            }
            val original = base.copy(
                id = id,
                mode = ThemeMode.entries[rng.nextInt(ThemeMode.entries.size)],
                light = if (rng.nextInt(2) == 0) OfficialPresets.duskDaylight.light else null
            )
            val systemDark = rng.nextBoolean()
            val previewDark = when (rng.nextInt(3)) {
                0 -> null
                1 -> true
                else -> false
            }
            val choice = ThemeChoice(original, systemDark, previewDark)

            val actual = invokeInt(description, choice, round, "ThemeChoice.description")
            val expected = when {
                original.id == OfficialPresets.ID_INK -> R.string.ink_description
                choice.paired && choice.dark != systemDark ->
                    if (choice.dark) R.string.theme_gallery_dusk_preview else R.string.theme_gallery_day_preview
                choice.paired -> R.string.theme_system_pair
                original.id == OfficialPresets.ID_DUSK -> R.string.theme_tagline_dusk
                original.id == OfficialPresets.ID_HOLO_RAIN -> R.string.theme_tagline_holo_rain
                original.id == OfficialPresets.ID_MIDNIGHT_AMBER -> R.string.theme_tagline_midnight_amber
                original.id == OfficialPresets.ID_MATERIAL_YOU -> R.string.theme_tagline_material_you
                original.id == OfficialPresets.ID_MINIMAL_LIGHT -> R.string.theme_tagline_minimal_light
                else -> R.string.theme_tagline_custom
            }
            val info = "round=$round id=${preview(original.id)} mode=${original.mode} " +
                "hasLight=${original.light != null} paired=${choice.paired} dark=${choice.dark} " +
                "systemDark=$systemDark previewDark=$previewDark"
            assertEquals(info, expected, actual)
            assertTrue("$info description must be non-zero", actual != 0)
            assertEquals(
                "$info description must be deterministic",
                actual,
                invokeInt(description, ThemeChoice(original, systemDark, previewDark), round, "description(again)")
            )
        }
    }

    // ---------------------------------------------------------------------
    // 4. ModelControls.kt ApiChange.message()
    // ---------------------------------------------------------------------
    @Test
    fun fuzz_apiChangeMessage_exhaustiveAndDistinct() {
        val expected = mapOf(
            ApiChange.OK to R.string.msg_brain_saved,
            ApiChange.INVALID to R.string.seek_safe_endpoint,
            ApiChange.KEY_CONFLICT to R.string.seek_key_conflict,
            ApiChange.VISION_CONFLICT to R.string.seek_vision_conflict,
            ApiChange.SAVE_FAILED to R.string.seek_storage_error
        )
        assertEquals(
            "ApiChange enum changed; update the mapping oracle",
            ApiChange.entries.toSet(),
            expected.keys
        )
        assertEquals(
            "every ApiChange result must map to a distinct string resource",
            expected.size,
            expected.values.toSet().size
        )

        val rng = Random(4604)
        val seen = mutableSetOf<ApiChange>()
        repeat(220) { round ->
            val change = if (round < ApiChange.entries.size) {
                ApiChange.entries[round]
            } else {
                ApiChange.entries[rng.nextInt(ApiChange.entries.size)]
            }
            seen += change
            val message = try {
                change.message()
            } catch (t: Throwable) {
                throw AssertionError(
                    "round=$round ApiChange.$change.message() threw ${t::class.java.name}: ${t.message}",
                    t
                )
            }
            assertEquals("round=$round change=$change", expected.getValue(change), message)
            assertTrue("round=$round change=$change mapped to 0", message != 0)
            assertEquals("round=$round change=$change must be deterministic", message, change.message())
        }
        assertEquals("all ApiChange entries must be exercised", ApiChange.entries.toSet(), seen)
    }

    // ---------------------------------------------------------------------
    // 5. DeepSeekSignIn.kt private LoginState.message()
    // ---------------------------------------------------------------------
    @Test
    fun fuzz_loginStateMessage_exhaustiveAndDistinct() {
        val expected = mapOf(
            LoginState.IDLE to 0,
            LoginState.CONNECTING to R.string.seek_start,
            LoginState.IN_BROWSER to R.string.ds_account_wait,
            LoginState.VERIFYING to R.string.seek_verify,
            LoginState.SAVING to R.string.seek_saving,
            LoginState.SIGNING_OUT to R.string.seek_signing_out,
            LoginState.SIGNED_OUT to R.string.ds_account_removed,
            LoginState.NO_BROWSER to R.string.seek_browser_missing,
            LoginState.DENIED to R.string.seek_platform_denied,
            LoginState.TIMED_OUT to R.string.ds_account_timeout,
            LoginState.NETWORK_ERROR to R.string.seek_offline,
            LoginState.BUSY to R.string.seek_busy,
            LoginState.PLATFORM_ERROR to R.string.ds_account_error,
            LoginState.MODEL_UNAVAILABLE to R.string.ds_account_model_missing,
            LoginState.STORAGE_ERROR to R.string.ds_account_storage,
            LoginState.REMOVAL_FAILED to R.string.seek_clear_failed,
            LoginState.REMOTE_UNCONFIRMED to R.string.ds_account_revoke_failed,
            LoginState.EXPIRED to R.string.seek_expired
        )
        assertEquals(
            "LoginState enum changed; update the mapping oracle",
            LoginState.entries.toSet(),
            expected.keys
        )
        val nonIdle = expected.filterKeys { it != LoginState.IDLE }.values
        assertEquals(
            "all non-IDLE LoginState states must map to distinct string resources",
            nonIdle.size,
            nonIdle.toSet().size
        )

        val message = findPrivateTopLevelMethod(
            "io.sunaro.app.ui.onboarding.DeepSeekSignInKt",
            "message",
            LoginState::class.java
        )
        val rng = Random(4605)
        val seen = mutableSetOf<LoginState>()
        repeat(300) { round ->
            val state = if (round < LoginState.entries.size) {
                LoginState.entries[round]
            } else {
                LoginState.entries[rng.nextInt(LoginState.entries.size)]
            }
            seen += state
            val actual = invokeInt(message, state, round, "LoginState.$state.message")
            assertEquals("round=$round state=$state", expected.getValue(state), actual)
            if (state == LoginState.IDLE) {
                assertEquals("IDLE must be quiet (0)", 0, actual)
            } else {
                assertTrue("state=$state must produce a non-zero resource id", actual != 0)
            }
            assertEquals(
                "round=$round state=$state must be deterministic",
                actual,
                invokeInt(message, state, round, "LoginState.$state.message(again)")
            )
        }
        assertEquals("all LoginState entries must be exercised", LoginState.entries.toSet(), seen)
    }

    // ---------------------------------------------------------------------
    // 6. MemoryDreamSection.kt private localizeMemoryCategory(String)
    // ---------------------------------------------------------------------
    @Test
    fun fuzz_localizeMemoryCategory_unicodeTrimAndRootCaseFolding() {
        val localize = findPrivateTopLevelMethod(
            "io.sunaro.app.ui.settings.MemoryDreamSectionKt",
            "localizeMemoryCategory",
            String::class.java
        )
        val rng = Random(4606)
        val seeds = listOf(
            "preference", "PREFERENCE", " preference ", "\tPREFERENCE\n",
            "habit", "HABIT", " goal ", "GoAl", "context", "CONTEXT",
            "偏好", "Preference\u0000", "Preference\u3000", "\u00A0context\u00A0",
            "\u0130", "\u0131", "I", "\uD800", "\uDC00", "", "a".repeat(300)
        )

        repeat(400) { round ->
            val seed = seeds[rng.nextInt(seeds.size)]
            val input = when (rng.nextInt(5)) {
                0 -> seed
                1 -> seed + randomWeirdString(rng)
                2 -> randomWeirdString(rng) + seed
                3 -> seed.uppercase(Locale.ROOT)
                else -> if (seed.isEmpty()) {
                    randomWeirdString(rng)
                } else {
                    val first = seed.substring(0, 1).lowercase(Locale.ROOT)
                    seed.replaceRange(0, 1, first)
                }
            }
            val actual = invokeString(localize, input, round)
            val expected = when (input.trim().lowercase(Locale.ROOT)) {
                "preference" -> "偏好"
                "habit" -> "习惯"
                "goal" -> "目标"
                "context" -> "背景"
                else -> input
            }
            assertEquals(
                "round=$round input='${preview(input)}'",
                expected,
                actual
            )
            assertEquals(
                "round=$round input='${preview(input)}' must be deterministic",
                actual,
                invokeString(localize, input, round)
            )
        }

        // Trimming only affects the lookup key; unknown categories preserve the original text.
        assertEquals("偏好", invokeString(localize, "  PrEfErEnCe \t", -1))
        assertEquals("未知分类", invokeString(localize, "未知分类", -1))
        assertEquals(" 未知分类 ", invokeString(localize, " 未知分类 ", -1))
    }
}
