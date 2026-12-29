// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.appearance.AppearanceConfig
import io.sunaro.app.appearance.AppearanceSaveState
import io.sunaro.app.core.letters.LetterAccess
import io.sunaro.app.core.letters.NimRoutine
import io.sunaro.app.core.letters.NimRoutines
import io.sunaro.app.core.letters.RoutineStep
import io.sunaro.app.core.letters.RoutineStepKind
import io.sunaro.app.core.notebook.NoteRepository
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.JsonStore
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StorageMigrationAndCorruptionTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun legacyLetterAccessAndNimRoutineDecodeCleanlyWithoutNewFields() {
        val legacyAccess = """{"shape":1,"since":100,"destination":"d1","cloudSince":100,"initiativeLevel":2}"""
        val access = CoreJson.decodeFromString(LetterAccess.serializer(), legacyAccess)
        assertNull(access.noteSearchEnabled)
        assertTrue(access.crossLookup)
        val disabled = legacyAccess.dropLast(1) + ""","homeHistorySince":0}"""
        assertFalse(CoreJson.decodeFromString(LetterAccess.serializer(), disabled).crossLookup)

        val legacyRoutine = """{"id":"11111111-1111-1111-1111-111111111111","title":"晨间汇总","schedule":"WEEKDAY_MORNING","steps":[{"kind":"READ_CALENDAR","allowAutoRun":true}]}"""
        val routine = CoreJson.decodeFromString(NimRoutine.serializer(), legacyRoutine)
        assertNull(routine.customMinute)
        assertEquals("工作日早晨 08:30", routine.scheduleDisplayLabel())
        assertTrue(routine.valid())
    }

    @Test fun appearanceSchemaMigratesWithoutLosingStateAndFailsClosedOnCorruption() {
        val store = JsonStore(temp.newFolder())
        store.write("appearance", AppearanceConfig.serializer(), AppearanceConfig(schemaVersion = 4, activePresetId = "holo_rain"))
        val migrated = AppearanceRepository(store)
        assertEquals(AppearanceSaveState.SAVED, migrated.saveState.value)
        assertEquals(AppearanceConfig.CURRENT_SCHEMA_VERSION, migrated.config.value.schemaVersion)

        val corruptDir = temp.newFolder()
        val corruptStore = JsonStore(corruptDir)
        val file = corruptStore.fileFor("appearance")
        file.parentFile?.mkdirs()
        file.writeText("{not valid json")
        val corruptRepo = AppearanceRepository(corruptStore)
        assertEquals(AppearanceSaveState.UNREADABLE, corruptRepo.saveState.value)
        assertEquals("{not valid json", file.readText())
    }

    @Test fun corruptedNotesIndexFailsClosedWithoutOverwritingDiskState() {
        val dir = temp.newFolder()
        val store = JsonStore(dir)
        val indexFile = store.fileFor("notes_index")
        indexFile.parentFile?.mkdirs()
        indexFile.writeText("{broken")
        val repo = NoteRepository(store)
        assertNotNull(repo.loadIssue.value)
        assertEquals("{broken", indexFile.readText())
    }
}
