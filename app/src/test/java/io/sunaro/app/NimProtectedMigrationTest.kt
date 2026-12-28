// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.letters.Mailbox
import io.sunaro.app.core.letters.NimRoutines
import io.sunaro.app.core.letters.RoutineRollbackState
import io.sunaro.app.core.letters.RoutineStepKind
import io.sunaro.app.core.letters.RoutineTrustGrant
import io.sunaro.app.core.profile.UserProfileStore
import io.sunaro.app.core.store.CoreJson
import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonStore
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.crypto.KeyGenerator

class NimProtectedMigrationTest {
    @get:Rule val temp = TemporaryFolder()

    private val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
    private val cipher = HistoryCipher { key }
    private val strictFiles = listOf(UserProfileStore.FILE_NAME, "routine-authority.json", "routine-schedule.json")
    private val json = JsonObject.serializer()
    private val old = CoreJson.parseToJsonElement("""{"enabled":true,"revision":7}""").jsonObject
    private val fresh = CoreJson.parseToJsonElement("""{"enabled":false,"revision":8}""").jsonObject
    private val extension = CoreJson.parseToJsonElement("""{"trustGrant":"text","receipts":[false,3,null]}""")

    // Keep the original wire names and missing defaults independent of the current encoder.
    private fun letters(
        grant: String = "null",
        receipts: String = "[]",
        trustedSteps: String = "0",
        tier: String = "1"
    ) = """
        {
          "messages":[{"text":"旧信件\n第二行","time":10,"mine":true},{"text":"收到","time":12}],
          "unread":true,"futureField":$extension,
          "routines":[
            {"id":"00000000-0000-4000-8000-000000000001","title":"晚间小结","schedule":"DAILY_EVENING",
             "steps":[{"kind":"READ_PENDING_TASKS"},{"kind":"CREATE_NOTE_DRAFT"}],
             "paused":false,"createdAt":20,"lastRunAt":5000,"trustGrant":$grant,
             "history":[{"at":5000,"mode":"EXECUTE","summary":"小结","autoSteps":1,"confirmationSteps":1,
                         "trustedAutoSteps":$trustedSteps,"tierAtRun":$tier,"receipts":$receipts}]},
            {"id":"00000000-0000-4000-8000-000000000002","title":"早间日程","steps":[{"kind":"READ_CALENDAR"}],
             "history":[{"at":6000,"mode":"EXECUTE","summary":"日程","autoSteps":1,"confirmationSteps":0,
                         "tierAtRun":2}]}
          ]
        }
    """.trimIndent()

    private val original = CoreJson.decodeFromString(Mailbox.serializer(), letters())
    private val pending = """[{
        "id":"00000000-0000-4000-8000-000000000003","runId":"00000000-0000-4000-8000-000000000004",
        "stepKind":"CREATE_NOTE_DRAFT","autoExecuted":true,"summary":"笔记",
        "rollbackKind":"LOCAL_NOTE_DELETE","rollbackState":"PENDING",
        "targetId":"00000000-0000-4000-8000-000000000005","expectedUpdatedAt":5000,
        "expectedContentHash":"${"a".repeat(64)}"}]"""

    @Test
    fun plaintextDropsEvenStructurallyValidGrantsAndPendingUndo() {
        val routine = original.routines.first()
        val grant = requireNotNull(NimRoutines.createTrustGrant(
            routine, setOf(RoutineStepKind.CREATE_NOTE_DRAFT), grantedAt = 4000, firstConfirmedAt = 1000,
            disclaimerAccepted = true, grantEpoch = 1, previousReviewCount = 0
        ))
        val input = letters(CoreJson.encodeToString(RoutineTrustGrant.serializer(), grant), pending, "1", "2")
        val forged = CoreJson.decodeFromString(Mailbox.serializer(), input).routines.first()
        assertTrue(NimRoutines.isGrantStructurallyValid(forged, requireNotNull(forged.trustGrant)))
        assertEquals(RoutineRollbackState.PENDING, forged.history.single().receipts.single().rollbackState)
        assertPlaintextMigration(input)
    }

    @Test
    fun malformedGrantReceiptAndCountersCannotLockTheLegacyMailbox() {
        assertPlaintextMigration(letters(
            grant = """{"trustedStepKinds":["UNKNOWN_KIND"]}""",
            receipts = pending.replace("PENDING", "UNKNOWN_STATE"),
            trustedSteps = "{}", tier = "[]"
        ))
        assertPlaintextMigration(letters(grant = "[]", receipts = "{}", trustedSteps = "1", tier = "2"))
    }

    private fun assertPlaintextMigration(input: String) {
        val paused = original.routines.map { routine ->
            routine.copy(paused = true, history = routine.history.map { it.copy(tierAtRun = 1) })
        }
        fun checkBox(box: Mailbox) {
            assertEquals(original.messages, box.messages)
            assertTrue(box.unread)
            // Equality includes all steps, history, default counters, empty receipts and absent grants.
            assertEquals(paused, box.routines)
        }
        fun checkJson(raw: JsonObject) {
            assertEquals(extension, raw["futureField"])
            checkBox(CoreJson.decodeFromJsonElement(Mailbox.serializer(), raw))
        }
        for (backupOnly in listOf(false, true)) for (typedFirst in listOf(false, true)) {
            val dir = temp.newFolder()
            val file = File(dir, "letters.json")
            val backup = File(dir, "letters.json.bak")
            (if (backupOnly) backup else file).writeText(" \n$input")
            val store = JsonStore(dir, cipher)
            assertTrue(store.exists("letters"))
            if (typedFirst) {
                checkBox(requireNotNull(store.read("letters", Mailbox.serializer())))
            } else {
                checkJson(requireNotNull(store.read("letters", json)))
            }
            assertFalse(store.historyProblem.value)
            assertFalse(backup.exists())

            // Verify what the migration actually persisted before any read-time repair can run again.
            checkJson(CoreJson.decodeFromString(json, cipher.open(file.name, file.readBytes()).decodeToString()))
            val reopened = JsonStore(dir, cipher)
            checkBox(requireNotNull(reopened.read(file.name, Mailbox.serializer())))
            checkJson(requireNotNull(reopened.read(file.name, json)))
            assertFalse(reopened.exists("routine-authority"))
            assertFalse(reopened.exists("routine-schedule"))
        }
    }

    @Test
    fun sealedMailboxKeepsActiveSchedulesAndRecoversMalformedChildrenLocally() {
        for (input in listOf(
            letters(),
            letters(grant = """{"trustedStepKinds":["UNKNOWN_KIND"]}"""),
            letters(receipts = pending.replace("PENDING", "UNKNOWN_STATE")),
            letters(trustedSteps = "{}", tier = "[]")
        )) {
            val dir = temp.newFolder()
            val file = File(dir, "letters.json")
            file.writeBytes(cipher.seal(file.name, input.toByteArray()))
            val store = JsonStore(dir, cipher)
            val box = requireNotNull(store.read("letters", Mailbox.serializer()))
            assertEquals(original.messages, box.messages)
            // The second routine's recorded tier must survive a repair to the first routine.
            assertEquals(original.routines, box.routines)
            assertFalse(store.historyProblem.value)
        }
    }

    @Test
    fun strictStoresRejectPlaintextInsteadOfMigratingIt() {
        for (name in strictFiles) {
            val store = JsonStore(temp.root, cipher)
            val file = File(temp.root, name)
            val plaintext = " \n$old"
            file.writeText(plaintext)
            assertNull(name, store.read(name, json))
            assertTrue(name, store.historyProblem.value)
            assertFalse(name, store.write(name.removeSuffix(".json"), json, fresh))
            assertEquals(name, plaintext, file.readText())
        }
    }

    @Test
    fun strictStoresRejectFirstWriteAndExistingDataWithoutCipher() {
        for (name in strictFiles) {
            val dir = temp.newFolder()
            val file = File(dir, name)
            assertFalse(name, JsonStore(dir).write(name, json, fresh))
            assertFalse(name, file.exists())
            file.writeText(old.toString())
            assertNull(name, JsonStore(dir).read(name, json))
            assertEquals(name, old.toString(), file.readText())

            val sealed = cipher.seal(name, old.toString().toByteArray())
            file.writeBytes(sealed)
            assertFalse(name, JsonStore(dir).write(name, json, fresh))
            assertNull(name, JsonStore(dir).read(name, json))
            assertArrayEquals(name, sealed, file.readBytes())
            assertEquals(name, old, JsonStore(dir, cipher).read(name, json))
        }
    }

    @Test
    fun strictStoresNeverRestoreAnAuthenticatedBackupAlone() {
        for (name in strictFiles) {
            val dir = temp.newFolder()
            val store = JsonStore(dir, cipher)
            assertTrue(name, store.write(name, json, old))
            val file = store.fileFor(name)
            assertEquals(name, old, CoreJson.decodeFromString(json, cipher.open(name, file.readBytes()).decodeToString()))
            assertTrue(name, file.renameTo(File(dir, "$name.bak")))
            val reopened = JsonStore(dir, cipher)
            assertFalse(name, reopened.exists(name))
            assertNull(name, reopened.read(name, json))
            assertFalse(name, File(dir, name).exists())
        }
    }

    @Test
    fun damagedLetterContentIsNotReplacedWithADefaultMailboxDuringMigration() {
        val file = File(temp.root, "letters.json")
        val damaged = """{"messages":[{"text":"旧信件"}],"routines":[]}""" // Required time is missing.
        file.writeText(damaged)
        val store = JsonStore(temp.root, cipher)
        val fallback = store.readOrDefault("letters", Mailbox.serializer()) { Mailbox() }
        assertTrue(store.historyProblem.value)
        assertFalse(store.write("letters", Mailbox.serializer(), fallback))
        assertEquals(damaged, file.readText())
        assertTrue(store.delete("letters"))
        assertTrue(store.write("letters", Mailbox.serializer(), original))
        assertEquals(original.messages, JsonStore(temp.root, cipher).read("letters", Mailbox.serializer())?.messages)
    }

    @Test
    fun corruptMainFileBlocksWritesUntilExplicitDeletionClearsAllCopies() {
        for (name in strictFiles + "letters.json") {
            val dir = temp.newFolder()
            val file = File(dir, name)
            val sealed = cipher.seal(name, old.toString().toByteArray())
            val truncated = sealed.copyOf(sealed.size - 1)
            file.writeBytes(truncated)
            val leftovers = listOf("bak", "tmp", "new").map { File(dir, "$name.$it") }
            leftovers.forEach { it.writeBytes(sealed) }
            val store = JsonStore(dir, cipher)
            assertNull(name, store.read(name, json))
            assertTrue(name, store.historyProblem.value)
            store.clearHistoryWarning()
            assertFalse(name, store.write(name.removeSuffix(".json"), json, fresh))
            assertArrayEquals(name, truncated, file.readBytes())

            assertTrue(name, store.delete(name))
            assertFalse(name, file.exists())
            assertTrue(name, leftovers.none { it.exists() })
            assertNull(name, JsonStore(dir, cipher).read(name, json))
            assertTrue(name, store.write(name, json, fresh))
            assertEquals(name, fresh, JsonStore(dir, cipher).read(name, json))
        }
    }
}
