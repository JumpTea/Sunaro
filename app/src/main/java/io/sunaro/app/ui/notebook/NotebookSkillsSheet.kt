// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.notebook

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import io.sunaro.app.R
import io.sunaro.app.core.notebook.NotebookSkill
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.SunaroSpace

@Composable
internal fun NotebookSkillsSheet(
    skills: List<NotebookSkill>,
    localIds: Set<String>,
    localWriting: Boolean,
    onRunSkill: (NotebookSkill) -> Unit,
    onDismiss: () -> Unit,
    enabled: Boolean
) {
    val visuals = LocalSunaroVisuals.current
    val groups = remember(skills, localIds) { skills.partition { it.id in localIds } }
    SunaroSheet(
        title = stringResource(R.string.notebook_skills_sheet_title),
        onDismiss = onDismiss
    ) {
        for (group in listOf(groups.first, groups.second)) {
            if (group.isEmpty()) continue
            val local = group.first().id in localIds
            Text(
                stringResource(if (local) R.string.notebook_skill_badge_local else R.string.notebook_skill_badge_ai),
                Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium
            )
            if (!local) {
                Text(stringResource(if (localWriting) R.string.note_connect_hint else R.string.note_chat_hint), style = MaterialTheme.typography.bodyMedium,
                    color = visuals.muted)
            }
            group.forEach { skill ->
                Column(
                    Modifier.fillMaxWidth().clip(visuals.shapes.card)
                        .background(visuals.materials.chrome).padding(SunaroSpace.md),
                    verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(skill.displayTitle(local), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                        PillButton(
                            text = stringResource(R.string.notebook_skill_run), enabled = enabled && (local || !localWriting),
                            emphasized = local, haptic = true,
                            onClick = { onRunSkill(skill); onDismiss() }
                        )
                    }
                    Text(skill.displayDetails(local), style = MaterialTheme.typography.bodyMedium, color = visuals.muted)
                }
            }
        }
    }
}


@Composable
internal fun NotebookSkill.displayTitle(local: Boolean): String = when {
    !local || isLocalOnly -> title
    id == "note.summary" -> stringResource(R.string.note_extract_points)
    id == "note.checklist" -> stringResource(R.string.note_extract_tasks)
    id == "note.format" -> stringResource(R.string.note_clean_spaces)
    else -> title
}

@Composable
private fun NotebookSkill.displayDetails(local: Boolean): String = when {
    !local || isLocalOnly -> description
    id == "note.summary" -> stringResource(R.string.note_extract_points_hint)
    id == "note.checklist" -> stringResource(R.string.note_extract_tasks_hint)
    id == "note.format" -> stringResource(R.string.note_clean_spaces_hint)
    else -> description
}
