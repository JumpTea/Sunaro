// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.appearance.*
import io.sunaro.app.core.brain.Ring
import io.sunaro.app.core.brain.WindSpirit
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.ui.panels.readThemePackage
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AppearanceSaveTest {
    @get:Rule val files = TemporaryFolder()

    @Test fun confirmingCurrentThemeKeepsColorsUntilAnotherPresetIsApplied() {
        val store = JsonStore(files.root)
        val repo = AppearanceRepository(store)
        val custom = PaletteOverride(primary = "#457099", background = "#111222")
        repo.update { it.copy(onboardingCompleted = true, paletteOverride = custom) }
        repo.selectPreset(repo.config.value.activePresetId)
        val restarted = AppearanceRepository(store)
        assertEquals(custom, restarted.config.value.paletteOverride)
        assertTrue(restarted.config.value.onboardingCompleted)
        restarted.selectPreset(OfficialPresets.ID_DUSK)
        assertEquals(PaletteOverride(), AppearanceRepository(store).config.value.paletteOverride)
    }

    private fun block(): () -> Unit {
        val directory = files.newFolder("appearance.json.tmp")
        val marker = File(directory, "held")
        marker.writeText("fixture")
        return {
            assertTrue(marker.delete())
            assertTrue(directory.delete())
        }
    }

    @Test fun latestChoiceCanBeSavedAfterAnInterruptedWrite() {
        val store = JsonStore(files.root)
        val repo = AppearanceRepository(store)
        repo.update { it.copy(ring = Ring.TIDE) }
        val release = block()
        repo.update { it.copy(ring = null) }
        assertEquals(AppearanceSaveState.FAILED, repo.saveState.value)
        repo.update { it.copy(spirit = WindSpirit.REFOLO) }
        assertFalse(repo.flush())
        assertEquals(Ring.TIDE, AppearanceRepository(store).config.value.ring)
        assertNull(repo.config.value.ring)
        assertEquals(WindSpirit.REFOLO, repo.config.value.spirit)
        release()
        assertTrue(repo.flush())
        assertEquals(AppearanceSaveState.SAVED, repo.saveState.value)
        assertEquals(repo.config.value, AppearanceRepository(store).config.value)
    }

    @Test fun pendingUpdatesAreCoalescedAndAConcurrentFlushCannotUndoNewerEdits() = runBlocking {
        val store = JsonStore(files.root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val repo = AppearanceRepository(store, scope)
            val start = repo.config.value.splash.durationMs
            coroutineScope {
                repeat(4) {
                    launch(Dispatchers.Default) {
                        repeat(30) { step ->
                            repo.update { config ->
                                config.copy(splash = config.splash.copy(durationMs = config.splash.durationMs + 1))
                            }
                            if (step % 10 == 0) assertTrue(repo.flush())
                        }
                    }
                }
            }
            repo.update { it.copy(ring = Ring.TIDE) }
            withTimeout(5_000) { repo.saveState.first { it == AppearanceSaveState.SAVED } }
            assertEquals(start + 120, repo.config.value.splash.durationMs)
            assertEquals(repo.config.value, AppearanceRepository(store).config.value)
        } finally {
            scope.cancel()
        }
    }

    @Test fun unreadableOrNewerFilesArePreservedIncludingLegacyBackup() {
        for ((index, source) in listOf("broken", "broken", """{"schemaVersion":999}""").withIndex()) {
            val dir = files.newFolder("fixture-$index")
            val store = JsonStore(dir)
            val file = File(dir, if (index == 1) "appearance.json.bak" else "appearance.json")
            file.writeText(source)
            val repo = AppearanceRepository(store)
            assertEquals(AppearanceSaveState.UNREADABLE, repo.saveState.value)
            repo.update { it.copy(ring = Ring.TIDE) }
            assertFalse(repo.flush())
            assertEquals(source, file.readText())
            assertEquals(listOf(file), dir.listFiles()!!.toList())
        }
    }

    @Test fun migrationAndImportNeverReportUnwrittenSuccess() {
        val store = JsonStore(files.root)
        val old = AppearanceConfig(schemaVersion = 5)
        assertTrue(store.write("appearance", AppearanceConfig.serializer(), old))
        val release = block()
        val repo = AppearanceRepository(store)
        assertEquals(AppearanceSaveState.FAILED, repo.saveState.value)
        assertEquals(old, store.read("appearance", AppearanceConfig.serializer()))
        assertTrue(repo.importPackage(repo.exportPackage()).isFailure)
        assertTrue(repo.importPackage("""{"schema":999,"config":{}}""").isFailure)
        assertTrue(repo.importPackage("""{"schema":1,"config":{"schemaVersion":999}}""").isFailure)
        release()
        assertTrue(repo.flush())
        assertEquals(repo.config.value, AppearanceRepository(store).config.value)
    }

    @Test fun packageDoesNotShareOrReplaceLocalMediaAndCaptions() {
        val repo = AppearanceRepository(JsonStore(files.root))
        repo.update {
            it.copy(
                onboardingCompleted = true,
                background = BackgroundConfig(BackgroundKind.LOCAL_IMAGE, "content://fixture/wall"),
                splash = SplashConfig(lines = listOf("fixture-caption"), customAssetUri = "content://fixture/image",
                    customAudioUri = "content://fixture/audio", soundEnabled = false)
            )
        }
        val exported = repo.exportPackage()
        assertFalse(exported.contains("fixture"))
        val pkg = CoreJson.decodeFromString(AppearancePackage.serializer(), exported)
        assertFalse(pkg.config!!.onboardingCompleted)
        val incoming = AppearanceConfig(
            splash = SplashConfig(lines = listOf("incoming"), customAssetUri = "content://other/image",
                customAudioUri = "content://other/audio"),
            background = BackgroundConfig(BackgroundKind.LOCAL_ANIMATED, "content://other/motion")
        )
        val old = repo.config.value
        val raw = CoreJson.encodeToString(AppearancePackage.serializer(), pkg.copy(config = incoming))
        assertTrue(repo.importPackage(raw).isSuccess)
        assertEquals(old.splash, repo.config.value.splash)
        assertEquals(old.background, repo.config.value.background)
    }

    @Test fun boundedImportReadsUtf8AndRejectsOversizedDocuments() = runBlocking {
        val text = "主题".repeat(2_000)
        assertEquals(text, readThemePackage(text.byteInputStream()))
        assertNull(readThemePackage(ByteArray(2 * 1024 * 1024 + 1).inputStream()))
    }
}
