// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.notebook

import java.util.UUID

class PolishNotebookSkill : NotebookSkill {
    override val id: String = "note.polish"
    override val title: String = "润色"
    override val description: String = "自然润色文字表达并保留原意，输出可一键预览替换的建议。"
    override val defaultPrompt: String = "请帮我润色当前笔记，使其更自然流畅并保留原意。"

    override fun matches(ctx: NotebookSkillContext): Boolean =
        ctx.userPrompt.contains("润色") || ctx.userPrompt.contains("修饰")

    override suspend fun prepare(ctx: NotebookSkillContext): NotebookSkillResult =
        NotebookSkillResult(extraSystemContext = "【写作技能：文本润色】请保留作者原意与语气，提升流畅度与可读性。")
}

class FormatNotebookSkill : NotebookSkill {
    override val id: String = "note.format"
    override val title: String = "排版"
    override val description: String = "整理标题层级、要点列表与段落留白为清晰 Markdown。"
    override val defaultPrompt: String = "请帮我把当前笔记整理成清晰的 Markdown 结构排版。"

    override fun matches(ctx: NotebookSkillContext): Boolean =
        ctx.userPrompt.contains("排版") || ctx.userPrompt.contains("整理结构") || ctx.userPrompt.contains("markdown", ignoreCase = true)

    override suspend fun prepare(ctx: NotebookSkillContext): NotebookSkillResult =
        NotebookSkillResult(extraSystemContext = "【写作技能：Markdown 结构排版】请合理使用小标题、无序列表和段落分隔。")
}

class RewriteNotebookSkill : NotebookSkill {
    override val id: String = "note.rewrite"
    override val title: String = "改写"
    override val description: String = "以更凝练高级的文风重新组织当前笔记。"
    override val defaultPrompt: String = "请帮我换一种更凝练高级的表达方式改写当前笔记。"

    override fun matches(ctx: NotebookSkillContext): Boolean =
        ctx.userPrompt.contains("改写") || ctx.userPrompt.contains("重写")

    override suspend fun prepare(ctx: NotebookSkillContext): NotebookSkillResult =
        NotebookSkillResult(extraSystemContext = "【写作技能：凝练改写】请去除冗余修饰，提炼出更有质感与节奏感的表达。")
}

class ContinueNotebookSkill : NotebookSkill {
    override val id: String = "note.continue"
    override val title: String = "续写"
    override val description: String = "顺着当前笔记的思路、情感与行文风格继续往下写。"
    override val defaultPrompt: String = "请顺着当前笔记的思路和语气继续往下续写。"

    override fun matches(ctx: NotebookSkillContext): Boolean =
        ctx.userPrompt.contains("续写") || ctx.userPrompt.contains("接着写")

    override suspend fun prepare(ctx: NotebookSkillContext): NotebookSkillResult =
        NotebookSkillResult(extraSystemContext = "【写作技能：顺势续写】请保持一致的视角与叙事节奏，自然延展后续内容。")
}

class ChecklistNotebookSkill : NotebookSkill {
    override val id: String = "note.checklist"
    override val title: String = "提取待办"
    override val description: String = "从杂乱记录中提炼可执行事项为 Markdown 任务清单。"
    override val defaultPrompt: String = "请从当前笔记中提取所有可执行事项，整理成 `- [ ]` 待办清单。"

    override fun matches(ctx: NotebookSkillContext): Boolean =
        ctx.userPrompt.contains("待办") || ctx.userPrompt.contains("清单") ||
            ctx.userPrompt.contains("未完成") || ctx.userPrompt.contains("todo", ignoreCase = true)

    override suspend fun prepare(ctx: NotebookSkillContext): NotebookSkillResult =
        NotebookSkillResult(
            extraSystemContext = "【写作技能：提取待办清单】请将可执行事项整理为标准的 `- [ ] 事项` Markdown 任务清单，放入 `<note_draft>` 标签。"
        )
}

class SummaryOutlineNotebookSkill : NotebookSkill {
    override val id: String = "note.summary"
    override val title: String = "摘要大纲"
    override val description: String = "生成一句话核心总结与分层要点大纲，适合快速回顾长笔记。"
    override val defaultPrompt: String = "请为当前笔记提炼一句话核心摘要和结构化要点大纲。"

    override fun matches(ctx: NotebookSkillContext): Boolean =
        ctx.userPrompt.contains("摘要") || ctx.userPrompt.contains("大纲") || ctx.userPrompt.contains("总结") ||
            ctx.userPrompt.contains("提取重点") || ctx.userPrompt.contains("提炼要点")

    override suspend fun prepare(ctx: NotebookSkillContext): NotebookSkillResult =
        NotebookSkillResult(
            extraSystemContext = "【写作技能：摘要与大纲】请先给出简洁的一句话总结，再列出分点大纲，放入 `<note_draft>` 标签。"
        )
}

/**
 * Pure local 0-Token skill: counts chars, lines, headings, checklist items,
 * and cleans trailing spaces / excessive blank lines safely via preview card.
 */
class LocalCleanStatsNotebookSkill : NotebookSkill {
    override val id: String = "note.local_clean"
    override val title: String = "字数与规整"
    override val description: String = "纯本地离线统计字数与待办，一键清理多余空行与行尾空格。"
    override val defaultPrompt: String = "统计字数并规整空行"
    override val isLocalOnly: Boolean = true

    override fun matches(ctx: NotebookSkillContext): Boolean =
        ctx.userPrompt.contains("字数") || ctx.userPrompt.contains("规整") ||
            Regex("(?:清理|清除|去掉|删除|整理)(?:一下)?(?:多余的?)?空行").containsMatchIn(ctx.userPrompt)

    override suspend fun prepare(ctx: NotebookSkillContext): NotebookSkillResult {
        val raw = ctx.doc.content
        val charCount = raw.count { !it.isWhitespace() }
        val lines = if (raw.isEmpty()) emptyList() else raw.lines()
        var headingCount = 0
        var todoOpen = 0
        var todoDone = 0
        LocalNotebook.forEachLine(lines) { line, literal ->
            if (!literal) {
                val trimmed = line.trimStart()
                if (trimmed.startsWith("#")) headingCount++
                if (trimmed.startsWith("- [ ]")) todoOpen++
                if (trimmed.startsWith("- [x]", ignoreCase = true)) todoDone++
            }
        }

        val cleaned = LocalNotebook.clean(lines)

        val hasDiff = raw.isNotBlank() && cleaned != raw
        val statsMsg = buildString {
            append("本篇共 $charCount 字 · ${lines.size} 行")
            if (headingCount > 0) append(" · $headingCount 节")
            if (todoOpen + todoDone > 0) append(" · 待办 $todoOpen/${todoOpen + todoDone}")
            append(if (hasDiff) "（已生成空白规整预览）" else "（排版已整洁）")
        }

        val proposal = if (hasDiff) {
            NoteEditProposal(
                id = UUID.randomUUID().toString(),
                actionLabel = title,
                suggestedText = cleaned,
                targetNoteId = ctx.doc.id,
                targetUpdatedAt = ctx.doc.updatedAt,
                local = true
            )
        } else {
            null
        }

        return NotebookSkillResult(localProposal = proposal, localNotice = statsMsg)
    }
}
