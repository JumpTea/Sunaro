// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.session

import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatLineKind
import io.sunaro.app.core.store.JsonStore

/** Only the newest window is needed for startup, recall and Dreaming. Owned by SessionRepository's lock. */
internal class TranscriptPages(private val store: JsonStore) {
    private data class Start(val firstId: String, val pages: Int, val messages: Int)

    private val starts = mutableMapOf<String, Start>()
    private val written = mutableMapOf<String, Int>()
    private val mismatched = mutableSetOf<String>()
    private val codec = SessionTranscript.serializer()
    private fun name(id: String, page: Int? = null) =
        if (page == null) "session_$id" else "session_${id}_page_$page"

    fun load(id: String, scope: SessionScope, recentOnly: Boolean): List<ChatLine> {
        val tail = store.read(name(id), codec) ?: return emptyList()
        if (tail.id != id || tail.scope != scope || tail.earlierPages !in 0..MAX_PAGES) {
            // The empty-state greeting must not overwrite a mismatched transcript.
            mismatched.add(id)
            return emptyList()
        }
        mismatched.remove(id)
        if (recentOnly) {
            tail.lines.firstOrNull()?.let {
                starts[id] = Start(it.id, tail.earlierPages.coerceIn(0, MAX_PAGES), tail.earlierMessages.coerceAtLeast(0))
            }
            return tail.lines
        }
        return buildList {
            repeat(tail.earlierPages) { page ->
                val part = store.read(name(id, page), codec)
                // A damaged early page must never cause the surviving tail to be rewritten as a new session.
                if (part?.id != id || part.scope != scope || part.lines.size != PAGE) return load(id, scope, true)
                addAll(part.lines)
                written[name(id, page)] = part.lines.hashCode()
            }
            addAll(tail.lines)
        }
    }

    fun save(id: String, scope: SessionScope, lines: List<ChatLine>): Int? {
        if (id in mismatched) return null
        val start = starts[id]?.takeIf { it.firstId == lines.firstOrNull()?.id }
        var pages = start?.pages?.coerceIn(0, MAX_PAGES) ?: 0
        var messages = start?.messages?.coerceAtLeast(0) ?: 0
        var offset = 0
        while ((scope == SessionScope.MAIN || scope.isolated) && lines.size - offset >= 2 * PAGE) {
            if (pages >= MAX_PAGES) return null
            val part = lines.subList(offset, offset + PAGE)
            val file = name(id, pages)
            val hash = part.hashCode()
            if (written[file] != hash) {
                if (!store.write(file, codec, SessionTranscript(id, scope, part))) return null
                written[file] = hash
            }
            offset += PAGE
            pages++
            messages = saturatingAdd(messages, part.messages())
        }
        val recent = lines.subList(offset, lines.size)
        if (!store.write(name(id), codec, SessionTranscript(id, scope, recent, pages, messages))) return null
        return saturatingAdd(messages, recent.messages())
    }

    private fun saturatingAdd(a: Int, b: Int): Int {
        val sum = a.coerceAtLeast(0).toLong() + b.coerceAtLeast(0).toLong()
        return sum.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    private fun List<ChatLine>.messages() = count { it.kind == ChatLineKind.TEXT && it.text.isNotBlank() }

    fun contains(id: String, scope: SessionScope, text: String): Boolean {
        val tail = store.read(name(id), codec) ?: return false
        if (tail.id != id || tail.scope != scope || tail.earlierPages !in 0..MAX_PAGES) return false
        fun matches(part: SessionTranscript?) = part?.id == id && part.scope == scope &&
            part.lines.any { it.text.contains(text, true) }
        if (matches(tail)) return true
        for (page in (tail.earlierPages.coerceIn(0, MAX_PAGES) - 1) downTo 0) {
            if (matches(store.read(name(id, page), codec))) return true
        }
        return false
    }

    fun delete(id: String): Boolean {
        val prefix = name(id) + "_page_"
        val folder = store.fileFor(name(id)).parentFile ?: return false
        val pages = folder.listFiles { _, file -> file.startsWith(prefix) } ?: return false
        for (file in pages) {
            if (!file.delete()) return false
        }
        starts.remove(id)
        mismatched.remove(id)
        written.keys.removeAll { it.startsWith(prefix) }
        return store.delete(name(id)).also { if (it) store.thumbnails.clear(id) }
    }

    companion object {
        private const val PAGE = 80
        private const val MAX_PAGES = 100_000
    }
}
