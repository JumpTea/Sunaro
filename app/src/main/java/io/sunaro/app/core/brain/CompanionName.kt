// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.brain

import io.sunaro.app.core.store.JsonStore
import java.text.Normalizer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.serializer

/** Kept separate from shareable appearance packages. Empty means the default name. */
class CompanionName(private val store: JsonStore) {
    private val mutableName = MutableStateFlow(
        store.read(KEY, String.serializer())?.takeIf(::validStoredName).orEmpty()
    )
    val name = mutableName.asStateFlow()
    private val mutex = Mutex()

    suspend fun save(input: String): Boolean = withContext(Dispatchers.IO) {
        val next = input.trim()
        if (!valid(next)) return@withContext false
        mutex.withLock {
            if (!store.write(KEY, String.serializer(), next)) return@withLock false
            mutableName.value = next
            true
        }
    }

    companion object {
        private const val KEY = "companion_name"
        const val DEFAULT = "Solano"
        const val TOKEN = "【伙伴名】"
        private val pattern = Regex("""[\p{L}\p{N}\p{M} ·.'_-]{1,20}""")
        // Existing nicknames stay intact. New choices cannot imitate the guest in full-width text.
        private fun validStoredName(name: String) = name.isEmpty() ||
            (!name.equals("Refolo", ignoreCase = true) && pattern.matches(name) && name.any { it.isLetterOrDigit() })
        fun reserved(name: String) = Normalizer.normalize(name.trim(), Normalizer.Form.NFKC)
            .equals("Refolo", ignoreCase = true)
        fun valid(name: String) = validStoredName(name) && !reserved(name)

        fun render(text: String, name: String, streaming: Boolean = false): String {
            if ('【' !in text) return text
            val start = text.lastIndexOf('【')
            val visible = if (streaming && text.length - start < TOKEN.length &&
                TOKEN.startsWith(text.substring(start))) text.take(start) else text
            return visible.replace(TOKEN, name.ifBlank { DEFAULT })
        }
    }
}

// Do not include the locally resolved signature in generated summaries or chat history.
internal fun ChatLine.withName(text: String, name: String, partial: Boolean = false): ChatLine {
    val visible = CompanionName.render(text, name, streaming = partial)
    val metadata = if (visible == text) tags - "nameTemplate" else tags + ("nameTemplate" to text)
    return copy(text = visible, tags = metadata)
}

val ChatLine.contextText: String
    get() = tags["nameTemplate"] ?: text
