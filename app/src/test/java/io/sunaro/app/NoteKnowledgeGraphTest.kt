// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.notebook.NoteKnowledgeGraph
import io.sunaro.app.core.notebook.NoteRepository
import io.sunaro.app.core.store.JsonStore
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NoteKnowledgeGraphTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun extractsInlineTagsIgnoringHeadingsUrlsAndCodeFences() {
        val content = """
            # 大标题不是标签
            查看 https://example.com/page#anchor 了解细节
            本周推进 #产品 #release-2026
            ```kotlin
            // #ignored_in_code
            ```
        """.trimIndent()
        assertEquals(setOf("产品", "release-2026"), NoteKnowledgeGraph.extractTags(content))
    }

    @Test fun resolvesBacklinksTagSearchAndOfflineBundleExport() {
        val repo = NoteRepository(JsonStore(temp.root))
        val secret = "sk-" + "a1B2c3D4e5F6g7H8i9J0k1L2m3N4"
        val idA = checkNotNull(repo.importReviewed("架构方案", "核心设计 #架构 密钥 $secret"))
        repo.importReviewed("开发周报", "本周已评审 [[架构方案]] 并跟进 #周报")

        val backlinks = NoteKnowledgeGraph.backlinks(repo, "架构方案", excludeId = idA)
        assertEquals(1, backlinks.size)
        assertEquals("开发周报", backlinks.first().title)

        val tagged = NoteKnowledgeGraph.fullTextSearch(repo, "", tagFilter = "#架构")
        assertEquals(listOf("架构方案"), tagged.map { it.meta.title })

        val qHits = NoteKnowledgeGraph.fullTextSearch(repo, "评审方案")
        assertTrue(qHits.any { it.meta.title == "开发周报" })

        val redactedBundle = NoteKnowledgeGraph.exportMarkdownBundle(repo, redactSensitive = true)
        assertTrue(redactedBundle.contains("架构方案"))
        assertTrue(redactedBundle.contains("[[架构方案]]"))
        assertFalse(secret in redactedBundle)
    }
}
