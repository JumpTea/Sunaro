// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import io.sunaro.app.uiString
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import io.sunaro.app.R
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.core.profile.ProfileLanguage
import io.sunaro.app.core.profile.ProfileSurface
import io.sunaro.app.core.profile.UserProfileStore
import io.sunaro.app.core.profile.ProfileSaveResult
import io.sunaro.app.core.profile.ProfileSchedulePreset
import io.sunaro.app.core.profile.ProfileStyle
import io.sunaro.app.core.profile.UserProfileBase
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.panels.ToggleRow
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.rememberActionHaptic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ProfileBaseEditor(store: UserProfileStore, onDismiss: () -> Unit) {
    val profile by store.state.collectAsStateWithLifecycle()
    val unreadable by store.unreadable.collectAsStateWithLifecycle()
    val openingGeneration = remember(store) { profile.generation }
    UserProfileBaseSheet(profile, unreadable,
        onSave = { store.save(it, expectedGeneration = openingGeneration) },
        onClear = { store.clear(expectedGeneration = openingGeneration) },
        onDismiss = onDismiss)
}

@Composable
internal fun ProfileEntitySwitch(
    store: UserProfileStore, surface: ProfileSurface, name: String, id: String, fingerprint: String
) {
    val profile by store.state.collectAsStateWithLifecycle()
    val policy = profile.sharePolicy
    val enabled = when (surface) {
        ProfileSurface.NATIVE_EXTRA -> policy.nativeExtra
        ProfileSurface.CHARACTER_CARD -> policy.characterCard
        else -> return
    }
    if (!profile.enabled || !enabled) return
    val snapshot = profile
    val included = policy.allows(surface, id, fingerprint)
    val scope = rememberCoroutineScope()
    var busy by remember(id, fingerprint) { mutableStateOf(false) }
    var error by remember(id, fingerprint) { mutableStateOf(false) }
    if (fingerprint.isBlank()) {
        Text(stringResource(R.string.ui_user_profile_base_section_sharing_stopped_cannot_verify_model), style = MaterialTheme.typography.bodySmall)
        return
    }
    ToggleRow(label = uiString(R.string.ui_user_profile_base_section_share_profile, name), checked = included,
        subtitle = uiString(R.string.ui_user_profile_base_section_text_chats_only_reauthorize_after),
        onCheckedChange = { checked ->
            if (!busy) {
                busy = true
                scope.launch {
                    try {
                        val updated = policy.withEntity(surface, id, fingerprint, checked)
                        error = withContext(Dispatchers.IO) {
                            store.save(snapshot.copy(sharePolicy = updated)) !is ProfileSaveResult.Saved
                        }
                    } finally { busy = false }
                }
            }
        })
    if (error) Text(stringResource(R.string.ui_user_profile_base_section_access_unchanged_check_profile_settings), color = MaterialTheme.colorScheme.error)
}

@Composable
internal fun UserProfileBaseSection(
    profile: UserProfileBase,
    unreadable: Boolean,
    onOpenEditor: () -> Unit,
    modifier: Modifier = Modifier
) {
    val unavailable = unreadable || !profile.isStructurallyValid()
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column(
            modifier = Modifier.padding(SunaroSpace.md),
            verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
        ) {
            Text(
                uiString(R.string.ui_user_profile_base_section_shared_profile),
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                when {
                    unavailable -> uiString(R.string.ui_user_profile_base_section_local_profile_unreadable_sharing_stopped)
                    !profile.enabled -> uiString(R.string.ui_user_profile_base_section_off_stores_only_preferences_you)
                    !profile.hasContent() -> uiString(R.string.ui_user_profile_base_section_name_language_style_schedule_are)
                    else -> profile.populatedFields().joinToString(" · ") { (k, v) -> "$k：$v" }
                },
                style = MaterialTheme.typography.bodySmall,
                color = if (unavailable) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (!unavailable && profile.enabled && profile.hasContent() && profile.activeSurfaceLabels().isNotEmpty()) {
                Text(
                    uiString(R.string.ui_user_profile_base_section_shared, profile.activeSurfaceLabels().joinToString("、")),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    uiString(R.string.ui_user_profile_base_section_text_chats_only_reconfirm_after),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedButton(onClick = onOpenEditor) {
                Text(if (unavailable) uiString(R.string.ui_user_profile_base_section_clear_damaged_profile) else uiString(R.string.ui_user_profile_base_section_edit_shared_profile))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UserProfileBaseSheet(
    current: UserProfileBase,
    unreadable: Boolean,
    onSave: (UserProfileBase) -> ProfileSaveResult,
    onClear: () -> Boolean,
    onDismiss: () -> Unit
) {
    val tap = rememberActionHaptic()
    val scope = rememberCoroutineScope()
    val unavailable = unreadable || !current.isStructurallyValid()
    // A concurrent clear must never rebase an old draft onto the new version.
    var draft by remember {
        mutableStateOf(if (unavailable) UserProfileBase(generation = current.generation) else current)
    }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val stale = draft.generation != current.generation

    fun saveDraft() {
        if (saving || unavailable || stale) return
        tap()
        val submitted = draft
        saving = true
        errorMessage = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { onSave(submitted) }
            saving = false
            when (result) {
                is ProfileSaveResult.Saved -> onDismiss()
                is ProfileSaveResult.Invalid -> errorMessage = result.issues.firstOrNull()?.message
                is ProfileSaveResult.Failed -> errorMessage = result.message
            }
        }
    }

    SunaroSheet(
        title = uiString(R.string.ui_user_profile_base_section_shared_profile),
        onDismiss = onDismiss,
        dismissible = !saving,
        stableHeight = true,
        footer = {
            Column(verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                errorMessage?.let { message ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.errorContainer
                    ) {
                        Text(
                            message,
                            modifier = Modifier.padding(SunaroSpace.sm),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)
                ) {
                    OutlinedButton(
                        onClick = { tap(); confirmClear = true },
                        enabled = !saving && !stale,
                        modifier = Modifier.weight(1.5f)
                    ) {
                        Text(stringResource(R.string.ui_user_profile_base_section_clear_shared_profile))
                    }
                    Button(
                        onClick = ::saveDraft,
                        enabled = !unavailable && !saving && !stale,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(stringResource(R.string.ui_user_profile_base_section_save))
                    }
                }
            }
        }
    ) {
        if (saving || stale || unavailable) {
            Text(
                when {
                    saving -> uiString(R.string.ui_user_profile_base_section_updating_profile)
                    stale -> uiString(R.string.ui_user_profile_base_section_profile_updated_cleared_close_reopen)
                    else -> uiString(R.string.ui_user_profile_base_section_local_profile_unreadable_sharing_stopped_2)
                },
                color = if (saving) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error
            )
            return@SunaroSheet
        }
        Text(
            uiString(R.string.ui_user_profile_base_section_only_you_fill_locally_encrypted),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        ToggleRow(
            label = uiString(R.string.ui_user_profile_base_section_enable_shared_profile),
            checked = draft.enabled,
            onCheckedChange = { draft = draft.copy(enabled = it) },
            subtitle = uiString(R.string.ui_user_profile_base_section_when_off_no_assistant_receives)
        )

        OutlinedTextField(
            value = draft.preferredName,
            onValueChange = {
                draft = draft.copy(preferredName = it)
                errorMessage = null
            },
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = uiString(R.string.ui_user_profile_base_section_preferred_name) },
            singleLine = true,
            label = { Text(uiString(R.string.ui_user_profile_base_section_name_up_characters, UserProfileBase.MAX_PREFERRED_NAME)) }
        )

        Text(stringResource(R.string.ui_user_profile_base_section_preferred_language), style = MaterialTheme.typography.labelLarge)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs),
            verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
        ) {
            ProfileLanguage.entries.forEach { lang ->
                FilterChip(
                    selected = draft.language == lang,
                    onClick = { draft = draft.copy(language = lang) },
                    label = { Text(lang.label) }
                )
            }
        }

        Text(stringResource(R.string.ui_user_profile_base_section_writing_style), style = MaterialTheme.typography.labelLarge)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs),
            verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
        ) {
            ProfileStyle.entries.forEach { style ->
                FilterChip(
                    selected = draft.expressionStyle == style,
                    onClick = { draft = draft.copy(expressionStyle = style) },
                    label = { Text(style.label) }
                )
            }
        }

        OutlinedTextField(
            value = draft.expressionNote,
            onValueChange = {
                draft = draft.copy(expressionNote = it)
                errorMessage = null
            },
            modifier = Modifier.fillMaxWidth(),
            minLines = 1,
            maxLines = 3,
            label = { Text(uiString(R.string.ui_user_profile_base_section_style_details_up_characters, UserProfileBase.MAX_EXPRESSION_NOTE)) }
        )

        Text(stringResource(R.string.ui_user_profile_base_section_daily_schedule), style = MaterialTheme.typography.labelLarge)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs),
            verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
        ) {
            ProfileSchedulePreset.entries.forEach { preset ->
                FilterChip(
                    selected = draft.schedulePreset == preset,
                    onClick = { draft = draft.copy(schedulePreset = preset) },
                    label = { Text(preset.label) }
                )
            }
        }

        val zone = remember { java.time.ZoneId.systemDefault().id }
        if (zone in remember { java.time.ZoneId.getAvailableZoneIds() }) {
            ToggleRow(
                label = stringResource(R.string.ui_cap_timezone, draft.timeZoneId.ifBlank { zone }),
                checked = draft.timeZoneId.isNotBlank(),
                onCheckedChange = { draft = draft.copy(timeZoneId = if (it) zone else "") }
            )
        }
        OutlinedTextField(
            value = draft.routineNote,
            onValueChange = {
                draft = draft.copy(routineNote = it)
                errorMessage = null
            },
            modifier = Modifier.fillMaxWidth(),
            minLines = 1,
            maxLines = 3,
            label = { Text(uiString(R.string.ui_user_profile_base_section_schedule_details_up_characters, UserProfileBase.MAX_ROUTINE_NOTE)) }
        )

        OutlinedTextField(
            value = draft.roleHint,
            onValueChange = {
                draft = draft.copy(roleHint = it)
                errorMessage = null
            },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text(uiString(R.string.ui_user_profile_base_section_background_up_characters, UserProfileBase.MAX_ROLE_HINT)) }
        )

        HorizontalDivider()
        Text(stringResource(R.string.ui_user_profile_base_section_sharing_controls), style = MaterialTheme.typography.titleMedium)
        Text(
            uiString(R.string.ui_user_profile_base_section_off_by_default_separate_ais),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        val policy = draft.sharePolicy
        ToggleRow(
            label = uiString(R.string.ui_native_profile_options_default_ai),
            checked = policy.homeDefault,
            onCheckedChange = { draft = draft.copy(sharePolicy = policy.copy(homeDefault = it)) }
        )
        ToggleRow(
            label = uiString(R.string.ui_user_profile_base_section_nim_personal_agent),
            checked = policy.nim,
            onCheckedChange = { draft = draft.copy(sharePolicy = policy.copy(nim = it)) }
        )
        ToggleRow(
            label = uiString(R.string.ui_user_profile_base_section_big_fish),
            checked = policy.whale,
            onCheckedChange = { draft = draft.copy(sharePolicy = policy.copy(whale = it)) }
        )
        ToggleRow(
            label = uiString(R.string.ui_user_profile_base_section_separate_ais),
            checked = policy.nativeExtra,
            onCheckedChange = { draft = draft.copy(sharePolicy = policy.copy(nativeExtra = it)) },
            subtitle = uiString(R.string.ui_user_profile_base_section_off_by_default_choose_each)
        )
        ToggleRow(
            label = uiString(R.string.ui_user_profile_base_section_imported_characters),
            checked = policy.characterCard,
            onCheckedChange = { draft = draft.copy(sharePolicy = policy.copy(characterCard = it)) },
            subtitle = uiString(R.string.ui_user_profile_base_section_off_by_default_choose_each_2)
        )
    }

    if (confirmClear && !stale && !saving) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(stringResource(R.string.ui_user_profile_base_section_clear_shared_profile)) },
            text = { Text(stringResource(R.string.ui_user_profile_base_section_deletes_local_profile_grants_future)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        tap()
                        confirmClear = false
                        saving = true
                        errorMessage = null
                        scope.launch {
                            val cleared = withContext(Dispatchers.IO) { onClear() }
                            saving = false
                            if (cleared) onDismiss() else errorMessage = uiString(R.string.ui_user_profile_base_section_could_not_clear_reopen_retry)
                        }
                    }
                ) {
                    Text(stringResource(R.string.setup_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) {
                    Text(stringResource(R.string.setup_cancel))
                }
            }
        )
    }
}
