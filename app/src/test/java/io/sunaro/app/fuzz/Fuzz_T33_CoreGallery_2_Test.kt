// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.fuzz

import io.sunaro.app.core.gallery.GalleryAccess
import io.sunaro.app.core.gallery.GalleryAction
import io.sunaro.app.core.gallery.GalleryIndexStore
import io.sunaro.app.core.gallery.GallerySkill
import io.sunaro.app.core.gallery.GallerySkillContext
import io.sunaro.app.core.gallery.GallerySkillRegistry
import io.sunaro.app.core.gallery.GallerySkillResult
import io.sunaro.app.core.gallery.GalleryStoryDraft
import io.sunaro.app.core.gallery.MediaItem
import io.sunaro.app.core.gallery.MediaKind
import io.sunaro.app.core.gallery.MediaVisionEntry
import io.sunaro.app.core.gallery.MediaVisionIndex
import io.sunaro.app.core.gallery.galleryReply
import io.sunaro.app.core.store.JsonStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID
import kotlin.random.Random

/**
 * Cycle 1 fuzz suite for T33_CoreGallery_2:
 * core/gallery slice 2 (GalleryAgent, GalleryIndexStore, skills).
 *
 * Pure-JVM targets exercised here:
 *  - GalleryVision.kt : galleryReply / STORY protocol parser
 *  - GallerySkill.kt  : GallerySkillRegistry / GallerySkillResult
 *  - GalleryIndexStore.kt (with a temp-dir JsonStore)
 *  - direct pure models: MediaVisionIndex.current / GalleryAccess
 *
 * Android-framework-bound slices (GalleryReplies.kt, MediaSampler.kt,
 * MediaStoreRepository.kt, GalleryVision.indexOne) are covered by the
 * static audit in T33_CoreGallery_2.md and the [staticAuditMarker] guard.
 */
class Fuzz_T33_CoreGallery_2_Test {

    // ---------------------------------------------------------------------
    // Shared fuzz helpers
    // ---------------------------------------------------------------------

    private class Violations {
        var count: Int = 0
            private set
        private val samples = mutableListOf<String>()

        fun check(condition: Boolean, message: () -> String) {
            if (!condition) {
                count++
                if (samples.size < 5) samples.add(message())
            }
        }

        fun failIfAny(label: String) {
            if (count > 0) {
                fail("$label: $count violation(s). First samples: ${samples.joinToString(" | ")}")
            }
        }
    }

    private class StubSkill(
        override val id: String,
        override val title: String,
        private val matcher: (GallerySkillContext) -> Boolean = { false }
    ) : GallerySkill {
        override fun matches(ctx: GallerySkillContext): Boolean = matcher(ctx)

        override suspend fun prepare(ctx: GallerySkillContext): GallerySkillResult =
            GallerySkillResult(
                action = GalleryAction.HELP,
                extraSystemContext = id,
                checked = id.length
            )
    }

    private fun wellFormedUtf16(s: String): Boolean {
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c.isHighSurrogate() -> {
                    if (i + 1 >= s.length || !s[i + 1].isLowSurrogate()) return false
                    i += 2
                }
                c.isLowSurrogate() -> return false
                else -> i++
            }
        }
        return true
    }

    private fun escape(input: String, max: Int = 180): String {
        val sb = StringBuilder()
        for (ch in input) {
            if (sb.length >= max) {
                sb.append("...")
                break
            }
            when {
                ch == '\u0000' -> sb.append("\\0")
                ch == '\n' -> sb.append("\\n")
                ch == '\r' -> sb.append("\\r")
                ch == '\t' -> sb.append("\\t")
                ch.code < 0x20 || ch.code == 0x7f ->
                    sb.append("\\u").append(ch.code.toString(16).padStart(4, '0'))
                ch.isHighSurrogate() || ch.isLowSurrogate() ->
                    sb.append(String.format("\\u%04x", ch.code))
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private val rawFragments = listOf(
        "", " ", "\u0000", "\n", "\r\n", "\t", "<", ">", "\"", "'", "\\",
        "</memory_story>", "<memory_story>", "<MEMORY_STORY>", "</MEMORY_STORY>",
        "<memory_story title=\"T\">", "<Memory_Story title=\"标题\">",
        "相册", "📷", "\uD83D\uDE00", "\uD83D", "\uDE00", "\uD800", "\uDC00",
        "שלום", "العربية", "\u202E", "\u001B[31m", "\u007F",
        "<world_action>", "</world_action>", "<WORLD_ACTION>", "</WORLD_ACTION>",
        "<gallery_filter>", "</gallery_filter>", "<GALLERY_FILTER>",
        "<note_draft>", "</note_draft>", "<NOTE_DRAFT>",
        "title=\"", "title='", "title=\"\"", " title=\"x\"", "a=", "/", "=",
        "a".repeat(70), "x".repeat(64), "{\"kind\":\"IMAGE\"}", "../", "file:///etc/passwd"
    )

    private val wellFormedFragments = listOf(
        "", " ", "\u0000", "\n", "\r\n", "\t", "<", ">", "\"", "'", "\\",
        "相册", "📷", "\uD83D\uDE00", "שלום", "العربية", "\u202E",
        "\u001B[31m", "\u007F", "../", "a".repeat(40)
    )

    private fun Random.nextFrom(list: List<String>): String = list[nextInt(list.size)]

    private fun Random.randomString(
        fragments: List<String>,
        maxFragments: Int = 8
    ): String {
        val sb = StringBuilder()
        val n = nextInt(1, maxFragments + 1)
        repeat(n) { sb.append(nextFrom(fragments)) }
        if (nextInt(12) == 0) sb.append("x".repeat(nextInt(100, 1500)))
        return sb.toString()
    }

    private fun Random.randomStoryTitle(): String {
        val titleFragments = listOf(
            "", "  ", "T", "标题", "📷", "\uD83D", "\uDE00", "\uD800", "\uDC00",
            "\u0000", "\u0007", "\n", "\r\n", "\"", "'", "<", ">", "&",
            "\u202E", "العربية", "a".repeat(63), "a".repeat(64), "a".repeat(65),
            "a".repeat(63) + "\uD83D\uDE00", "\uD83D\uDE00".repeat(40)
        )
        val sb = StringBuilder()
        repeat(nextInt(0, 4)) { sb.append(titleFragments[nextInt(titleFragments.size)]) }
        return sb.toString()
    }

    private fun Random.randomStoryInput(): String {
        val title = randomStoryTitle()
        val body = randomString(rawFragments, 5)
        return when (nextInt(10)) {
            0 -> "<memory_story>$body</memory_story>"
            1 -> "<memory_story title=\"$title\">$body</memory_story>"
            2 -> "<MEMORY_STORY TITLE=\"$title\">$body</MEMORY_STORY>"
            3 -> "<memory_story title='$title'>$body</memory_story>"
            4 -> "<memory_story title=\"$title\" extra=\"1\">$body</memory_story>"
            5 -> "<memory_story title=\"$title\">$body"
            6 -> "<world_action>x</world_action><memory_story title=\"$title\">$body</memory_story>"
            7 -> "<memory_story title=\"$title\"><memory_story>$body</memory_story></memory_story>"
            8 -> "<memory_story   title=\"$title\"   >$body</memory_story>"
            else -> randomString(rawFragments, 10)
        }
    }

    private fun randomEdgeLong(rnd: Random): Long = when (rnd.nextInt(8)) {
        0 -> Long.MIN_VALUE
        1 -> Long.MAX_VALUE
        2 -> 0L
        3 -> -1L
        4 -> 1L
        5 -> Long.MIN_VALUE + 1
        6 -> Long.MAX_VALUE - 1
        else -> rnd.nextLong()
    }

    private fun randomEdgeInt(rnd: Random): Int = when (rnd.nextInt(7)) {
        0 -> Int.MIN_VALUE
        1 -> Int.MAX_VALUE
        2 -> 0
        3 -> -1
        4 -> 1
        5 -> Int.MIN_VALUE + 1
        else -> rnd.nextInt()
    }

    private fun randomItem(rnd: Random, id: Long = randomEdgeLong(rnd)): MediaItem {
        val kind = MediaKind.entries[rnd.nextInt(MediaKind.entries.size)]
        return MediaItem(
            id = id,
            contentUri = listOf(
                "content://media/external/images/media/$id",
                "../..//\u0000",
                "",
                "file:///etc/passwd",
                "content://media/external/video/media/$id?x=1"
            )[rnd.nextInt(5)],
            displayName = rnd.randomString(wellFormedFragments, 3),
            bucketName = rnd.randomString(wellFormedFragments, 3),
            mimeType = listOf(
                "image/jpeg", "video/mp4", "", "text/plain; charset=utf-8", "image/../../x"
            )[rnd.nextInt(5)],
            kind = kind,
            dateModifiedSec = randomEdgeLong(rnd),
            durationMs = randomEdgeLong(rnd),
            width = randomEdgeInt(rnd),
            height = randomEdgeInt(rnd),
            orientationDeg = randomEdgeInt(rnd),
            sizeBytes = randomEdgeLong(rnd)
        )
    }

    private fun randomContext(rnd: Random): GallerySkillContext {
        val selected = List(rnd.nextInt(0, 4)) { randomItem(rnd) }
        val all = selected + List(rnd.nextInt(0, 3)) { randomItem(rnd) }
        val index = buildMap {
            all.forEach { item ->
                if (rnd.nextBoolean()) {
                    put(
                        item.id,
                        MediaVisionEntry(
                            mediaId = item.id,
                            caption = rnd.randomString(wellFormedFragments, 3),
                            tags = List(rnd.nextInt(0, 4)) { rnd.randomString(wellFormedFragments, 2) },
                            mood = rnd.randomString(wellFormedFragments, 2),
                            indexedAt = randomEdgeLong(rnd),
                            mediaKind = item.kind,
                            modifiedSec = item.dateModifiedSec,
                            mediaSize = item.sizeBytes
                        )
                    )
                }
            }
        }
        return GallerySkillContext(
            prompt = rnd.randomString(rawFragments, 6),
            selectedItems = selected,
            allItems = all,
            indexMap = index
        )
    }

    private fun randomEntry(
        rnd: Random,
        id: Long,
        indexedAtOverride: Long? = null
    ): MediaVisionEntry = MediaVisionEntry(
        mediaId = id,
        caption = rnd.randomString(wellFormedFragments, 5),
        tags = List(rnd.nextInt(0, 8)) { rnd.randomString(wellFormedFragments, 2) },
        mood = rnd.randomString(wellFormedFragments, 3),
        indexedAt = indexedAtOverride ?: randomEdgeLong(rnd),
        mediaKind = if (rnd.nextBoolean()) MediaKind.IMAGE else MediaKind.VIDEO,
        modifiedSec = if (rnd.nextInt(5) == 0) null else randomEdgeLong(rnd),
        mediaSize = if (rnd.nextInt(5) == 0) null else randomEdgeLong(rnd)
    )

    private fun randomCase(rnd: Random, s: String): String =
        s.map { ch ->
            if (rnd.nextBoolean()) ch.uppercaseChar() else ch.lowercaseChar()
        }.joinToString("")

    private val actionTagRegex = Regex(
        "</?(memory_story|gallery_filter|note_draft|world_action)(?=>|\\s|$)",
        RegexOption.IGNORE_CASE
    )

    // ---------------------------------------------------------------------
    // 1. galleryReply story extraction invariants (400 rounds)
    // ---------------------------------------------------------------------

    @Test
    fun fuzz_galleryReply_storyExtractionInvariants() {
        val rnd = Random(0x7331L)
        val violations = Violations()
        val actions = GalleryAction.entries

        repeat(400) { round ->
            val action = actions[rnd.nextInt(actions.size)]
            val raw = rnd.randomStoryInput()
            val drafts = mutableListOf<GalleryStoryDraft>()
            val outcome = try {
                galleryReply(action, raw) { drafts.add(it) }
            } catch (t: Throwable) {
                violations.check(false) {
                    "round=$round action=$action uncaught ${t::class.qualifiedName}: ${t.message} " +
                        "raw=${escape(raw)}"
                }
                return@repeat
            }

            violations.check(outcome.cleanedText.isNotBlank()) {
                "round=$round action=$action blank output for raw=${escape(raw)}"
            }

            if (action != GalleryAction.STORY) {
                violations.check(drafts.isEmpty()) {
                    "round=$round non-STORY action=$action saved draft title=${escape(drafts.firstOrNull()?.title.orEmpty())}"
                }
            } else if (drafts.isNotEmpty()) {
                violations.check(drafts.size == 1) {
                    "round=$round draft saved ${drafts.size} times for raw=${escape(raw)}"
                }
                val draft = drafts.first()
                violations.check(outcome.cleanedText == "${draft.title}\n\n${draft.content}") {
                    "round=$round output/draft mismatch out=${escape(outcome.cleanedText)} " +
                        "title=${escape(draft.title)} content=${escape(draft.content)}"
                }
                violations.check(draft.title.isNotBlank()) {
                    "round=$round blank draft title for raw=${escape(raw)}"
                }
                violations.check(draft.title.length <= 64) {
                    "round=$round draft title length=${draft.title.length} > 64"
                }
                violations.check(draft.content.isNotBlank()) {
                    "round=$round blank draft content for raw=${escape(raw)}"
                }
                val uuidOk = runCatching { UUID.fromString(draft.id) }.isSuccess
                violations.check(uuidOk) {
                    "round=$round draft id is not a UUID: ${escape(draft.id)}"
                }
            }
        }

        violations.failIfAny("galleryReply story extraction fuzz")
    }

    // ---------------------------------------------------------------------
    // 2. Surrogate-pair boundary in title take(64) (exposes real defect)
    // ---------------------------------------------------------------------

    @Test
    fun fuzz_galleryReply_storyTitleTake64MustNotSplitSurrogatePairs() {
        val rnd = Random(0x7332L)
        val violations = Violations()

        fun verifyWellFormedTitle(title: String, label: String) {
            // Only this helper is used with well-formed UTF-16 input titles.
            val raw = "<memory_story title=\"$title\">body</memory_story>"
            val drafts = mutableListOf<GalleryStoryDraft>()
            val outcome = try {
                galleryReply(GalleryAction.STORY, raw) { drafts.add(it) }
            } catch (t: Throwable) {
                violations.check(false) { "$label threw ${t::class.qualifiedName}: ${t.message}" }
                return
            }
            if (drafts.size != 1) {
                violations.check(false) { "$label expected 1 draft but got ${drafts.size}" }
                return
            }
            val draft = drafts.single()
            violations.check(wellFormedUtf16(draft.title)) {
                "$label draft.title has unpaired surrogate after take(64): " +
                    "len=${draft.title.length} title=${escape(draft.title)}"
            }
            violations.check(wellFormedUtf16(outcome.cleanedText)) {
                "$label cleanedText has unpaired surrogate: ${escape(outcome.cleanedText)}"
            }
            violations.check(outcome.cleanedText == "${draft.title}\n\n${draft.content}") {
                "$label output/draft mismatch"
            }
        }

        // Deterministic reproducer: 63 ASCII + 1 emoji (2 UTF-16 units) -> take(64) splits the pair.
        verifyWellFormedTitle("a".repeat(63) + "\uD83D\uDE00", "fixed-63a-emoji")

        repeat(250) { round ->
            val sb = StringBuilder()
            val targetLen = rnd.nextInt(60, 73)
            while (sb.length < targetLen) {
                if (rnd.nextBoolean()) sb.append('a') else sb.append("\uD83D\uDE00")
            }
            val title = sb.toString()
            if (!wellFormedUtf16(title)) {
                violations.check(false) { "round=$round generator produced malformed title" }
            } else {
                verifyWellFormedTitle(title, "round=$round")
            }
        }

        violations.failIfAny("galleryReply title surrogate boundary fuzz")
    }

    // ---------------------------------------------------------------------
    // 3. Case-insensitive STORY parser vs case-sensitive mask (exposes defect)
    // ---------------------------------------------------------------------

    @Test
    fun fuzz_galleryReply_actionTagsMustNotLeakToDisplay() {
        val rnd = Random(0x7333L)
        val violations = Violations()
        val tasks = GalleryAction.entries

        val fixedSeeds = listOf(
            "<MEMORY_STORY></MEMORY_STORY>",
            "<Memory_Story title=\"T\">   </Memory_Story>",
            "<GALLERY_FILTER>{\"kind\":\"IMAGE\"}</GALLERY_FILTER>",
            "<NOTE_DRAFT>secret</NOTE_DRAFT>",
            "<WORLD_ACTION>wave</WORLD_ACTION>"
        )
        val tagNames = listOf("memory_story", "gallery_filter", "note_draft", "world_action")

        fun invokeAndCheck(label: String, task: GalleryAction, raw: String) {
            val outcome = try {
                galleryReply(task, raw) {}
            } catch (t: Throwable) {
                violations.check(false) {
                    "$label task=$task threw ${t::class.qualifiedName}: ${t.message} raw=${escape(raw)}"
                }
                return
            }
            violations.check(!actionTagRegex.containsMatchIn(outcome.cleanedText)) {
                "$label task=$task leaked protocol tag: raw=${escape(raw)} out=${escape(outcome.cleanedText)}"
            }
        }

        for (seed in fixedSeeds) {
            for (task in tasks) invokeAndCheck("fixed", task, seed)
        }

        repeat(250) { round ->
            val name = randomCase(rnd, tagNames[rnd.nextInt(tagNames.size)])
            val upper = name.uppercase()
            val body = if (rnd.nextBoolean()) "   \u0000 \n" else "plain-${rnd.nextInt(100)}"
            val raw = when (rnd.nextInt(4)) {
                0 -> "<$upper>$body</$upper>"
                1 -> "<$name>$body</$name>"
                2 -> "<$upper title=\"T\">$body</$upper>"
                else -> "<$name title=\"T\">$body</$name>"
            }
            val task = tasks[rnd.nextInt(tasks.size)]
            invokeAndCheck("round=$round", task, raw)
        }

        violations.failIfAny("galleryReply action tag masking fuzz")
    }

    // ---------------------------------------------------------------------
    // 4. memory_story smuggled inside another masked action block
    // ---------------------------------------------------------------------

    @Test
    fun fuzz_galleryReply_nestedStoryInsideMaskedActionMustNotSaveDraft() {
        val rnd = Random(0x7334L)
        val violations = Violations()
        val blockNames = listOf("world_action", "note_draft", "gallery_filter")

        repeat(250) { round ->
            val block = randomCase(rnd, blockNames[rnd.nextInt(blockNames.size)])
            val title = "T$round"
            val body = "storyBody$round"
            val story = "<memory_story title=\"$title\">$body</memory_story>"
            val nested = rnd.nextBoolean()
            val raw = if (nested) {
                "<$block>prefix $story suffix</$block>"
            } else {
                "<$block>prefix</$block> $story"
            }
            val drafts = mutableListOf<GalleryStoryDraft>()
            val outcome = try {
                galleryReply(GalleryAction.STORY, raw) { drafts.add(it) }
            } catch (t: Throwable) {
                violations.check(false) {
                    "round=$round threw ${t::class.qualifiedName}: ${t.message} raw=${escape(raw)}"
                }
                return@repeat
            }

            if (nested) {
                violations.check(drafts.isEmpty()) {
                    "round=$round nested memory_story inside <$block> saved a draft: " +
                        "title=${escape(drafts.firstOrNull()?.title.orEmpty())} raw=${escape(raw)}"
                }
                violations.check(!outcome.cleanedText.contains(body)) {
                    "round=$round nested story body leaked to display: ${escape(outcome.cleanedText)}"
                }
            } else {
                violations.check(drafts.size == 1) {
                    "round=$round sibling memory_story did not save exactly one draft: size=${drafts.size}"
                }
            }
        }

        violations.failIfAny("galleryReply nested action tag fuzz")
    }

    // ---------------------------------------------------------------------
    // 5. Final non-STORY prose ending in a '<...' prefix is truncated
    // ---------------------------------------------------------------------

    @Test
    fun fuzz_galleryReply_nonStoryPlainProseShouldNotBeTruncated() {
        val rnd = Random(0x7335L)
        val violations = Violations()
        val prefixes = listOf(
            "<", "<w", "<wo", "<wor", "<world", "<world_action",
            "<n", "<no", "<note", "<note_draft",
            "<g", "<ga", "<gallery_filter",
            "<m", "<me", "<memory", "<memory_story",
            "<memory_story title=\"x"
        )
        val nonStoryTasks = GalleryAction.entries.filter { it != GalleryAction.STORY }
        val prosePieces = listOf(
            "今天心情不错", "hello world", "line1\nline2", "emoji 📷", "RTL العربية",
            "a < b", "1 < 2 and 3 > 2", "括号 < 不是标签", "  leading"
        )

        repeat(300) { round ->
            val prefix = prosePieces[rnd.nextInt(prosePieces.size)]
            val suffix = prefixes[rnd.nextInt(prefixes.size)]
            val raw = prefix + suffix
            val task = nonStoryTasks[rnd.nextInt(nonStoryTasks.size)]
            val outcome = try {
                galleryReply(task, raw) {}
            } catch (t: Throwable) {
                violations.check(false) {
                    "round=$round threw ${t::class.qualifiedName}: ${t.message} raw=${escape(raw)}"
                }
                return@repeat
            }
            violations.check(outcome.cleanedText == raw.trim()) {
                "round=$round task=$task dropped trailing prose: raw=${escape(raw)} " +
                    "out=${escape(outcome.cleanedText)}"
            }
        }

        violations.failIfAny("galleryReply trailing partial tag fuzz")
    }

    // ---------------------------------------------------------------------
    // 6. GallerySkillRegistry ordering + empty registry crash + prepare
    // ---------------------------------------------------------------------

    @Test
    fun fuzz_gallerySkillRegistry_andSkillContract() = runTest {
        val rnd = Random(0x7336L)
        val violations = Violations()

        // 6a. Empty registry resolve must not crash; fuzz 200 contexts.
        val emptyRegistry = GallerySkillRegistry(emptyList())
        repeat(200) { round ->
            val ctx = randomContext(rnd)
            val thrown = runCatching { emptyRegistry.resolve(ctx) }.exceptionOrNull()
            violations.check(thrown == null) {
                "empty registry resolve round=$round threw " +
                    "${thrown?.let { it::class.qualifiedName }}: ${thrown?.message}"
            }
            violations.check(emptyRegistry.all().isEmpty()) {
                "empty registry all() not empty"
            }
        }

        // 6b. Non-empty registry register/resolve/all invariants, 300 rounds.
        fun matcher(): (GallerySkillContext) -> Boolean = when (rnd.nextInt(3)) {
            0 -> { _ -> true }
            1 -> { ctx -> ctx.prompt.isNotEmpty() && (ctx.prompt.hashCode() and 1) == 0 }
            else -> { _ -> false }
        }

        val initial = (0 until 4).map { StubSkill("id-$it", "Title $it", matcher()) }
        val registry = GallerySkillRegistry(initial)
        val expected = initial.toMutableList()

        val idPool = listOf(
            "id-0", "id-1", "id-2", "id-3", "new", "", "a\u0000b",
            "x".repeat(120), "相册", "🖼", "\uD83D", "\u202E", "id-0"
        )

        repeat(300) { round ->
            if (rnd.nextBoolean()) {
                val id = idPool[rnd.nextInt(idPool.size)]
                val skill = StubSkill(id, "title-$round", matcher())
                registry.register(skill)
                expected.removeAll { it.id == id }
                expected.add(0, skill)
            } else {
                val ctx = randomContext(rnd)
                val resolved = try {
                    registry.resolve(ctx)
                } catch (t: Throwable) {
                    violations.check(false) {
                        "round=$round resolve threw ${t::class.qualifiedName}: ${t.message}"
                    }
                    return@repeat
                }
                val expectedSkill = expected.firstOrNull { it.matches(ctx) } ?: expected.last()
                violations.check(resolved === expectedSkill) {
                    "round=$round resolve picked ${resolved.id} but expected ${expectedSkill.id}"
                }
                val prepared = resolved.prepare(ctx)
                violations.check(prepared.action == GalleryAction.HELP) {
                    "round=$round prepare action=${prepared.action}"
                }
                violations.check(prepared.groups == prepared.clusters.size) {
                    "round=$round groups=${prepared.groups} != clusters.size=${prepared.clusters.size}"
                }
                val item = ctx.selectedItems.firstOrNull()
                if (item != null) {
                    violations.check(ctx.signature(item) == null) {
                        "round=$round default signature lambda must return null"
                    }
                }
            }

            val ids = registry.all().map { it.id }
            violations.check(ids == expected.map { it.id }) {
                "round=$round all() order mismatch ids=$ids expected=${expected.map { it.id }}"
            }
            violations.check(ids.distinct().size == ids.size) {
                "round=$round duplicate ids after register: $ids"
            }
        }

        violations.failIfAny("GallerySkillRegistry fuzz")
    }

    // ---------------------------------------------------------------------
    // 7. GalleryIndexStore bounded/persistent/failure + corrupt JSON fuzz
    // ---------------------------------------------------------------------

    @Test
    fun fuzz_galleryIndexStore_boundedPersistenceAndCorruption() {
        val rnd = Random(0x7337L)
        val violations = Violations()
        val maxEntries = 1000
        val root = Files.createTempDirectory("fuzz_t33_gallery_").toFile()

        try {
            val dir = File(root, "data").apply { mkdirs() }
            var index = GalleryIndexStore(JsonStore(dir))
            var model = LinkedHashMap<Long, MediaVisionEntry>()

            fun mirrorPut(entry: MediaVisionEntry): Boolean {
                val merged = LinkedHashMap(model)
                merged[entry.mediaId] = entry
                val bounded = if (merged.size > maxEntries) {
                    val next = LinkedHashMap<Long, MediaVisionEntry>()
                    merged.entries
                        .withIndex()
                        .sortedWith { a, b ->
                            val byTime = b.value.value.indexedAt.compareTo(a.value.value.indexedAt)
                            when {
                                byTime != 0 -> byTime
                                a.value.key == entry.mediaId -> -1
                                b.value.key == entry.mediaId -> 1
                                else -> a.index.compareTo(b.index)
                            }
                        }
                        .take(maxEntries)
                        .forEach { next[it.value.key] = it.value.value }
                    next
                } else {
                    merged
                }
                // GalleryIndexStore.put returns false (and leaves state unchanged) if capacity eviction drops the entry.
                if (entry.mediaId !in bounded) return false
                model = bounded
                return true
            }

            fun verify(label: String) {
                val cur = index.index.value
                violations.check(cur.entries.size <= maxEntries) {
                    "$label entries.size=${cur.entries.size} > $maxEntries"
                }
                violations.check(cur.entries == model) {
                    "$label entries mismatch store=${cur.entries.size} model=${model.size}"
                }
                violations.check(cur.entries.keys.toList() == model.keys.toList()) {
                    "$label entry order mismatch"
                }
                for ((id, entry) in model) {
                    violations.check(index.get(id) == entry) {
                        "$label get($id) mismatch"
                    }
                }
            }

            // 7a. 350 random operations mixing put/clear/reload/get.
            repeat(350) { round ->
                when (rnd.nextInt(100)) {
                    in 0..64 -> {
                        val id = when (rnd.nextInt(8)) {
                            0 -> Long.MIN_VALUE
                            1 -> Long.MAX_VALUE
                            2 -> -1L
                            3 -> 0L
                            4 -> 1L
                            else -> rnd.nextLong(-20L, 20L)
                        }
                        val entry = randomEntry(rnd, id)
                        val ok = index.put(entry)
                        val expectedOk = mirrorPut(entry)
                        violations.check(ok && expectedOk) {
                            "round=$round put failed for id=$id ok=$ok expected=$expectedOk"
                        }
                        verify("round=$round")
                    }
                    in 65..69 -> {
                        val ok = index.clear()
                        violations.check(ok) { "round=$round clear failed" }
                        model.clear()
                        verify("round=$round-after-clear")
                    }
                    in 70..79 -> {
                        val reloaded = GalleryIndexStore(JsonStore(dir))
                        violations.check(reloaded.index.value.entries == model) {
                            "round=$round reload mismatch reloaded=${reloaded.index.value.entries.size} model=${model.size}"
                        }
                        index = reloaded
                        verify("round=$round-after-reload")
                    }
                    else -> {
                        val id = rnd.nextLong()
                        violations.check(index.get(id) == model[id]) {
                            "round=$round get(randomId=$id) mismatch"
                        }
                    }
                }
            }

            // 7b. Force overflow beyond MAX_ENTRIES (1050 unique ids, edge timestamps/ties).
            index.clear()
            model.clear()
            val allInserted = LinkedHashMap<Long, MediaVisionEntry>()
            val tieTimestamps = listOf(Long.MIN_VALUE, Long.MAX_VALUE, 0L, 1L, -1L, 1000L)
            repeat(1050) { i ->
                val id = 2_000_000L + i
                val ts = if (rnd.nextInt(3) == 0) {
                    tieTimestamps[rnd.nextInt(tieTimestamps.size)]
                } else {
                    rnd.nextLong()
                }
                val entry = randomEntry(rnd, id, indexedAtOverride = ts)
                allInserted[id] = entry
                val ok = index.put(entry)
                val expectedOk = mirrorPut(entry)
                violations.check(ok == expectedOk) {
                    "overflow put $i ok=$ok expected=$expectedOk id=$id ts=$ts"
                }
            }
            verify("overflow")
            val kept = index.index.value.entries
            violations.check(kept.size == maxEntries) {
                "overflow expected size=$maxEntries got=${kept.size}"
            }
            val minKept = kept.values.minOfOrNull { it.indexedAt }
            val dropped = allInserted.filterKeys { it !in kept }
            if (minKept != null) {
                violations.check(dropped.values.all { it.indexedAt <= minKept }) {
                    "overflow dropped an entry newer than min kept timestamp"
                }
            }

            // 7c. Corrupted persisted JSON/bytes fuzz: constructor must never escape.
            val corruptDir = File(root, "corrupt").apply { mkdirs() }
            val indexFile = File(corruptDir, "gallery_vision_index.json")
            val jsonFragments = listOf(
                "{", "}", "[", "]", "\"entries\"", ":", ",", "\"", "null", "true", "false",
                "NaN", "Infinity", "-Infinity", "-9223372036854775808", "9223372036854775808",
                "1e99999", "\"\\uD800\"", "\"\\uDC00\"", "\\u0000", "schema", "mediaId",
                "caption", "tags", "mood", "indexedAt", "mediaKind", "\u0000", " ", "x"
            )
            repeat(200) { round ->
                val text = buildString {
                    repeat(rnd.nextInt(1, 24)) {
                        append(jsonFragments[rnd.nextInt(jsonFragments.size)])
                    }
                    if (rnd.nextInt(8) == 0) append("{".repeat(rnd.nextInt(100, 2500)))
                    if (rnd.nextInt(12) == 0) append("\uD83D\uDE00".repeat(rnd.nextInt(1, 300)))
                }
                indexFile.writeText(text, Charsets.UTF_8)
                val thrown = runCatching { GalleryIndexStore(JsonStore(corruptDir)) }
                    .exceptionOrNull()
                violations.check(thrown == null) {
                    "corrupt round=$round threw ${thrown?.let { it::class.qualifiedName }}: " +
                        "${thrown?.message} text=${escape(text)}"
                }
                if (rnd.nextInt(10) == 0) {
                    // Also exercise raw invalid UTF-8 bytes.
                    val bytes = ByteArray(rnd.nextInt(1, 400)) { rnd.nextInt(256).toByte() }
                    indexFile.writeBytes(bytes)
                    val thrown2 = runCatching { GalleryIndexStore(JsonStore(corruptDir)) }
                        .exceptionOrNull()
                    violations.check(thrown2 == null) {
                        "invalid-utf8 round=$round threw ${thrown2?.let { it::class.qualifiedName }}"
                    }
                }
            }
            indexFile.writeText("{ definitely broken", Charsets.UTF_8)
            val recovered = GalleryIndexStore(JsonStore(corruptDir))
            val recoverEntry = randomEntry(rnd, 42L, indexedAtOverride = 1L)
            val recoveredOk = recovered.put(recoverEntry)
            violations.check(recoveredOk) {
                "recovery put after corrupt file returned false"
            }
            violations.check(recovered.get(42L) == recoverEntry) {
                "recovery get after corrupt file mismatch"
            }

            // 7d. Unwritable root (regular file): put/clear must fail cleanly.
            val blocker = File(root, "blocker").apply { writeText("not a directory") }
            val failing = GalleryIndexStore(JsonStore(blocker))
            val failEntry = randomEntry(rnd, 7L, indexedAtOverride = 7L)
            val failOk = failing.put(failEntry)
            violations.check(!failOk) {
                "put to unwritable root unexpectedly returned true"
            }
            violations.check(failing.index.value.entries.isEmpty()) {
                "failed put mutated in-memory index: ${failing.index.value.entries.size}"
            }
            val clearOk = failing.clear()
            violations.check(!clearOk) {
                "clear on unwritable root unexpectedly returned true"
            }
        } finally {
            root.deleteRecursively()
        }

        violations.failIfAny("GalleryIndexStore fuzz")
    }

    // ---------------------------------------------------------------------
    // 8. Static-audit marker + pure model invariants (Android-bound files)
    // ---------------------------------------------------------------------

    @Test
    fun staticAuditMarker() {
        // GalleryReplies.kt / MediaSampler.kt / MediaStoreRepository.kt require
        // android.content.Context, Bitmap, Uri, MediaStore, Log etc. They are
        // audited statically in T33_CoreGallery_2.md. Here we still fuzz the
        // pure models they share (MediaVisionIndex.current / GalleryAccess).
        val rnd = Random(0x7338L)
        val violations = Violations()

        repeat(250) { round ->
            val item = randomItem(rnd)
            val matching = MediaVisionEntry(
                mediaId = item.id,
                caption = rnd.randomString(wellFormedFragments, 3),
                tags = List(rnd.nextInt(0, 5)) { rnd.randomString(wellFormedFragments, 2) },
                mood = rnd.randomString(wellFormedFragments, 2),
                indexedAt = randomEdgeLong(rnd),
                mediaKind = item.kind,
                modifiedSec = item.dateModifiedSec,
                mediaSize = item.sizeBytes
            )
            val current = MediaVisionIndex(entries = mapOf(item.id to matching)).current(item)
            violations.check(current == matching) {
                "round=$round current() rejected fully matching entry id=${item.id}"
            }

            val otherKind = if (item.kind == MediaKind.IMAGE) MediaKind.VIDEO else MediaKind.IMAGE
            val broken = when (rnd.nextInt(4)) {
                0 -> matching.copy(mediaId = item.id + 1)
                1 -> matching.copy(mediaKind = otherKind)
                2 -> matching.copy(modifiedSec = matching.modifiedSec?.let { if (it == Long.MAX_VALUE) Long.MIN_VALUE else it + 1 })
                else -> matching.copy(mediaSize = matching.mediaSize?.let { if (it == Long.MAX_VALUE) Long.MIN_VALUE else it + 1 })
            }
            val rejected = MediaVisionIndex(entries = mapOf(item.id to broken)).current(item)
            violations.check(rejected == null) {
                "round=$round current() accepted mismatched entry: $broken"
            }

            if (item.id != Long.MIN_VALUE) {
                val keyMismatch = matching.copy(mediaId = item.id - 1)
                violations.check(
                    MediaVisionIndex(entries = mapOf(item.id to keyMismatch)).current(item) == null
                ) {
                    "round=$round current() accepted entry whose mediaId != map key"
                }
            }

            val access = GalleryAccess(
                images = rnd.nextBoolean(),
                videos = rnd.nextBoolean(),
                partial = rnd.nextBoolean()
            )
            violations.check(access.any == (access.images || access.videos || access.partial)) {
                "round=$round GalleryAccess.any mismatch"
            }
            violations.check(access.full == (access.images && access.videos)) {
                "round=$round GalleryAccess.full mismatch"
            }
            for (kind in MediaKind.entries) {
                val expectedAllows = access.partial ||
                    if (kind == MediaKind.IMAGE) access.images else access.videos
                violations.check(access.allows(kind) == expectedAllows) {
                    "round=$round GalleryAccess.allows($kind) mismatch for $access"
                }
            }
        }

        // Documented deterministic audit markers:
        //  - MediaVisionIndex schema default == 2
        //  - GalleryIndexStore MAX_ENTRIES == 1000 (verified via reflection-free overflow test above)
        assertEquals(2, MediaVisionIndex().schema)
        assertNull(MediaVisionIndex().current(MediaItem(1, "", "", "", "", MediaKind.IMAGE, 0)))
        assertNotNull(MediaVisionEntry(1))
        assertTrue(GalleryAccess(images = false, videos = false, partial = true).any)

        violations.failIfAny("staticAuditMarker pure model fuzz")
    }
}
