// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.appearance.AppearanceConfig
import io.sunaro.app.appearance.AppearanceRepository
import io.sunaro.app.appearance.ColorMath
import io.sunaro.app.appearance.OfficialPresets
import io.sunaro.app.appearance.ThemeMode
import io.sunaro.app.core.store.JsonStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class AppearanceAndColorMathTest {

    @Test
    fun warmMonochromeUsesPairedPaperAndGraphiteAndKeepsSoftGlow() {
        val current = AppearanceConfig()
        assertEquals(OfficialPresets.ID_INK, current.activePresetId)
        val ink = OfficialPresets.ink
        assertEquals(ThemeMode.SYSTEM, ink.mode)
        assertEquals(OfficialPresets.duskDaylight.palette.background, ink.palette.background)
        assertEquals(OfficialPresets.duskDaylight.light!!.palette.background, ink.light!!.palette.background)
        assertTrue(current.microFx.breathingGlow)
        assertFalse(current.microFx.scanlines)
        assertTrue(ink.glow in 0.01f..1f)
        assertTrue(ink.light!!.glow in 0.01f..1f)
    }

    @Test
    fun upgradeDropsRetiredVisualsWithoutChangingThemeOrCustomOptions() {
        val dir = Files.createTempDirectory("sunaro_upgrade").toFile()
        try {
            val store = JsonStore(dir)
            store.fileFor("appearance").writeText("""{
                "schemaVersion":7,"onboardingCompleted":true,
                "activePresetId":"official.midnight_amber",
                "ring":"TIDE","spirit":"REFOLO","intro":{"labels":{"brand":"old"}},
                "splash":{"customAssetUri":"content://legacy/image","soundEnabled":true},
                "paletteOverride":{"primary":"#556677"},
                "microFx":{"breathingGlow":false,"scanlines":true}
            }""")
            val repo = AppearanceRepository(store)
            val saved = repo.config.value
            assertTrue(saved.onboardingCompleted)
            assertTrue(saved.playMeetOnLaunch)
            assertFalse(saved.meetHintShown)
            repo.update { it.copy(playMeetOnLaunch = false) }
            assertFalse(AppearanceRepository(store).config.value.playMeetOnLaunch)
            repo.update { it.copy(playMeetOnLaunch = true) }
            assertEquals(OfficialPresets.ID_MIDNIGHT_AMBER, saved.activePresetId)
            assertEquals("#556677", saved.paletteOverride.primary)
            assertFalse(saved.microFx.breathingGlow)
            assertTrue(saved.microFx.scanlines)
            assertEquals(saved, AppearanceRepository(store).config.value)
            val serialized = store.fileFor("appearance").readText() + repo.exportPackage()
            for (field in listOf("ring", "intro", "splash", "spirit", "content://legacy")) {
                assertFalse(field, serialized.contains("\"$field\"") || serialized.contains("content://legacy"))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun onlySecondLauncherVisitCanOfferTheTipEvenIfOnboardingFinishesOnFirstVisit() {
        val dir = Files.createTempDirectory("sunaro_second_launch").toFile()
        try {
            val store = JsonStore(dir)
            val first = AppearanceRepository(store)
            assertFalse(first.beginLauncherVisit())
            first.update { it.copy(onboardingCompleted = true) }
            assertFalse(first.config.value.meetHintShown)
            assertEquals(1, first.config.value.meetLaunchCount)

            val second = AppearanceRepository(store)
            assertTrue(second.beginLauncherVisit())
            assertFalse(second.config.value.meetHintShown)
            second.update { it.copy(meetHintShown = true) } // dismissed without opting out
            val third = AppearanceRepository(store)
            assertFalse(third.beginLauncherVisit())
            assertTrue(third.config.value.playMeetOnLaunch)
            assertEquals(2, third.config.value.meetLaunchCount)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun interruptedWelcomeDoesNotRepeatTheSecondVisitOfferOnLaterLaunches() {
        val dir = Files.createTempDirectory("sunaro_unfinished").toFile()
        try {
            val store = JsonStore(dir)
            assertFalse(AppearanceRepository(store).beginLauncherVisit())
            val second = AppearanceRepository(store)
            assertTrue(second.beginLauncherVisit())
            assertFalse(second.config.value.onboardingCompleted)
            assertFalse(second.config.value.meetHintShown)
            // Closing the app before ever reaching home must not schedule a third-visit tip.
            val third = AppearanceRepository(store)
            assertFalse(third.beginLauncherVisit())
            third.update { it.copy(onboardingCompleted = true) }
            assertFalse(third.config.value.meetHintShown)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun disabledOrPreviouslySeenOpeningTipStaysSilentAndVisitsAreLocal() {
        val dir = Files.createTempDirectory("sunaro_local_launch").toFile()
        try {
            val sender = AppearanceRepository(JsonStore(dir.resolve("from")))
            val recipient = AppearanceRepository(JsonStore(dir.resolve("to")))
            assertFalse(sender.beginLauncherVisit())
            val exported = sender.exportPackage()
            assertTrue(recipient.importPackage(exported).isSuccess)
            assertEquals(0, recipient.config.value.meetLaunchCount)
            assertFalse(recipient.beginLauncherVisit())
            assertTrue(recipient.importPackage(exported).isSuccess)
            assertEquals(1, recipient.config.value.meetLaunchCount)
            recipient.update { it.copy(playMeetOnLaunch = false) }
            assertFalse(recipient.beginLauncherVisit())
            recipient.update { it.copy(playMeetOnLaunch = true) }
            assertFalse(recipient.beginLauncherVisit())
            sender.update { it.copy(meetHintShown = true) }
            assertFalse(sender.beginLauncherVisit())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun oldOptOutAndOpeningTipAreLocalAndSurviveThemeImport() {
        val dir = Files.createTempDirectory("sunaro_opening").toFile()
        try {
            val store = JsonStore(dir)
            val fresh = AppearanceRepository(store)
            assertTrue(fresh.config.value.playMeetOnLaunch)
            assertFalse(fresh.config.value.meetHintShown)
            store.fileFor("appearance").apply {
                parentFile?.mkdirs()
                writeText("""{"schemaVersion":7,"splash":{"enabled":false,"soundEnabled":true}}""")
            }
            val repo = AppearanceRepository(store)
            assertFalse(repo.config.value.playMeetOnLaunch)
            repo.update { it.copy(playMeetOnLaunch = true, meetHintShown = true) }
            val restored = AppearanceRepository(store)
            assertTrue(restored.config.value.meetHintShown)
            assertTrue(restored.importPackage(fresh.exportPackage()).isSuccess)
            assertTrue(restored.config.value.playMeetOnLaunch)
            assertTrue(restored.config.value.meetHintShown)
            restored.update { it.copy(playMeetOnLaunch = false) }
            assertTrue(restored.importPackage(fresh.exportPackage()).isSuccess)
            assertFalse(AppearanceRepository(store).config.value.playMeetOnLaunch)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun fixedDuskAndSystemPairRemainIndependentAcrossRestarts() {
        val dir = Files.createTempDirectory("sunaro_dusk").toFile()
        try {
            val store = JsonStore(dir)
            val repo = AppearanceRepository(store)
            assertEquals(OfficialPresets.ID_INK, repo.activePreset().id)
            assertEquals(OfficialPresets.ID_INK, repo.allPresets().first().id)
            assertEquals(repo.allPresets().size, repo.allPresets().distinctBy { it.id }.size)
            repo.selectPreset(OfficialPresets.ID_DUSK)
            val fixed = AppearanceRepository(store).activePreset()
            assertEquals(ThemeMode.DARK, fixed.mode)
            assertEquals(null, fixed.light)
            assertEquals(OfficialPresets.duskDaylight.palette, fixed.palette)
            repo.selectPreset(OfficialPresets.ID_DUSK_DAYLIGHT)
            val paired = AppearanceRepository(store).activePreset()
            assertEquals(ThemeMode.SYSTEM, paired.mode)
            assertTrue(paired.light != null)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun officialPresets_haveValidHexColors() {
        for (preset in OfficialPresets.all) {
            val p = preset.palette
            assertTrue(ColorMath.isValidHex(p.background))
            assertTrue(ColorMath.isValidHex(p.primary))
            assertTrue(ColorMath.isValidHex(p.onBackground))
            assertTrue(preset.aurora.size >= 2)
            assertTrue(preset.aurora.all { ColorMath.isValidHex(it) })
            preset.light?.let { light ->
                assertTrue(ColorMath.isValidHex(light.palette.background))
                assertTrue(ColorMath.isValidHex(light.palette.primary))
            }
        }
    }

    @Test
    fun appearanceRepository_migratesV1DefaultToDuskDaylightAndRoundTripsExport() {
        val dir = Files.createTempDirectory("sunaro_appearance_test").toFile()
        try {
            val store = JsonStore(dir)
            store.write(
                "appearance",
                AppearanceConfig.serializer(),
                AppearanceConfig(schemaVersion = 1, activePresetId = OfficialPresets.ID_HOLO_RAIN)
            )
            val repo = AppearanceRepository(store)
            assertEquals(OfficialPresets.ID_DUSK_DAYLIGHT, repo.config.value.activePresetId)
            assertEquals(AppearanceConfig.CURRENT_SCHEMA_VERSION, repo.config.value.schemaVersion)

            val exported = repo.exportPackage()
            val importRes = repo.importPackage(exported)
            assertTrue(importRes.isSuccess)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun appearanceRepositoryRejectsInvalidLightHex() {
        val dir = Files.createTempDirectory("sunaro_appearance_brand_test").toFile()
        try {
            val store = JsonStore(dir)
            val repo = AppearanceRepository(store)
            val badLightPkg = repo.exportPackage().replace(
                OfficialPresets.ink.light!!.palette.background,
                "NOT_A_HEX"
            )
            val badImport = repo.importPackage(badLightPkg)
            assertEquals(0, badImport.getOrNull())
        } finally {
            dir.deleteRecursively()
        }
    }
}
