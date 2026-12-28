// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.sunaro.app.R
import io.sunaro.app.core.evolution.LongTermFact
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.profile.ProfileSurface
import io.sunaro.app.core.profile.UserProfileBase
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.panels.ToggleRow
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MemoryPanel(
    service: LetterBox,
    actual: PartnerMemory,
    grant: LetterAccess,
    target: LetterTarget?,
    facts: List<LongTermFact>,
    sharing: Boolean,
    settings: () -> Unit,
    profileBase: UserProfileBase = UserProfileBase(),
    onEditProfileBase: (() -> Unit)? = null,
    onExportReport: ((String) -> Boolean)? = null,
    behavior: (@Composable () -> Unit)? = null,
    close: () -> Unit
) {
    val book = actual.takeIf { it.active(grant) } ?: PartnerMemory()
    val scope = rememberCoroutineScope()
    val tap = io.sunaro.app.ui.theme.rememberActionHaptic()
    var failed by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var editor by remember(grant.cloudSince, grant.destination) { mutableStateOf<NimMemory?>(null) }
    var adding by remember(grant.cloudSince, grant.destination) { mutableStateOf(false) }
    var choose by remember(grant, sharing) { mutableStateOf(false) }
    var clearing by remember(grant, actual) { mutableStateOf(false) }
    var showAudit by remember(grant, actual) { mutableStateOf(false) }
    var auditExportNote by remember { mutableStateOf<String?>(null) }
    var undo by remember(grant, sharing) { mutableStateOf<Pair<PartnerMemory, PartnerMemory>?>(null) }
    LaunchedEffect(actual) { if (undo?.second != actual) undo = null }
    fun change(reversible: Boolean = false, action: (PartnerMemory) -> PartnerMemory?) {
        if (saving) return
        val previous = if (actual.active(grant)) actual else PartnerMemory(grant.cloudSince, grant.destination)
        val next = action(previous)
        if (next == null) {
            failed = true
            return
        }
        saving = true
        scope.launch {
            try {
                failed = !service.updateMemory(actual, grant) { next }
                if (!failed) {
                    undo = if (reversible && previous != next) previous to next else null
                    editor = null
                    adding = false
                }
            } finally { saving = false }
        }
    }
    SunaroSheet(stringResource(R.string.nim_memories), close, stableHeight = true) {
        if (!adding && editor == null) behavior?.invoke()
        if (onEditProfileBase != null) {
            ProfileBaseProvenanceCard(profileBase, grant.enabled && grant.cloudSince > 0 &&
                grant.destination.isNotBlank() && target?.id == grant.destination, onEditProfileBase)
            HorizontalDivider()
            Text(stringResource(R.string.ui_memory_panel_private_nim_memory), style = MaterialTheme.typography.titleMedium)
        }
        if (!grant.enabled || target == null || target.id != grant.destination || grant.cloudSince <= 0) {
            Text(stringResource(R.string.nim_memory_setup))
            Text(NimMemoryAudit.BOUNDARY_NOTE, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(settings) { Text(stringResource(R.string.mail_settings)) }
            return@SunaroSheet
        }
        Text(stringResource(R.string.nim_memory_info, target.label), style = MaterialTheme.typography.bodySmall)
        Text(NimMemoryAudit.BOUNDARY_NOTE, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (failed) Text(stringResource(R.string.nim_memory_failed), color = MaterialTheme.colorScheme.error)
        if (adding || editor != null) {
            val original = editor
            var text by remember(original) { mutableStateOf(original?.text.orEmpty()) }
            var scopeChoice by remember(original) { mutableStateOf(original?.resolvedScope() ?: MemoryTaskScope.GENERAL) }
            var scopeTouched by remember(original) { mutableStateOf(original != null) }
            val stale = original != null && original !in book.suggestions && original !in book.saved
            val replaced = remember(text, book, original) { book.conflicts(text, original) }
            OutlinedTextField(text, {
                if (it.length <= 160) {
                    text = it
                    if (!scopeTouched) scopeChoice = MemoryTaskScope.infer(it)
                }
            }, Modifier.fillMaxWidth(),
                minLines = 2, maxLines = 5, label = { Text(stringResource(R.string.nim_memory_text)) })
            Text(stringResource(R.string.ui_memory_panel_task_scope), style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                MemoryTaskScope.entries.forEach { item ->
                    FilterChip(
                        selected = scopeChoice == item,
                        onClick = { scopeChoice = item; scopeTouched = true },
                        label = { Text(item.label) }
                    )
                }
            }
            if (stale) Text(stringResource(R.string.nim_memory_stale), color = MaterialTheme.colorScheme.error)
            else if (replaced.isNotEmpty()) {
                Text(stringResource(R.string.nim_memory_replace_info))
                replaced.forEach { Text(it.text) }
            }
            Button({
                tap()
                change(reversible = true) {
                    it.store(text, System.currentTimeMillis(), original, replaced, scopeChoice.key)
                }
            }, enabled = text.isNotBlank() && !saving && !stale) {
                Text(stringResource(if (replaced.isEmpty()) R.string.nim_memory_save else R.string.nim_memory_replace))
            }
            TextButton({ tap(); adding = false; editor = null; failed = false }, enabled = !saving) {
                Text(stringResource(R.string.setup_cancel))
            }
            return@SunaroSheet
        }
        undo?.takeIf { it.second == actual }?.let { (previous, _) ->
            OutlinedButton({ tap(); change { previous } }, enabled = !saving) {
                Text(stringResource(R.string.nim_memory_undo))
            }
        }
        ToggleRow(stringResource(R.string.nim_memory_use), book.enabled, { on -> change { it.copy(enabled = on) } },
            subtitle = stringResource(R.string.nim_memory_use_info))
        ToggleRow(stringResource(R.string.nim_memory_learn), book.learning, { on ->
            change { it.copy(learning = on, suggestions = emptyList()) }
        }, subtitle = stringResource(R.string.nim_memory_learn_info))
        if (book.suggestions.isNotEmpty()) {
            Text(stringResource(R.string.nim_memory_pending), style = MaterialTheme.typography.titleMedium)
            for (entry in book.suggestions) MemoryRow(
                entry.text,
                uiString(R.string.ui_memory_panel_source_used, entry.resolvedSource().label, entry.resolvedScope().label),
                R.string.nim_memory_check,
                { editor = entry },
                R.string.nim_memory_ignore
            ) { change(reversible = true) { it.copy(suggestions = it.suggestions - entry) } }
        }
        Text(stringResource(R.string.nim_memory_count, book.saved.size + book.links.size),
            style = MaterialTheme.typography.titleMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
            OutlinedButton({ adding = true }, enabled = book.saved.size + book.links.size < 16) {
                Text(stringResource(R.string.nim_memory_add))
            }
            OutlinedButton({ tap(); auditExportNote = null; showAudit = true }) {
                Text(stringResource(R.string.ui_memory_panel_privacy_check_export))
            }
        }
        book.saved.forEach { entry ->
            MemoryRow(
                if (entry.suggested) stringResource(R.string.nim_memory_learned, entry.text) else entry.text,
                uiString(R.string.ui_memory_panel_source_used, entry.resolvedSource().label, entry.resolvedScope().label),
                R.string.nim_memory_edit,
                { editor = entry },
                R.string.nim_memory_forget
            ) {
                change(reversible = true) { it.copy(saved = it.saved - entry) }
            }
        }
        Text(stringResource(R.string.nim_memory_shared), style = MaterialTheme.typography.titleMedium)
        if (!sharing) Text(stringResource(R.string.nim_memory_off))
        else {
            ToggleRow(stringResource(R.string.nim_memory_auto_share), book.shareHome, { on ->
                change { it.copy(shareHome = on) }
            }, subtitle = stringResource(R.string.nim_memory_link_info))
            ToggleRow(uiString(R.string.ui_memory_panel_use_confirmed_preferences_home), book.shareWithHome, { on ->
                change { it.copy(shareWithHome = on) }
            }, subtitle = uiString(R.string.ui_memory_panel_only_general_preferences_you_add))
            if (book.shareHome || book.shareWithHome || book.links.isNotEmpty()) {
                OutlinedButton(
                    onClick = { tap(); change(reversible = true) { it.revokeAllSharing() } },
                    enabled = !saving
                ) { Text(stringResource(R.string.ui_memory_panel_revoke_all_sharing)) }
            }
            if (book.shareHome) {
                OutlinedButton({ choose = !choose }) { Text(stringResource(R.string.nim_memory_preview, facts.size)) }
                if (choose) facts.forEach { fact ->
                    Text(fact.summary)
                    Text(
                        uiString(R.string.ui_memory_panel_source_used, NimMemoryAudit.factOriginLabel(fact), MemoryTaskScope.infer(fact.summary).label),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                book.linked(facts).forEach { (key, fact) ->
                    Text(fact.summary)
                    Text(
                        uiString(R.string.ui_memory_panel_source_used, NimMemoryAudit.factOriginLabel(fact), MemoryTaskScope.infer(fact.summary).label),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    TextButton({ tap(); change { it.copy(links = it.links - key) } }) { Text(stringResource(R.string.nim_memory_unlink)) }
                }
                OutlinedButton({ choose = !choose }) { Text(stringResource(R.string.nim_memory_pick)) }
                if (choose) {
                    val available = facts.filter { MemoryLink.of(it) !in book.links }
                    if (available.isEmpty()) Text(stringResource(R.string.nim_memory_no_facts))
                    available.forEach { fact ->
                        Text(fact.summary)
                        Text(
                            uiString(R.string.ui_memory_panel_source_used, NimMemoryAudit.factOriginLabel(fact), MemoryTaskScope.infer(fact.summary).label),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton({ tap(); change { it.copy(links = it.links + MemoryLink.of(fact)) } },
                            enabled = !saving && book.saved.size + book.links.size < 16) {
                            Text(stringResource(R.string.nim_memory_link))
                        }
                    }
                }
            }
        }
        TextButton({ clearing = true }) { Text(stringResource(R.string.nim_memory_reset)) }
    }
    if (clearing) AlertDialog(onDismissRequest = { clearing = false },
        title = { Text(stringResource(R.string.nim_memory_reset)) },
        text = { Text(stringResource(R.string.nim_memory_reset_info)) },
        confirmButton = { TextButton({
            tap()
            clearing = false
            change { PartnerMemory(it.since, it.destination, enabled = false) }
        }) { Text(stringResource(R.string.setup_confirm)) } },
        dismissButton = { TextButton({ clearing = false }) { Text(stringResource(R.string.setup_cancel)) } })
    if (showAudit) {
        val report = remember(book, grant, facts, sharing, profileBase) {
            MemoryPrivacyAudit.diagnose(book, grant, facts, sharing, WorkGuidance(), profileBase)
        }
        val audit = remember(book, grant, facts, sharing, profileBase) {
            NimMemoryAudit.inspect(book, grant, facts, sharing, WorkGuidance(), profileBase = profileBase)
        }
        AlertDialog(
            onDismissRequest = { showAudit = false },
            title = { Text(stringResource(R.string.ui_memory_panel_memory_privacy_check_export)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                    Text(
                        if (report.healthy) uiString(R.string.ui_memory_panel_no_sensitive_data_found)
                        else uiString(R.string.ui_memory_panel_items_review, report.findings.size),
                        style = MaterialTheme.typography.titleSmall,
                        color = if (report.healthy) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                    )
                    Text(
                        uiString(R.string.ui_memory_panel_manual_learned_confirmed_shared_home, report.manualCount, report.learnedCount, report.sharedCount),
                        style = MaterialTheme.typography.bodySmall
                    )
                    report.findings.take(4).forEach { finding ->
                        Text("• ${finding.location}：${finding.detail}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error)
                    }
                    val nonEmptyScopes = MemoryTaskScope.entries.filter { (report.scopeCounts[it] ?: 0) > 0 }
                    if (nonEmptyScopes.isNotEmpty()) {
                        Text(stringResource(R.string.ui_memory_panel_clear_by_task_undo_available), style = MaterialTheme.typography.labelMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                            nonEmptyScopes.forEach { scopeItem ->
                                val count = report.scopeCounts[scopeItem] ?: 0
                                TextButton({
                                    tap()
                                    showAudit = false
                                    change(reversible = true) { it.clearByScope(scopeItem) }
                                }) { Text(uiString(R.string.ui_memory_panel_clear, scopeItem.label, count)) }
                            }
                        }
                    }
                    if (report.learnedCount > 0) {
                        TextButton({
                            tap()
                            showAudit = false
                            change(reversible = true) { it.clearByOrigin(learnedOnly = true) }
                        }) { Text(stringResource(R.string.ui_memory_panel_clear_learned_memories_only_undo)) }
                    }
                    auditExportNote?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
            },
            dismissButton = { TextButton({ showAudit = false }) { Text(stringResource(R.string.ui_connector_chat_cards_close)) } },
            confirmButton = {
                if (onExportReport != null) {
                    TextButton({
                        tap()
                        val md = MemoryPrivacyAudit.exportMarkdown(report, audit)
                        auditExportNote = if (onExportReport(md)) uiString(R.string.ui_memory_panel_redacted_report_saved_local_notebook)
                        else uiString(R.string.ui_memory_panel_export_failed_check_notebook)
                    }) { Text(stringResource(R.string.ui_memory_panel_export_notebook)) }
                }
            }
        )
    }
}

@Composable
private fun ProfileBaseProvenanceCard(profileBase: UserProfileBase, connected: Boolean, onEditProfileBase: () -> Unit) {
    val activeForNim = connected && profileBase.renderFor(ProfileSurface.NIM).isNotBlank()
    val fields = if (activeForNim) profileBase.populatedFields() else emptyList()
    Surface(
        Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(
            Modifier.padding(SunaroSpace.md),
            verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
        ) {
            Text(
                uiString(R.string.ui_memory_panel_shared_profile_across_assistants),
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                when {
                    !profileBase.enabled -> uiString(R.string.ui_memory_panel_off_basic_settings_are_shared)
                    !profileBase.hasContent() -> uiString(R.string.ui_memory_panel_enabled_no_profile_details_yet)
                    !activeForNim -> uiString(R.string.ui_memory_panel_enabled_but_private_from_nim)
                    else -> fields.joinToString(" · ") { (k, v) -> "$k：$v" }
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (activeForNim && profileBase.activeSurfaceLabels().isNotEmpty()) {
                Text(
                    uiString(R.string.ui_memory_panel_shared, profileBase.activeSurfaceLabels().joinToString("、")),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedButton(onClick = onEditProfileBase) {
                Text(stringResource(R.string.ui_memory_panel_edit_clear_profile))
            }
        }
    }
}

@Composable
private fun MemoryRow(text: String, meta: String, first: Int, edit: () -> Unit, second: Int, remove: () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.padding(SunaroSpace.md), verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
            Text(text)
            Text(meta, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row {
                TextButton(edit) { Text(stringResource(first)) }
                val forgetTap = io.sunaro.app.ui.theme.rememberActionHaptic()
                TextButton({ forgetTap(); remove() }) { Text(stringResource(second)) }
            }
        }
    }
}
