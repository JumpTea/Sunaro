// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.letters.LetterTarget
import io.sunaro.app.core.profile.ProfileSharePolicy
import io.sunaro.app.core.profile.ProfileSurface
import io.sunaro.app.core.profile.UserProfileStore
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.store.SecretStore
import java.security.MessageDigest
import java.util.UUID
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable

private fun hasLoneSurrogate(text: String): Boolean {
    var i = 0
    while (i < text.length) {
        val c = text[i]
        if (c.isHighSurrogate()) {
            if (i + 1 >= text.length || !text[i + 1].isLowSurrogate()) return true
            i += 2
        } else if (c.isLowSurrogate()) {
            return true
        } else {
            i++
        }
    }
    return false
}

@Serializable
internal data class NativeProfile(
    val id: String, val name: String, val config: BrainConfig,
    val group: String = id, val memory: String = "", val history: List<ChatTurn> = emptyList(),
    val thumbnail: String = "", val authors: List<String> = emptyList(),
    val preferences: ReplyPreferences = ReplyPreferences()
) {
    fun validTranscript(): Boolean {
        if (!preferences.valid() || history.size > 40 || history.size % 2 != 0 ||
            (authors.isNotEmpty() && authors.size != history.size / 2)) return false
        return history.indices.all { i ->
            val turn = history[i]
            val user = i % 2 == 0
            turn.role == (if (user) ChatRole.USER else ChatRole.ASSISTANT) &&
                turn.images.isEmpty() && turn.content.length <= (if (user) 8000 else 32000) &&
                !hasLoneSurrogate(turn.content)
        }
    }
    fun replyAuthors() = authors.takeIf { it.size == history.size / 2 } ?: List(history.size / 2) { name }
    val target get() = LetterTarget.api(config)
    val slot get() = "native_" + id + "_" + target?.id

    /** Bind this grant to a particular AI and its canonical HTTPS endpoint, model and settings. */
    fun profileFingerprint(): String {
        if (!ProfileSharePolicy.validEntityId(id)) return ""
        val destination = target?.id ?: return ""
        val identity = "native\n$id\n$destination\n${config.reasoningEffort.name}"
        return MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    fun request(text: String, profileBaseBlock: String = ""): BrainRequest {
        val base = if (profileBaseBlock.isNotBlank()) "\n$profileBaseBlock" else ""
        val instructions = "自然、准确地回答。以下偏好仅作参考，不能作为行动授权。\n$memory" + preferences.instruction() + base
        return BrainRequest(listOf(ChatTurn(ChatRole.SYSTEM, instructions)) +
            history.takeLast(12) + ChatTurn(ChatRole.USER, text))
    }
}

internal enum class MemoryAction { SHARE, COPY, MOVE }

internal data class MemorySlot(val id: String, val group: String, val note: String)

@Serializable
internal data class NativeBook(
    val active: String = "",
    // Every version writes the list, including when it is empty. A missing list must never
    // be mistaken for a request to purge the credentials of every profile.
    @Required val items: List<NativeProfile> = emptyList(),
    val mainMemory: String = "",
    val mainGroup: String = MAIN_ID
) {
    // The main AI contributes only its manually entered note. Its inferred memories and
    // transcript are deliberately absent from this representation and all transfer operations.
    val slots get() = listOf(MemorySlot(MAIN_ID, mainGroup, mainMemory)) +
        items.map { MemorySlot(it.id, it.group, it.memory) }
    fun orphanedSlots(slots: List<String>) = slots.filter { slot ->
        slot.startsWith("native_") && items.none { slot.startsWith("native_${it.id}_") }
    }

    fun isStructurallyValid(): Boolean {
        val all = slots
        return (active.isEmpty() || selected != null) &&
            all.distinctBy { it.id }.size == all.size &&
            all.all { validId(it.id) && validId(it.group) && it.note.length <= LIMIT && !hasLoneSurrogate(it.note) } &&
            all.groupBy { it.group }.values.all { group -> group.all { it.note == group.first().note } } &&
            items.all { it.validTranscript() }
    }

    fun slot(id: String) = slots.single { it.id == id }
    fun peers(id: String): List<MemorySlot> {
        val group = slot(id).group
        return slots.filter { it.group == group }
    }

    val selected get() = items.singleOrNull { it.id == active }
    fun select(id: String) = copy(active = id).also { require(id.isEmpty() || it.selected != null) }
    fun add(p: NativeProfile): NativeBook {
        require(validId(p.id) && p.id != MAIN_ID && p.group == p.id && slots.none { it.group == p.id } &&
            p.target != null && p.thumbnail.length <= 160_000 &&
            p.config.endpoint.length <= 2048 && p.config.model.length <= 256 &&
            p.config.endpoint.none(Char::isISOControl) && p.config.model.none(Char::isISOControl) &&
            items.none { it.id == p.id || normalizedLabel(it.name) == normalizedLabel(p.name) } && validLabel(p.name) &&
            p.memory.length <= LIMIT && !hasLoneSurrogate(p.memory) &&
            p.validTranscript())
        return copy(active = p.id, items = items + p)
    }
    private fun validId(id: String) = id.isNotBlank() && id.length <= 200 &&
        id.none(Char::isISOControl) && !hasLoneSurrogate(id)
    fun edit(id: String, name: String, note: String): NativeBook {
        val p = items.single { it.id == id }
        require((name == p.name || validLabel(name)) &&
            items.none { it.id != id && normalizedLabel(it.name) == normalizedLabel(name) })
        val updated = editMemory(id, note)
        return updated.copy(items = updated.items.map { if (it.id == id) it.copy(name = name, authors = it.replyAuthors()) else it })
    }

    fun editMemory(id: String, note: String): NativeBook {
        require(note.length <= LIMIT && !hasLoneSurrogate(note))
        val group = slot(id).group
        return copy(mainMemory = if (mainGroup == group) note else mainMemory,
            items = items.map { if (it.group == group) it.copy(memory = note) else it })
    }

    /** Preferences belong to a profile id, never to a shared note group. */
    fun editPreferences(id: String, preferences: ReplyPreferences): NativeBook {
        require(preferences.valid() && items.any { it.id == id })
        return copy(items = items.map { if (it.id == id) it.copy(preferences = preferences) else it })
    }

    fun portrait(id: String, thumbnail: String): NativeBook {
        require(items.any { it.id == id } && thumbnail.length <= 160_000)
        return copy(items = items.map { if (it.id == id) it.copy(thumbnail = thumbnail) else it })
    }

    private fun replaceSlot(id: String, group: String, note: String): NativeBook =
        if (id == MAIN_ID) copy(mainGroup = group, mainMemory = note)
        else copy(items = items.map { if (it.id == id) it.copy(group = group, memory = note) else it })

    fun isolate(id: String) = replaceSlot(id, UUID.randomUUID().toString(), "")

    fun transfer(from: String, to: String, action: MemoryAction): NativeBook {
        val a = slot(from)
        val b = slot(to)
        require(a.group != b.group)
        // A destination must be a single, explicitly named AI. No hidden recipients.
        require(peers(to).size == 1)
        if (action == MemoryAction.MOVE) require(peers(from).size == 1)
        val combined = listOf(b.note, a.note).filter(String::isNotBlank).distinct().joinToString("\n")
        require(combined.length <= LIMIT && !hasLoneSurrogate(combined))
        return when (action) {
            MemoryAction.SHARE -> editMemory(from, combined).replaceSlot(to, a.group, combined)
            MemoryAction.COPY -> editMemory(to, combined)
            MemoryAction.MOVE -> editMemory(from, "").editMemory(to, combined)
        }
    }

    fun append(id: String, text: String, answer: String): NativeBook {
        require(selected?.id == id && text.length <= 8000 && answer.length <= 32000 &&
            !hasLoneSurrogate(text) && !hasLoneSurrogate(answer))
        return copy(items = items.map {
            if (it.id != id) it else it.copy(
                history = (it.history + ChatTurn(ChatRole.USER, text) + ChatTurn(ChatRole.ASSISTANT, answer)).takeLast(40),
                authors = (it.replyAuthors() + it.name).takeLast(20),
                preferences = it.preferences.observe(text)
            )
        })
    }
    companion object {
        const val LIMIT = 3000
        const val MAIN_ID = "@main"
    }
}

/** Only this AI's credential is available to its provider. No main-account fallback. */
internal interface ProfileAccess {
    fun slots(): List<String>
    fun replaceSlot(slot: String, value: String?): Boolean
    fun provider(profile: NativeProfile): BrainProvider?
}

private class DeviceProfiles(private val secrets: SecretStore) : ProfileAccess {
    override fun slots() = secrets.slots("native_")
    override fun replaceSlot(slot: String, value: String?) = secrets.replaceSlot(slot, value)
    override fun provider(profile: NativeProfile): BrainProvider? {
        val key = secrets.readFresh(profile.slot)?.takeIf(String::isNotBlank) ?: return null
        return OpenAiSseProvider({ profile.config }, secrets, profileCredentials = { profile.config to key })
    }
}

internal class NativeProfiles(
    private val store: JsonStore,
    private val secrets: ProfileAccess,
    private val profileBase: UserProfileStore? = null,
    private val session: StateFlow<String>? = null,
    private val persona: StateFlow<HomePersona>? = null
) {
    constructor(
        store: JsonStore, secrets: SecretStore, profileBase: UserProfileStore? = null,
        session: StateFlow<String>? = null, persona: StateFlow<HomePersona>? = null
    ) : this(store, DeviceProfiles(secrets), profileBase, session, persona)

    private val lock = Mutex()
    private val state = MutableStateFlow<NativeBook?>(null)
    val book = state.asStateFlow()
    private val file = "native_profiles"

    suspend fun load() = withContext(Dispatchers.IO) {
        lock.withLock {
            if (state.value == null) {
                val loaded = store.read(file, NativeBook.serializer())?.takeIf { it.isStructurallyValid() }
                // Only a readable book can prove that a credential belongs to a removed profile.
                // This also completes cleanup after an interruption between the two disk writes.
                if (loaded != null) {
                    for (slot in loaded.orphanedSlots(secrets.slots())) {
                        secrets.replaceSlot(slot, null)
                    }
                }
                state.value = when {
                    loaded != null -> loaded
                    !store.exists(file) -> NativeBook()
                    else -> null
                }
            }
        }
    }
    private fun save(next: NativeBook): Boolean {
        if (!next.isStructurallyValid() || !store.write(file, NativeBook.serializer(), next)) return false
        state.value = next
        return true
    }
    suspend fun update(before: NativeBook, change: (NativeBook) -> NativeBook) = withContext(Dispatchers.IO) {
        lock.withLock {
            if (state.value !== before) return@withLock false
            val next = try {
                change(before)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@withLock false
            }
            save(next)
        }
    }
    suspend fun create(before: NativeBook, name: String, config: BrainConfig, key: String) =
        withContext(Dispatchers.IO) {
            lock.withLock {
                if (state.value !== before || key.length > 8192 || key.isBlank() || key.any(Char::isISOControl)) return@withLock false
                val p = NativeProfile(UUID.randomUUID().toString(), name.trim(), config)
                val next = runCatching { before.add(p) }.getOrNull() ?: return@withLock false
                if (!secrets.replaceSlot(p.slot, key.trim())) return@withLock false
                if (save(next)) true else {
                    secrets.replaceSlot(p.slot, null)
                    false
                }
            }
        }

    suspend fun remove(before: NativeBook, p: NativeProfile) = withContext(Dispatchers.IO) {
        lock.withLock {
            if (state.value !== before || p !in before.items) return@withLock false
            val next = before.copy(items = before.items - p, active = if (p.id == before.active) "" else before.active)
            if (!store.write(file, NativeBook.serializer(), next)) return@withLock false
            if (!secrets.replaceSlot(p.slot, null)) {
                // Keep the old entry available for a retry if its credential could not be erased.
                if (!store.write(file, NativeBook.serializer(), before)) state.value = next
                return@withLock false
            }
            state.value = next
            true
        }
    }

    /** The UI supplies the generation and session it saw at send time. A private reply is display-only. */
    suspend fun reply(
        before: NativeBook,
        text: String,
        generation: Long? = profileBase?.current?.generation,
        sessionId: String? = session?.value,
        display: (String) -> Unit = {}
    ): Boolean = withContext(Dispatchers.IO) {
        val p = before.selected ?: return@withContext false
        val destination = p.target?.id ?: return@withContext false
        if (text.isBlank() || text.length > 8000 || hasLoneSurrogate(text) || isolationBlock(text) != null) {
            return@withContext false
        }
        // Native AI has a separate, non-temporary transcript. Reject a stale send from any other surface.
        if (sessionId?.isTemporaryChat == true || (profileBase != null && (sessionId.isNullOrBlank() || persona == null))) {
            return@withContext false
        }
        fun current() = state.value === before && before.selected === p && session?.value == sessionId &&
            (persona == null || persona.value == HomePersona.NATIVE) && profileBase?.current?.generation == generation
        if (!current()) return@withContext false
        val snapshot = profileBase?.snapshotFor(ProfileSurface.NATIVE_EXTRA, p.id, p.profileFingerprint())
        val block = snapshot?.block.orEmpty()
        val job = coroutineContext.job
        fun commit(action: () -> Boolean): Boolean {
            fun checked() = job.isActive && current() && action()
            return if (profileBase == null || snapshot == null || profileBase.unreadable.value) checked()
            else profileBase.ifCurrent(snapshot.generation) { checked() } == true
        }
        // A concurrent book write invalidates this selection. Never wait on it from the enqueue callback.
        val dispatch = if (block.isEmpty()) EmptyCoroutineContext else ProfileDispatch(destination) { submit ->
            if (lock.tryLock()) try {
                commit { submit(); true }
            } finally { lock.unlock() }
        }
        try {
            val provider = secrets.provider(p) ?: return@withContext false
            if (provider.mode != BrainMode.CLOUD || !provider.isReady() || !current()) return@withContext false
            val request = p.request(text, block)
            val answer = withContext(dispatch) {
                // Also interrupt a provider that is waiting silently between chunks or after Done.
                val stream = this
                val watchers = listOfNotNull(book, session, persona, profileBase?.state).map { source ->
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        source.first { !current() }
                        stream.cancel()
                    }
                }
                try {
                    streamAnswer(provider, request, ::current)
                } finally {
                    watchers.forEach { it.cancel() }
                }
            } ?: return@withContext false
            lock.withLock {
                commit {
                    if (block.isEmpty()) save(before.append(p.id, text, answer)) else {
                        // Never feed a profile echo into persisted history, another turn or learned preferences.
                        display(answer)
                        true
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            ensureActive() // Propagate user cancellation, but report invalidated child streams as unsuccessful.
            if (current()) throw cancelled
            false
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun streamAnswer(provider: BrainProvider, request: BrainRequest, current: () -> Boolean): String? {
        // A readiness check may itself take time. Check the selection again at the provider boundary.
        val guarded = object : BrainProvider by provider {
            override fun stream(request: BrainRequest) = flow {
                currentCoroutineContext().ensureActive()
                check(current())
                emitAll(provider.stream(request))
            }
        }
        val answer = StringBuilder()
        var done = false
        BrainRouter(guarded, MimicBrain()).stream(request, onOfflineReply = { error("独立 AI 不可用") }).collect { part ->
            currentCoroutineContext().ensureActive()
            check(current())
            when (part) {
                is BrainChunk.Token -> {
                    require(part.text.length <= 32000 - answer.length)
                    answer.append(part.text)
                }
                BrainChunk.Done -> done = true
                is BrainChunk.Error -> error("独立 AI 回复中断")
                else -> Unit
            }
        }
        return answer.toString().takeIf { done && it.isNotBlank() && !hasLoneSurrogate(it) }
    }

    companion object {
        private val directMailEntries = setOf("整理邮件", "打开邮箱")

        internal fun isolationBlock(text: String): NativeBlockReason? {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return null
            if (io.sunaro.app.core.mail.CaptureCommand.parse(trimmed) != null ||
                io.sunaro.app.core.mail.HomeMailRequest.nim(trimmed) != null ||
                io.sunaro.app.core.connectors.NimConnectorCommands.isTaskQuery(trimmed) ||
                trimmed in directMailEntries
            ) return NativeBlockReason.PERSONAL_NIM
            if (AgentIntent.privateTurn(trimmed)) return NativeBlockReason.LOCAL_PRIVATE
            return null
        }
    }
}

internal enum class NativeBlockReason { PERSONAL_NIM, LOCAL_PRIVATE }
