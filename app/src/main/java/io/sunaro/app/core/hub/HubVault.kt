// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.hub

import io.sunaro.app.core.store.HistoryCipher
import io.sunaro.app.core.store.JsonStore
import java.util.Base64
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class SavedTask(
    val reference: String,
    val title: String,
    val excerpt: String,
    val changes: List<Change>
) {
    override fun toString() = "[saved follow-up]"
}

@Serializable
private data class Envelope(val format: Int, val payload: String)

private val VAULT_REFERENCE = Regex("[A-Za-z0-9_-]{43}")
private const val MAX_VAULT_BYTES = 1_000_000L
private const val MAX_PAYLOAD_CHARS = 1_400_000

private fun validSavedTask(task: SavedTask): Boolean =
    task.reference.length == 43 && VAULT_REFERENCE.matches(task.reference) &&
        task.changes.size in 1..5 &&
        task.changes.all { it.at >= 0 } &&
        task.changes.zipWithNext().all { (a, b) -> b.at >= a.at } &&
        task.title.length <= 160 && task.excerpt.length <= 220

/** Encrypted snapshots are created or updated only after the user reviews a particular entry. */
internal class HubVault(private val store: JsonStore, private val cipher: HistoryCipher) {
    var tasks: List<SavedTask> = emptyList()
        private set
    var problem = false
        private set
    private var loaded = false

    fun load() {
        if (loaded && !problem) return
        loaded = true
        problem = false
        if (!store.exists(FILE)) return
        try {
            val file = store.fileFor(FILE)
            if (file.exists() && file.length() > MAX_VAULT_BYTES) {
                tasks = emptyList()
                problem = true
                return
            }
            val envelope = requireNotNull(store.read(FILE, Envelope.serializer()))
            require(envelope.format == 1 && envelope.payload.length <= MAX_PAYLOAD_CHARS)
            val clear = cipher.open(FILE, Base64.getDecoder().decode(envelope.payload))
            require(clear.size.toLong() <= MAX_VAULT_BYTES)
            val decoded = Json.decodeFromString<List<SavedTask>>(clear.toString(Charsets.UTF_8))
            require(decoded.size <= LIMIT && decoded.all(::validSavedTask) &&
                decoded.map { it.reference }.toSet().size == decoded.size)
            tasks = decoded
        } catch (_: Throwable) {
            tasks = emptyList()
            problem = true
        }
    }

    fun remember(row: Entry): Boolean {
        load()
        val follow = row.follow ?: return false
        if (!row.safe || !NoticePrivacy.safe(row.item.title, row.item.body)) return false
        val next = SavedTask(follow.reference, row.item.title, row.item.body.take(220), follow.changes)
        if (!validSavedTask(next)) return false
        val others = tasks.filterNot { it.reference == follow.reference }
        if (others.size >= LIMIT) return false
        return commit(listOf(next) + others)
    }

    fun remove(saved: SavedTask): Boolean {
        load()
        if (saved !in tasks) return false
        return commit(tasks - saved)
    }

    fun clear(): Boolean {
        if (!store.delete(FILE)) return false
        tasks = emptyList()
        loaded = true
        problem = false
        return true
    }

    private fun commit(next: List<SavedTask>): Boolean {
        if (problem || next.size > LIMIT || next.any { !validSavedTask(it) } ||
            next.map { it.reference }.toSet().size != next.size) return false
        return try {
            val sealed = cipher.seal(FILE, Json.encodeToString(next).toByteArray())
            val value = Envelope(1, Base64.getEncoder().encodeToString(sealed))
            if (!store.write(FILE, Envelope.serializer(), value)) return false
            tasks = next
            true
        } catch (_: Throwable) {
            false
        }
    }

    companion object {
        const val FILE = "hub_task_snapshots"
        const val LIMIT = 24
    }
}

internal suspend fun MobileHub.savedTasks() = locked {
    vault?.load()
    vault?.tasks.orEmpty()
}

internal suspend fun MobileHub.saveTask(preview: NoticeDetail) = locked {
    if (!config.allows(Scene.FOLLOW) || !access() || details.pending !== preview) return@locked false
    val row = inbox.entry(preview.token) ?: return@locked false
    if (row.follow == null || !row.fresh(now()) || row.contentAt <= config.followSince ||
        visible().none { it == row.item } || row.item.body != preview.body || row.item.title != preview.title) {
        return@locked false
    }
    details.pending = null
    vault?.remember(row) == true
}

internal suspend fun MobileHub.deleteTask(saved: SavedTask) = locked { vault?.remove(saved) == true }
internal suspend fun MobileHub.clearTasks() = locked { vault?.clear() == true }
