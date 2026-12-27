// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProfileAccessTest {
    @get:Rule val files = TemporaryFolder()
    private val config = BrainConfig("https://example.test/v1", "demo")
    private class Access : ProfileAccess {
        val keys = mutableMapOf<String, String>()
        val requests = mutableListOf<Pair<String, BrainRequest>>()
        var failDelete = false
        var ready = true
        var waiting: CompletableDeferred<Unit>? = null
        var started = CompletableDeferred<Unit>()

        override fun slots() = keys.keys.toList()
        override fun replaceSlot(slot: String, value: String?): Boolean {
            if (value == null && failDelete) return false
            if (value == null) keys.remove(slot) else keys[slot] = value
            return true
        }
        override fun provider(profile: NativeProfile): BrainProvider? {
            val credential = keys[profile.slot] ?: return null
            return object : BrainProvider {
                override val mode = BrainMode.CLOUD
                override fun isReady() = ready
                override fun stream(request: BrainRequest) = flow {
                    requests.add(credential to request)
                    started.complete(Unit)
                    waiting?.await()
                    emit(BrainChunk.Token("自定义回复"))
                    emit(BrainChunk.Done)
                }
            }
        }
    }

    private fun NativeProfiles.now() = requireNotNull(book.value)

    @Test fun automaticPreferencesNeverLeakThroughAGroupOrReappearAfterAnInFlightDeletion() = runBlocking {
        withTimeout(8000L) {
            val store = JsonStore(files.newFolder())
            val keys = Access()
            val profiles = NativeProfiles(store, keys)
            profiles.load()
            assertTrue(profiles.create(profiles.now(), "甲", config, "first"))
            val a = profiles.now().active
            assertTrue(profiles.update(profiles.now()) { it.editPreferences(a, ReplyPreferences(true)) })
            assertTrue(profiles.reply(profiles.now(), "以后回答简短些"))
            assertTrue(profiles.create(profiles.now(), "乙", config, "second"))
            val b = profiles.now().active
            assertTrue(profiles.update(profiles.now()) { it.transfer(a, b, MemoryAction.SHARE) })
            assertTrue(profiles.reply(profiles.now(), "试试"))
            assertFalse(keys.requests.last().second.turns.any { "简短" in it.content })
            assertTrue(profiles.update(profiles.now()) { it.select(a) })
            val again = NativeProfiles(store, keys).apply { load() }
            assertEquals(listOf(ReplyPreference.SHORT), again.now().selected!!.preferences.learned)
            keys.waiting = CompletableDeferred()
            val before = again.now()
            keys.started = CompletableDeferred()
            val delayed = async { again.reply(before, "以后回答详细点") }
            keys.started.await()
            assertTrue(keys.requests.last().second.turns.first().content.contains("回答简短一些"))
            assertTrue(again.update(before) { it.editPreferences(a, ReplyPreferences()) })
            keys.waiting!!.complete(Unit)
            assertFalse(delayed.await())
            assertEquals(ReplyPreferences(), NativeProfiles(store, keys).apply { load() }.now().selected!!.preferences)
        }
    }

    @Test fun matchingModelOnlyAndNoOfflineImpersonation() = runBlocking {
        val store = JsonStore(files.newFolder())
        val keys = Access()
        val profiles = NativeProfiles(store, keys)
        profiles.load()
        assertTrue(profiles.create(profiles.now(), "甲", config, "key-one"))
        assertTrue(profiles.reply(profiles.now(), "只给甲"))
        assertEquals("自定义回复", profiles.now().selected!!.history.last().content)
        assertTrue(profiles.create(profiles.now(), "乙", config, "key-two"))
        keys.ready = false
        assertFalse(profiles.reply(profiles.now(), "不能使用离线回复"))
        assertTrue(profiles.now().selected!!.history.isEmpty())
        keys.ready = true
        assertTrue(profiles.reply(profiles.now(), "只给乙"))
        assertEquals(listOf("key-one", "key-two"), keys.requests.map { it.first })
        assertFalse(keys.requests.last().second.turns.any { it.content.contains("只给甲") })
        keys.keys.remove(profiles.now().selected!!.slot)
        assertFalse(profiles.reply(profiles.now(), "没有密钥"))
        assertEquals(2, keys.requests.size)
    }

    @Test fun cancelledOrStaleReplyNeverWritesIntoAnotherProfile() = runBlocking {
        withTimeout(8_000L) {
            val keys = Access()
            val profiles = NativeProfiles(JsonStore(files.newFolder()), keys)
            profiles.load()
            assertTrue(profiles.create(profiles.now(), "甲", config, "first"))
            keys.waiting = CompletableDeferred()
            val first = async { profiles.reply(profiles.now(), "已取消") }
            keys.started.await()
            first.cancelAndJoin()
            assertTrue(profiles.now().selected!!.history.isEmpty())
            val before = profiles.now()
            val second = async { profiles.reply(before, "切换中") }
            assertTrue(profiles.create(before, "乙", config, "second"))
            keys.waiting!!.complete(Unit)
            assertFalse(second.await())
            assertTrue(profiles.now().items.all { it.history.isEmpty() })
        }
    }

    @Test fun credentialRemovalFailureRollsBackAndCrashResidueIsRemovedOnReload() = runBlocking {
        val store = JsonStore(files.newFolder())
        val keys = Access()
        val profiles = NativeProfiles(store, keys)
        profiles.load()
        assertTrue(profiles.create(profiles.now(), "保留", config, "keep"))
        assertTrue(profiles.create(profiles.now(), "移除", config, "remove"))
        val before = profiles.now()
        val deleting = before.selected!!
        keys.failDelete = true
        assertFalse(profiles.remove(before, deleting))
        assertSame(before, profiles.now())
        assertEquals(before, NativeProfiles(store, keys).apply { load() }.now())
        keys.failDelete = false
        assertTrue(profiles.remove(before, deleting))
        assertEquals(listOf("keep"), keys.keys.values.toList())
        keys.keys[deleting.slot] = "leftover"
        val after = NativeProfiles(store, keys).apply { load() }.now()
        assertEquals("保留", after.items.single().name)
        assertEquals(listOf("keep"), keys.keys.values.toList())
        // An unreadable book cannot justify removing a credential.
        store.fileFor("native_profiles").writeText("{")
        keys.keys[deleting.slot] = "unresolved"
        assertNull(NativeProfiles(store, keys).apply { load() }.book.value)
        assertEquals(2, keys.keys.size)
    }

    @Test fun incompleteOrInconsistentBooksNeverAuthorizeCredentialRemoval() = runBlocking {
        val store = JsonStore(files.newFolder())
        val keys = Access()
        val p = NativeProfile("a", "甲", config)
        val other = p.copy(id = "b", name = "乙", memory = "different")
        keys.keys[p.slot] = "must-survive"
        val file = store.fileFor("native_profiles")
        for (text in listOf("{}", """{"active":""}""", """{"unrelated":true}""")) {
            file.writeText(text)
            assertNull(NativeProfiles(store, keys).apply { load() }.book.value)
            assertEquals("must-survive", keys.keys[p.slot])
        }
        val user = ChatTurn(ChatRole.USER, "问")
        val reply = ChatTurn(ChatRole.ASSISTANT, "答")
        for (invalid in listOf(
            listOf(other, other),
            listOf(other, other.copy(id = "c", memory = "conflict")),
            listOf(other.copy(history = listOf(user))),
            listOf(other.copy(history = listOf(reply, user))),
            listOf(other.copy(history = listOf(user, reply), authors = listOf("乙", "丙"))),
            listOf(other.copy(history = listOf(user, ChatTurn(ChatRole.SYSTEM, "unexpected"))))
        )) {
            assertTrue(store.write("native_profiles", NativeBook.serializer(), NativeBook(items = invalid)))
            assertNull(NativeProfiles(store, keys).apply { load() }.book.value)
            assertEquals("must-survive", keys.keys[p.slot])
        }
    }

    @Test fun upgradeKeepsOlderConversationsWithoutAuthorsOrDefaultAiPreferences() = runBlocking {
        val store = JsonStore(files.newFolder())
        val keys = Access()
        val p = NativeProfile("a", "旧名字", config)
        keys.keys[p.slot] = "kept"
        store.fileFor("native_profiles").writeText("""
            {"active":"a","items":[{"id":"a","name":"旧名字","group":"a","memory":"独立偏好",
            "config":{"endpoint":"https://example.test/v1","model":"demo"},
            "history":[{"role":"USER","content":"问"},{"role":"ASSISTANT","content":"答"}]}]}
        """.trimIndent())
        val profiles = NativeProfiles(store, keys)
        profiles.load()
        val loaded = profiles.now()
        assertEquals("", loaded.mainMemory)
        assertEquals("独立偏好", loaded.selected!!.memory)
        assertTrue(profiles.update(loaded) { it.edit("a", "新名字", "独立偏好") })
        assertTrue(profiles.reply(profiles.now(), "再问"))
        val restored = NativeProfiles(store, keys).apply { load() }.now().selected!!
        assertEquals(listOf("旧名字", "新名字"), restored.authors)
        assertEquals(listOf("问", "答", "再问", "自定义回复"), restored.history.map { it.content })
        assertEquals("kept", keys.keys[p.slot])
    }
}
