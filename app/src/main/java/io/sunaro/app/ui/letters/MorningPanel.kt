// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.compose.ui.res.stringResource
import android.Manifest
import android.app.TimePickerDialog
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.core.brief.humanizeCalendarName
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.mail.MailAccounts
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.panels.PreferenceIcons
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val morningDate get() = DateTimeFormatter.ofPattern(uiString(R.string.ui_errand_card_mmm_d_hh_mm), Locale.getDefault())
internal fun morningTime(time: Long?) = time?.takeIf { it > 0 }?.let {
    Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(morningDate)
} ?: uiString(R.string.ui_morning_panel_unchecked)
private fun minuteText(minute: Int) = String.format(Locale.ROOT, "%02d:%02d", minute / 60, minute % 60)
// AndroidBriefReader joins display name and account. Keep the grant and its identity unchanged.
private val BriefChoice.displayLabel: String
    get() {
        if (source.kind != BriefKind.CALENDAR) return label
        val account = label.substringAfter(" · ", "").trim()
        val name = humanizeCalendarName(label.substringBefore(" · "), account)
        return if (account.isBlank() || name == account) name else "$name · $account"
    }

private fun BriefDirectory.label(source: BriefSource): String = choices.firstOrNull { it.source == source }?.displayLabel
    ?: uiString(R.string.ui_morning_panel_unavailable, source.kind.label, source.key.take(6))

@Composable
internal fun MorningCard(state: BriefState, open: () -> Unit) {
    val now = System.currentTimeMillis()
    Surface(onClick = open, shape = SunaroRadius.Lg, color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(SunaroSpace.md), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.ui_connected_apps_morning_brief), style = MaterialTheme.typography.titleSmall)
            Text(buildList {
                if (state.checked > 0) add(uiString(R.string.ui_morning_panel_awaiting_review, morningTime(state.checked), state.pending(now).size))
                if (state.missing.isNotEmpty()) add(uiString(R.string.ui_morning_panel_sources_recheck, state.missing.size))
                if (state.needsReview(now)) add(uiString(R.string.ui_morning_panel_check_authorized_sources))
            }.joinToString("\n"), style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(R.string.ui_morning_panel_expand_morning_brief), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun BriefHint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
internal fun RoutineSources(briefs: LocalBriefings, state: BriefState, rule: NimRoutine, enabled: Boolean, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val original = state.scopes[rule.id]
    val eligible = state.grants.filterValues { grant -> rule.steps.any { it.kind == grant.source.kind.step && it.effectiveAutoRun } }
    var follow by remember(original, eligible) { mutableStateOf(original == null) }
    var keys by remember(original, eligible) { mutableStateOf(original ?: eligible.keys) }
    var directory by remember { mutableStateOf<BriefDirectory?>(null) }
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(briefs, eligible) { directory = briefs.refresh() }
    SunaroSheet(uiString(R.string.ui_connector_ecosystem_sheets_read_access), close, stableHeight = true) {
        Text(rule.title, style = MaterialTheme.typography.titleMedium)
        BriefHint(uiString(R.string.ui_morning_panel_applies_only_rule_following_brief))
        SourceToggle(uiString(R.string.ui_morning_panel_follow_morning_brief), follow, enabled && !busy) { follow = it }
        if (eligible.isEmpty()) BriefHint(uiString(R.string.ui_morning_panel_open_morning_brief_nim_apps))
        for ((key, grant) in eligible) {
            val label = directory?.label(grant.source) ?: uiString(R.string.ui_morning_panel_checking_sources)
            SourceToggle(label, follow || key in keys, enabled && !follow && !busy && directory != null) {
                keys = if (it) keys + key else keys - key
            }
        }
        if (!follow && keys.isEmpty()) BriefHint(uiString(R.string.ui_morning_panel_rule_will_skip_mail_calendars))
        if (!enabled) BriefHint(uiString(R.string.ui_morning_panel_resume_nim_at_level_1))
        if (failed) Text(stringResource(R.string.ui_morning_panel_scope_changed_review_again), color = MaterialTheme.colorScheme.error)
        Button({
            busy = true
            scope.launch {
                failed = !briefs.select(rule, if (follow) null else keys, state.grants)
                busy = false
                if (!failed) close()
            }
        }, enabled = enabled && !busy && directory != null) { Text(stringResource(R.string.ui_morning_panel_save_scope)) }
    }
}

@Composable
private fun SourceToggle(label: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled, Role.Checkbox, change),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Checkbox(checked, null, enabled = enabled)
        Text(label, Modifier.weight(1f))
    }
}

private data class ProposedSource(val choice: BriefChoice, val affected: Map<String, String>)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MorningPanel(
    service: LetterBox,
    briefs: LocalBriefings,
    access: LetterAccess,
    accounts: MailAccounts,
    clock: () -> Long = System::currentTimeMillis,
    close: () -> Unit
) {
    val state by briefs.state.collectAsStateWithLifecycle()
    val problem by briefs.problem.collectAsStateWithLifecycle()
    val box by service.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val enabled = !problem && !box.paused && box.pauseRevision >= 0 && effectiveRoutineTier(access) > 0
    var directory by remember { mutableStateOf<BriefDirectory?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var manage by remember { mutableStateOf(state.grants.isEmpty() || state.needsReview(clock())) }
    var settings by remember { mutableStateOf(false) }
    var proposed by remember(enabled, state.grants, state.scopes, box.routines) { mutableStateOf<ProposedSource?>(null) }
    var review by remember(enabled, box.pauseRevision) { mutableStateOf<VerifiedMorning?>(null) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var now by remember { mutableLongStateOf(clock()) }
    var foreground by remember { mutableStateOf(false) }
    var sessionGen by remember { mutableIntStateOf(0) }
    var page by remember(state.checked) { mutableIntStateOf(1) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) notice = uiString(R.string.ui_morning_panel_calendar_access_unavailable_you_can)
        reload++
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        foreground = true
        sessionGen++
        reload++
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        foreground = false
        sessionGen++
        review = null
        proposed = null
        directory = null
    }
    LaunchedEffect(foreground, reload, manage) {
        if (!foreground) return@LaunchedEffect
        now = clock()
        directory = briefs.refresh(picker = manage)
        while (true) { now = clock(); delay(1_000) }
    }
    fun perform(block: suspend () -> String) {
        if (busy) return
        busy = true
        notice = ""
        scope.launch {
            try { notice = block() } finally { busy = false; now = clock() }
        }
    }
    val verified = review
    LaunchedEffect(verified, enabled, foreground, state, now) {
        if (verified != null && (!enabled || !foreground || !verified.valid())) {
            review = null
        }
    }
    if (verified != null && enabled && foreground && verified.valid()) {
        MorningReview(briefs, service, accounts, verified, state, box.tasks, now) { result ->
            review = null
            notice = result
        }
        return
    }
    val pending = proposed
    if (pending != null && foreground) {
        val choice = pending.choice
        SunaroSheet(uiString(R.string.ui_morning_panel_allow_read_only_access), { if (!busy) proposed = null }, dismissible = !busy) {
            Text(choice.displayLabel, style = MaterialTheme.typography.titleMedium)
            val data = if (choice.source.kind == BriefKind.MAIL) uiString(R.string.ui_morning_panel_new_email_bodies_including_messages) else uiString(R.string.ui_morning_panel_meeting_details_availability)
            Text(uiString(R.string.ui_morning_panel_allow_nim_read_from_source, data))
            BriefHint(uiString(R.string.ui_morning_panel_checks_up_7_days_first))
            Text(stringResource(R.string.ui_morning_panel_routines_that_include_new_sources), style = MaterialTheme.typography.titleSmall)
            if (pending.affected.isEmpty()) BriefHint(uiString(R.string.ui_morning_panel_no_rules_affected))
            pending.affected.values.forEach { Text("• $it") }
            BriefHint(uiString(R.string.ui_morning_panel_manual_selections_stay_unchanged_grant))
            Button({ perform {
                val saved = briefs.authorize(choice.source, pending.affected)
                proposed = null
                reload++
                if (saved) uiString(R.string.ui_morning_panel_read_only_access_granted) else uiString(R.string.ui_morning_panel_sources_rules_changed_review_again)
            } }, enabled = enabled && !busy) { Text(stringResource(R.string.ui_morning_panel_confirm_read_only_access)) }
            TextButton({ proposed = null }, enabled = !busy) { Text(stringResource(R.string.ui_morning_panel_not_now)) }
        }
        return
    }
    SunaroSheet(uiString(R.string.ui_connected_apps_morning_brief), close, stableHeight = true) {
        if (problem) {
            Text(stringResource(R.string.ui_morning_panel_cannot_safely_read_brief_automatic), color = MaterialTheme.colorScheme.error)
            var confirm by remember { mutableStateOf(false) }
            if (!confirm) OutlinedButton({ confirm = true }) { Text(stringResource(R.string.ui_morning_panel_clear_brief_permissions)) }
            else Button({ perform { if (withContext(Dispatchers.IO) { briefs.clear() }) uiString(R.string.ui_morning_panel_cleared) else uiString(R.string.ui_morning_panel_could_not_clear_check_local) } }) {
                Text(stringResource(R.string.ui_morning_panel_confirm_clearing_brief_permissions))
            }
            if (notice.isNotBlank()) Text(notice)
            return@SunaroSheet
        }
        if (!enabled) Text(if (box.paused) uiString(R.string.ui_morning_panel_nim_paused_you_can_still) else uiString(R.string.ui_morning_panel_select_level_1_2_morning))
        val book = directory
        val waiting = state.pending(now).sortedByDescending { it.important }
        val missing = state.missing.size
        if (book != null) {
            Text(when {
                state.grants.isEmpty() -> uiString(R.string.ui_morning_panel_start_mailbox_calendar)
                state.checked == 0L -> uiString(R.string.ui_morning_panel_sources_selected_unchecked, state.grants.size)
                else -> uiString(R.string.ui_morning_panel_awaiting_review_2, waiting.size, morningTime(state.checked))
            }, style = MaterialTheme.typography.titleMedium)
            if (missing > 0) BriefHint(uiString(R.string.ui_morning_panel_sources_incomplete_previous_results_may, missing))
            if (state.needsReview(now)) BriefHint(uiString(R.string.ui_morning_panel_some_grants_are_30_days))
        } else BriefHint(uiString(R.string.ui_morning_panel_checking_access))
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (notice.isNotBlank()) Text(notice, color = MaterialTheme.colorScheme.primary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.grants.isNotEmpty()) Button({ perform {
                val completed = briefs.scan()
                uiString(R.string.ui_morning_panel_checked_sources_full, completed.size)
            } }, enabled = enabled && !busy && book != null) { Text(stringResource(R.string.ui_morning_panel_check_now)) }
            if (missing > 0) OutlinedButton({ perform {
                briefs.scan(retry = true)
                if (briefs.state.value.missing.isEmpty()) uiString(R.string.ui_morning_panel_rechecked) else uiString(R.string.ui_morning_panel_some_sources_still_need_checking)
            } }, enabled = enabled && !busy) { Text(stringResource(R.string.ui_morning_panel_recheck_missing_sources)) }
            OutlinedButton({ manage = !manage }) {
                SunaroIcon(if (manage) SunaroIcons.ChevronDown else SunaroIcons.Link, null, size = 16.dp)
                Spacer(Modifier.width(6.dp))
                Text(if (manage) uiString(R.string.ui_morning_panel_hide_sources) else uiString(R.string.ui_morning_panel_manage_sources))
            }
            FilledTonalButton({ settings = !settings }) {
                SunaroIcon(PreferenceIcons.Clock, null, size = 16.dp)
                Spacer(Modifier.width(6.dp))
                Text(state.minute?.let { uiString(R.string.ui_morning_panel_daily_at, minuteText(it)) } ?: uiString(R.string.ui_morning_panel_set_time))
            }
        }
        if (settings) {
            BriefHint(uiString(R.string.ui_morning_panel_checks_daily_local_time_quiet))
            val minute = state.minute ?: 510
            var picking by remember { mutableStateOf(false) }
            if (picking) DisposableEffect(context) {
                val dialog = TimePickerDialog(context, { _, hour, min ->
                    val selected = hour * 60 + min
                    if (selected !in FIRST_BRIEF_MINUTE..LAST_BRIEF_MINUTE) notice = uiString(R.string.ui_morning_panel_choose_08_00_21_59)
                    else perform { if (briefs.schedule(selected)) uiString(R.string.ui_morning_panel_scheduled_daily_at, minuteText(selected)) else uiString(R.string.ui_morning_panel_could_not_set_time) }
                }, minute / 60, minute % 60, true)
                dialog.setOnDismissListener { picking = false }
                dialog.show()
                onDispose { dialog.dismiss() }
            }
            if (state.grants.isEmpty()) BriefHint(uiString(R.string.ui_morning_panel_grant_access_source_before_choosing))
            OutlinedButton({ picking = true }, enabled = enabled && !busy && state.grants.isNotEmpty()) { Text(stringResource(R.string.ui_morning_panel_choose_daily_time)) }
            if (state.minute != null) TextButton({ perform { if (briefs.schedule(null)) uiString(R.string.ui_morning_panel_scheduled_brief_off) else uiString(R.string.ui_morning_panel_could_not_turn_off) } }, enabled = !busy) {
                Text(stringResource(R.string.ui_morning_panel_turn_off_scheduled_brief))
            }
            NimNotificationOption(access.notify) { on -> service.change { it.copy(notify = on) } }
            if (!access.notify) BriefHint(uiString(R.string.ui_morning_panel_nim_notifications_are_off_results))
        }
        if (manage && book != null) {
            HorizontalDivider()
            Text(stringResource(R.string.ui_morning_panel_background_read_only_sources), style = MaterialTheme.typography.titleSmall)
            BriefHint(uiString(R.string.ui_morning_panel_selected_sources_can_be_read))
            for (kind in BriefKind.entries) {
                val choices = book.choices.filter { it.source.kind == kind }
                val grants = state.grants.values.filter { it.source.kind == kind }
                Text(kind.label, style = MaterialTheme.typography.titleSmall)
                if (kind in book.unavailable) BriefHint(uiString(R.string.ui_morning_panel_some_unavailable_previous_progress_kept, kind.label))
                else if (kind == BriefKind.CALENDAR && context.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
                    OutlinedButton({ permission.launch(Manifest.permission.READ_CALENDAR) }, enabled = enabled) { Text(stringResource(R.string.ui_morning_panel_allow_calendar_listing)) }
                } else if (choices.isEmpty() && grants.isEmpty()) BriefHint(if (kind == BriefKind.MAIL) uiString(R.string.ui_morning_panel_connect_verify_an_account_mail) else uiString(R.string.ui_morning_panel_no_visible_calendars_available_read))
                for (grant in grants) {
                    val key = grant.source.key
                    Text(book.label(grant.source))
                    val point = state.progress[key]
                    BriefHint(buildString {
                        append(uiString(R.string.ui_morning_panel_last_successful_check, morningTime(point?.success)))
                        if (key in state.missing) append(if (point?.incomplete == true) uiString(R.string.ui_morning_panel_mail_check_incomplete) else uiString(R.string.ui_morning_panel_recheck_pending))
                        if (point != null && point.skipped > 0) append(uiString(R.string.ui_morning_panel_skipped_emails_that_could_not, point.skipped))
                    })
                    TextButton({ perform {
                        if (briefs.revoke(key)) uiString(R.string.ui_morning_panel_access_revoked_brief_data_cleared) else uiString(R.string.ui_morning_panel_revocation_failed)
                    } }, enabled = !busy) { Text(stringResource(R.string.ui_morning_panel_revoke_access)) }
                }
                for (choice in choices.filter { it.source.key !in state.grants }) {
                    OutlinedButton({ proposed = ProposedSource(choice, state.affectedRules(kind, box.routines)) }, enabled = enabled && !busy) {
                        Text(uiString(R.string.ui_morning_panel_authorize, choice.displayLabel))
                    }
                }
            }
            if (state.needsReview(now)) OutlinedButton({ perform {
                if (briefs.reviewed(state.grants)) uiString(R.string.ui_morning_panel_current_scope_reviewed) else uiString(R.string.ui_morning_panel_review_sources_again)
            } }, enabled = enabled && !busy) { Text(stringResource(R.string.ui_morning_panel_all_sources_reviewed)) }
            OutlinedButton({ reload++ }) { Text(stringResource(R.string.ui_morning_panel_refresh_source_list)) }
        }
        if (enabled && book != null && foreground) {
            val hasCalendarGrant = state.grants.values.any { it.source.kind == BriefKind.CALENDAR }
            for (item in waiting.take(page * 12)) key(item.key) {
                val grant = state.grants[item.source]
                if (grant != null) {
                    Surface(Modifier.fillMaxWidth(), shape = SunaroRadius.Lg, color = MaterialTheme.colorScheme.surfaceVariant) {
                        Column(Modifier.padding(SunaroSpace.md), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            BriefHint(book.label(grant.source) + if (item.source in state.missing) uiString(R.string.ui_morning_panel_previous_result) else "")
                            MorningDetails(item, state.slots(item, now), now = now, hasCalendarGrant = hasCalendarGrant)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton({
                                    val startedSession = sessionGen
                                    perform {
                                        val opened = briefs.openReview(item)
                                        if (foreground && sessionGen == startedSession) review = opened
                                        if (opened == null) uiString(R.string.ui_morning_panel_cannot_verify_original_refresh_sources) else ""
                                    }
                                }, enabled = !busy) { Text(stringResource(R.string.ui_morning_panel_review_source)) }
                                TextButton({ perform { if (briefs.done(item)) uiString(R.string.ui_morning_panel_marked_as_handled) else uiString(R.string.ui_morning_panel_item_changed) } }, enabled = !busy) { Text(stringResource(R.string.ui_morning_panel_handled)) }
                            }
                        }
                    }
                }
            }
            if (waiting.size > page * 12) TextButton({ page++ }) { Text(stringResource(R.string.ui_morning_panel_show_more_items)) }
        }
    }
}
