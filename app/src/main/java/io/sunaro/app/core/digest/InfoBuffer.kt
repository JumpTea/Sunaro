// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.digest

import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

@Serializable
private data class InfoBufferState(
    val items: List<InfoItem> = emptyList(),
    val dismissed: List<String> = emptyList()
)

/**
 * Persisted bounded ring buffer (300 items) storing deduplicated incoming info items
 * with handled/archive state and reactive flows for the Info Center.
 */
class InfoBuffer(private val store: JsonStore, private val accessProvider: (() -> InboxAccess)? = null) {

    private val lock = Any()
    private var stored = emptyList<InfoItem>()
    private var dismissed = emptySet<String>()
    private var access = if (accessProvider == null) null else InboxAccess()

    private val _itemsFlow = MutableStateFlow<List<InfoItem>>(emptyList())
    val itemsFlow: StateFlow<List<InfoItem>> = _itemsFlow.asStateFlow()

    private val _count = MutableStateFlow(0)
    val count: StateFlow<Int> = _count.asStateFlow()

    init {
        val saved = store.readOrDefault(STORE_NAME, InfoBufferState.serializer()) { InfoBufferState() }
        stored = bounded(saved.items)
        dismissed = saved.dismissed.takeLast(MAX_DISMISSED).toSet()
        publishLocked()
    }

    internal fun recheckAccess() = synchronized(lock) {
        val next = try {
            accessProvider?.invoke()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Throwable) {
            access
        }
        if (next != access) {
            access = next
            publishLocked()
        }
    }

    fun add(item: InfoItem): Boolean = synchronized(lock) {
        if (access?.allows(item) == false) recheckAccess()
        if (access?.allows(item) == false) return false
        upsertAll(listOf(item))
        stored.any { it.id == item.id }
    }

    fun upsertAll(incoming: List<InfoItem>): Boolean = synchronized(lock) {
        if (accessProvider != null) recheckAccess()
        val current = stored
        val known = current.mapTo(mutableSetOf()) { it.id }
        val additions = incoming.filter { item ->
            access?.allows(item) != false && known.add(item.id) &&
                (dismissed.isEmpty() || fingerprint(item.id) !in dismissed)
        }
        additions.isEmpty() || commitLocked(bounded(current + additions))
    }

    fun markThreadHandled(threadKey: String, handled: Boolean = true): Boolean =
        changeHandled(handled) { it.normalizedThreadKey() == threadKey }

    fun markHandled(id: String, handled: Boolean = true): Boolean = changeHandled(handled) { it.id == id }

    fun markVisible(ids: Set<String>, handled: Boolean): Boolean = changeHandled(handled) { it.id in ids }

    fun markAllHandled(): Boolean = changeHandled(true) { true }

    private fun changeHandled(handled: Boolean, match: (InfoItem) -> Boolean): Boolean = synchronized(lock) {
        commitLocked(stored.map { item ->
            if (item.handled != handled && match(item) && access?.allows(item) != false) item.copy(handled = handled) else item
        })
    }

    fun clearHandled(ids: Set<String>? = null): Boolean = synchronized(lock) {
        val (remove, keep) = stored.partition {
            it.handled && (ids == null || it.id in ids) && access?.allows(it) != false
        }
        // A source refresh may return the same active notification, missed call or recording.
        val skip = (dismissed.toList() + remove.map { fingerprint(it.id) }).takeLast(MAX_DISMISSED).toSet()
        commitLocked(keep, skip)
    }

    fun since(timestamp: Long): List<InfoItem> = _itemsFlow.value.filter { it.timestamp >= timestamp }

    fun all(): List<InfoItem> = _itemsFlow.value.toList()

    /** Tool calls recheck the live grant, even before asynchronous reconciliation has run. */
    internal fun currentAccess(): InboxAccess = accessProvider?.invoke() ?: InboxAccess()

    fun clear(): Boolean = synchronized(lock) { commitLocked(emptyList(), emptySet()) }

    private fun bounded(incoming: List<InfoItem>): List<InfoItem> {
        val counts = mutableMapOf<String, Int>()
        return incoming.sortedByDescending { it.timestamp }.asSequence().filter { item ->
            val key = item.normalizedThreadKey()
            val count = counts[key] ?: 0
            if (count < MAX_PER_THREAD) counts[key] = count + 1
            count < MAX_PER_THREAD
        }.take(MAX_ITEMS).toList()
    }

    private fun publishLocked() {
        val list = access?.let { stored.filter(it::allows) } ?: stored
        _itemsFlow.value = list
        _count.value = list.count { !it.handled }
    }

    private fun commitLocked(next: List<InfoItem>, skip: Set<String> = dismissed): Boolean {
        if (next == stored && skip == dismissed) return true
        val snapshot = InfoBufferState(next.asReversed(), skip.toList())
        if (!store.write(STORE_NAME, InfoBufferState.serializer(), snapshot)) return false
        stored = next
        dismissed = skip
        publishLocked()
        return true
    }

    companion object {
        private const val STORE_NAME = "info_buffer"
        private const val MAX_ITEMS = 300
        private const val MAX_DISMISSED = MAX_ITEMS * 2
        private fun fingerprint(id: String): String {
            val bytes = if (!hasUnpairedSurrogate(id)) {
                id.toByteArray(Charsets.UTF_8)
            } else {
                // Prefix 0xFF never occurs in well-formed UTF-8, so malformed UTF-16 input
                // stays collision-free against valid strings while preserving old hashes.
                val out = ByteArray(1 + id.length * 2)
                out[0] = 0xFF.toByte()
                for (i in id.indices) {
                    val code = id[i].code
                    out[1 + i * 2] = (code ushr 8).toByte()
                    out[2 + i * 2] = code.toByte()
                }
                out
            }
            return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                java.security.MessageDigest.getInstance("SHA-256").digest(bytes).copyOf(16)
            )
        }

        private fun hasUnpairedSurrogate(text: String): Boolean {
            var i = 0
            while (i < text.length) {
                val c = text[i]
                when {
                    c.isHighSurrogate() -> {
                        if (i + 1 >= text.length || !text[i + 1].isLowSurrogate()) return true
                        i += 2
                    }
                    c.isLowSurrogate() -> return true
                    else -> i++
                }
            }
            return false
        }

        private const val MAX_PER_THREAD = 12
    }
}
