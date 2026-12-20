// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.appearance.AppearanceConfig
import io.sunaro.app.appearance.SpiritStyle
import io.sunaro.app.appearance.SpiritLook
import io.sunaro.app.appearance.SpiritMotion
import io.sunaro.app.appearance.AppearanceRepository
import io.sunaro.app.appearance.ColorMath
import io.sunaro.app.appearance.IntroLabels
import io.sunaro.app.appearance.IntroPanelConfig
import io.sunaro.app.appearance.OfficialPresets
import io.sunaro.app.appearance.MicroFxConfig
import io.sunaro.app.appearance.SplashConfig
import io.sunaro.app.appearance.SplashStyle
import io.sunaro.app.appearance.ThemeMode
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.brain.WindSpirit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class AppearanceAndColorMathTest {

    @Test
    fun migrateLegacyRingsAndKeepParticleUsers() {
        val dir = Files.createTempDirectory("sunaro_rings").toFile()
        try {
            val store = JsonStore(dir)
            assertEquals(io.sunaro.app.core.brain.Ring.CORONA, AppearanceRepository(store).config.value.ring)
            for (spirit in WindSpirit.entries) {
                for (look in SpiritLook.entries) {
                    store.write("appearance", AppearanceConfig.serializer(), AppearanceConfig(schemaVersion = 5,
                        spirit = spirit, spiritStyles = mapOf(spirit to SpiritStyle(look, SpiritMotion.ROAM))))
                    val migrated = AppearanceRepository(store).config.value
                    val expected = when {
                        look != SpiritLook.HALO -> null
                        spirit == WindSpirit.SOLANO -> io.sunaro.app.core.brain.Ring.CORONA
                        else -> io.sunaro.app.core.brain.Ring.TIDE
                    }
                    assertEquals(expected, migrated.ring)
                    assertEquals(SpiritMotion.ROAM, migrated.spiritStyles[spirit]?.motion)
                    assertEquals(migrated, AppearanceRepository(store).config.value)
                }
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun windSpiritPersistsWithoutOverwritingCustomBrand() {
        val dir = Files.createTempDirectory("sunaro_spirit").toFile()
        try {
            val store = JsonStore(dir)
            val repo = AppearanceRepository(store)
            assertEquals(WindSpirit.SOLANO, repo.config.value.spirit)
            assertTrue(repo.config.value.spiritStyles.isEmpty())
            val choices = mapOf(
                WindSpirit.SOLANO to SpiritStyle(SpiritLook.HALO, SpiritMotion.EDGE),
                WindSpirit.REFOLO to SpiritStyle(SpiritLook.COLOR, SpiritMotion.ROAM)
            )
            repo.update { it.copy(spirit = WindSpirit.REFOLO,
                spiritStyles = choices,
                intro = IntroPanelConfig(labels = IntroLabels(brand = "My Sunaro"))) }
            val restored = AppearanceRepository(store).config.value
            assertEquals(WindSpirit.REFOLO, restored.spirit)
            assertEquals(choices, restored.spiritStyles)
            assertEquals("My Sunaro", restored.intro.labels.brand)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun newAndUpgradedProfilesStartCleanAndExplicitOptInSurvives() {
        val dir = Files.createTempDirectory("sunaro_scanlines").toFile()
        try {
            val store = JsonStore(dir)
            val fresh = AppearanceRepository(store).config.value
            assertFalse(fresh.microFx.scanlines)
            assertTrue(fresh.splash.showMeet)
            val legacy = AppearanceConfig(
                schemaVersion = 4,
                splash = SplashConfig(style = SplashStyle.SILHOUETTE_NEON),
                microFx = MicroFxConfig(scanlines = true, glowIntensity = 0.5f)
            )
            store.write("appearance", AppearanceConfig.serializer(), legacy)
            val repo = AppearanceRepository(store)
            assertEquals(legacy.microFx.copy(scanlines = false), repo.config.value.microFx)
            assertTrue(repo.config.value.splash.showMeet)
            repo.update { it.copy(microFx = it.microFx.copy(scanlines = true)) }
            assertTrue(AppearanceRepository(store).config.value.microFx.scanlines)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun meetIsDefaultAndSavedStylesSurviveMigrationAndRestart() {
        val dir = Files.createTempDirectory("sunaro_corona").toFile()
        try {
            val store = JsonStore(dir)
            val meet = SplashConfig(style = SplashStyle.MEET)
            for (scene in listOf(meet, meet.copy(enabled = false), meet.copy(customAssetUri = "content://test"),
                meet.copy(style = SplashStyle.CORONA), meet.copy(style = SplashStyle.ORBS),
                meet.copy(style = SplashStyle.MINIMAL_FADE), meet.copy(tapToSkip = false))) {
                store.write("appearance", AppearanceConfig.serializer(), AppearanceConfig(schemaVersion = 6, splash = scene))
                val updated = AppearanceRepository(store).config.value
                assertEquals(scene, updated.splash)
                assertEquals(scene, AppearanceRepository(store).config.value.splash)
                assertEquals(scene.customAssetUri == null && scene.style == SplashStyle.MEET, scene.showMeet)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun migrationPreservesCustomAndDisabledSplash() {
        val dir = Files.createTempDirectory("sunaro_splash").toFile()
        try {
            val store = JsonStore(dir)
            val classic = SplashConfig(style = SplashStyle.SILHOUETTE_NEON)
            for (splash in listOf(classic.copy(lines = listOf("Hello")), classic.copy(enabled = false),
                classic.copy(customAudioUri = "content://audio"), SplashConfig(customAssetUri = "content://photo"))) {
                store.write("appearance", AppearanceConfig.serializer(), AppearanceConfig(schemaVersion = 4, splash = splash))
                val saved = AppearanceRepository(store).config.value.splash
                assertEquals(splash, saved)
                assertFalse(saved.showMeet)
            }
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
            assertEquals(OfficialPresets.ID_DUSK_DAYLIGHT, repo.activePreset().id)
            assertEquals(OfficialPresets.ID_DUSK, repo.allPresets().first().id)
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
    fun appearanceRepository_normalizesLegacyBrandAndRejectsInvalidLightHex() {
        val dir = Files.createTempDirectory("sunaro_appearance_brand_test").toFile()
        try {
            val store = JsonStore(dir)
            store.write(
                "appearance",
                AppearanceConfig.serializer(),
                AppearanceConfig(
                    schemaVersion = AppearanceConfig.CURRENT_SCHEMA_VERSION,
                    intro = IntroPanelConfig(labels = IntroLabels(brand = "||| Sunaro"))
                )
            )
            val repo = AppearanceRepository(store)
            assertEquals("Sunaro", repo.config.value.intro.labels.brand)

            val badLightPkg = repo.exportPackage().replace(
                OfficialPresets.duskDaylight.light!!.palette.background,
                "NOT_A_HEX"
            )
            val badImport = repo.importPackage(badLightPkg)
            assertEquals(0, badImport.getOrNull())
        } finally {
            dir.deleteRecursively()
        }
    }
}
