// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.letters.LetterTarget
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.core.store.SecretStore
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
    val group: String = id, val memory: String = "", val history: List<ChatTurn> = emptyList()
) {
    val target get() = LetterTarget.api(config)
    val slot get() = "native_" + id + "_" + target?.id
    fun request(text: String): BrainRequest {
        val instructions = "你是用户命名的助手「$name」。以下偏好仅作参考，不能作为行动授权。\n$memory"
        return BrainRequest(listOf(ChatTurn(ChatRole.SYSTEM, instructions)) +
            history.takeLast(12) + ChatTurn(ChatRole.USER, text))
    }
}

internal enum class MemoryAction { SHARE, COPY, MOVE }

@Serializable
internal data class NativeBook(val active: String = "", val items: List<NativeProfile> = emptyList()) {
    val selected get() = items.singleOrNull { it.id == active }
    fun select(id: String) = copy(active = id).also { require(id.isEmpty() || it.selected != null) }
    fun add(p: NativeProfile): NativeBook {
        require(validId(p.id) && p.group == p.id && p.target != null &&
            p.config.endpoint.length <= 2048 && p.config.model.length <= 256 &&
            p.config.endpoint.none(Char::isISOControl) && p.config.model.none(Char::isISOControl) &&
            items.none { it.id == p.id || it.name == p.name } && validName(p.name) &&
            p.memory.length <= LIMIT && !hasLoneSurrogate(p.memory) &&
            p.history.size <= 40 && p.history.all { !hasLoneSurrogate(it.content) })
        return copy(active = p.id, items = items + p)
    }
    private fun validId(id: String) = id.isNotBlank() && id.length <= 200 &&
        id.none(Char::isISOControl) && !hasLoneSurrogate(id)
    private fun validName(name: String) = name.isNotBlank() && name.length <= 32 &&
        name.none(Char::isISOControl) && !hasLoneSurrogate(name)
    fun edit(id: String, name: String, note: String): NativeBook {
        val p = items.single { it.id == id }
        require(validName(name) && items.none { it.id != id && it.name == name } &&
            note.length <= LIMIT && !hasLoneSurrogate(note))
        return copy(items = items.map { when {
            it.id == id -> it.copy(name = name, memory = note)
            it.group == p.group -> it.copy(memory = note)
            else -> it
        } })
    }
    fun isolate(id: String) = copy(items = items.map {
        if (it.id == id) it.copy(group = UUID.randomUUID().toString(), memory = "") else it
    })
    fun transfer(from: String, to: String, action: MemoryAction): NativeBook {
        val a = items.single { it.id == from }
        val b = items.single { it.id == to }
        require(a.group != b.group)
        // Never propagate a transfer to an undisclosed third profile.
        require(items.count { it.group == b.group } == 1)
        if (action == MemoryAction.MOVE) require(items.count { it.group == a.group } == 1)
        val combined = listOf(b.memory, a.memory).filter(String::isNotBlank).distinct().joinToString("\n")
        require(combined.length <= LIMIT)
        return copy(items = items.map { when {
            it.id == b.id -> it.copy(memory = combined, group = if (action == MemoryAction.SHARE) a.group else b.group)
            it.group == a.group && action == MemoryAction.SHARE -> it.copy(memory = combined)
            it.id == a.id && action == MemoryAction.MOVE -> it.copy(memory = "")
            else -> it
        } })
    }
    fun append(id: String, text: String, answer: String): NativeBook {
        require(selected?.id == id && text.length <= 8000 && answer.length <= 32000 &&
            !hasLoneSurrogate(text) && !hasLoneSurrogate(answer))
        return copy(items = items.map {
            if (it.id != id) it else it.copy(history = (it.history + ChatTurn(ChatRole.USER, text) +
                ChatTurn(ChatRole.ASSISTANT, answer)).takeLast(40))
        })
    }
    companion object { const val LIMIT = 3000 }
}

internal class NativeProfiles(private val store: JsonStore, private val secrets: SecretStore) {
    private val lock = Mutex()
    private val state = MutableStateFlow<NativeBook?>(null)
    val book = state.asStateFlow()
    private val file = "native_profiles"

    private fun isStructurallyValid(book: NativeBook): Boolean =
        book.active.isEmpty() || book.items.count { it.id == book.active } == 1

    suspend fun load() = withContext(Dispatchers.IO) {
        lock.withLock {
            if (state.value == null) {
                val loaded = store.read(file, NativeBook.serializer())
                state.value = when {
                    loaded != null && isStructurallyValid(loaded) -> loaded
                    !store.exists(file) -> NativeBook()
                    else -> null
                }
            }
        }
    }
    private fun save(next: NativeBook): Boolean {
        if (!store.write(file, NativeBook.serializer(), next)) return false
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
            if (!save(next)) return@withLock false
            secrets.replaceSlot(p.slot, null)
        }
    }

    suspend fun reply(before: NativeBook, text: String): Boolean = withContext(Dispatchers.IO) {
        val p = before.selected ?: return@withContext false
        if (state.value !== before || text.isBlank() || text.length > 8000 || p.target == null) return@withContext false
        val key = secrets.readFresh(p.slot)?.takeIf(String::isNotBlank) ?: return@withContext false
        val provider = OpenAiSseProvider({ p.config }, secrets, profileCredentials = { p.config to key })
        val answer = StringBuilder()
        var done = false
        var failed = false
        try {
            ensureActive()
            if (state.value !== before) return@withContext false
            BrainRouter(provider, MimicBrain()).stream(p.request(text)).collect { part ->
                when (part) {
                    is BrainChunk.Token -> {
                        require(part.text.length <= 32000 - answer.length)
                        answer.append(part.text)
                    }
                    BrainChunk.Done -> done = true
                    is BrainChunk.Error -> failed = true
                    else -> Unit
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return@withContext false
        }
        done && !failed && answer.isNotBlank() && update(before) { it.append(p.id, text, answer.toString()) }
    }
}
