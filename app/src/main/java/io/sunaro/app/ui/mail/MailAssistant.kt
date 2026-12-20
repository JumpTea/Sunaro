// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.mail

import android.content.ClipboardManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import io.sunaro.app.R
import io.sunaro.app.core.digest.InboxAccess
import io.sunaro.app.core.mail.*
import io.sunaro.app.ui.components.ChromeIconButton
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.infoItems
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class Page { HOME, INPUT, SAMPLE, PASTED, NOTICE, NEW, ACCOUNTS }

@Composable
internal fun MailAssistant(vm: SunaroViewModel, initialText: String? = null, accountsOnly: Boolean = false, back: () -> Unit) {
    val context = LocalContext.current
    val tap = rememberActionHaptic()
    val focus = LocalFocusManager.current
    val inbox = notificationAccess(vm)
    var page by remember(initialText) { mutableStateOf(
        if (accountsOnly) Page.ACCOUNTS else if (initialText == null) Page.HOME else if (MailIntake.blocked(initialText) == null) Page.PASTED else Page.INPUT
    ) }
    var input by remember(initialText) { mutableStateOf(initialText?.takeIf { MailIntake.blocked(it) == null }.orEmpty()) }
    var blocked by remember(initialText) { mutableStateOf(initialText?.let(MailIntake::blocked)) }
    var selected by remember { mutableStateOf<String?>(null) }
    var emptyClipboard by remember { mutableStateOf(false) }
    fun close() {
        focus.clearFocus()
        if (accountsOnly || page == Page.HOME) back() else {
            input = ""
            selected = null
            blocked = null
            emptyClipboard = false
            page = Page.HOME
        }
    }
    fun readOnce() {
        tap()
        val text = runCatching {
            val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
            if (clip == null || clip.itemCount != 1) null else clip.getItemAt(0).text?.toString()
        }.getOrNull()
        emptyClipboard = text.isNullOrBlank()
        blocked = text?.let(MailIntake::blocked)
        input = text?.takeIf { blocked == null }.orEmpty()
        page = if (input.isEmpty()) Page.INPUT else Page.PASTED
    }

    BackHandler(onBack = ::close)
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.safeDrawingPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = SunaroSpace.md, vertical = SunaroSpace.xs),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                ChromeIconButton(SunaroIcons.Back, stringResource(R.string.mail_assistant_back), ::close, size = 48.dp)
                Text(stringResource(if (accountsOnly) R.string.mail_accounts else R.string.mail_assistant_title), Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge)
                if (page == Page.HOME) ChromeIconButton(SunaroIcons.Plus, stringResource(R.string.mail_assistant_new),
                    { tap(); page = Page.NEW }, size = 48.dp)
            }
            key(page, selected) {
                when (page) {
                    Page.ACCOUNTS -> MailAccountScreen(vm.core.mailAccounts, vm.core.letters)
                    Page.HOME -> MailHome(inbox, { tap(); page = Page.ACCOUNTS }, ::readOnce, { tap(); page = Page.INPUT }, { tap(); page = Page.SAMPLE }) {
                        tap()
                        selected = it
                        page = Page.NOTICE
                    }
                    Page.INPUT -> MailInput(input, blocked, emptyClipboard, {
                        input = it
                        blocked = null
                        emptyClipboard = false
                    }, ::readOnce) {
                        tap()
                        blocked = MailIntake.blocked(input)
                        if (blocked == null) {
                            focus.clearFocus()
                            page = Page.PASTED
                        }
                    }
                    Page.NEW -> MailCompose(vm, null, null, false)
                    Page.PASTED -> {
                        val preview = remember(input) { MailIntake.parse(input) }
                        if (preview != null) MailCompose(vm, preview, null, false)
                    }
                    Page.SAMPLE -> {
                        val sample = stringResource(R.string.mail_assistant_sample_content)
                        val mail = remember(sample) { MailIntake.parse(sample) }
                        if (mail != null) MailCompose(vm, mail, null, true)
                    }
                    Page.NOTICE -> {
                        // A notification-backed draft must leave composition on revocation, mute or removal.
                        val notice = inbox?.firstOrNull { it.item.id == selected }
                        if (notice == null) Text(stringResource(R.string.mail_assistant_not_available),
                            Modifier.padding(SunaroSpace.gutter))
                        else key(notice.preview) { MailCompose(vm, notice.preview, notice.item, false) }
                    }
                }
            }
        }
    }
}

@Composable
private fun notificationAccess(vm: SunaroViewModel): List<MailNotice>? {
    val context = LocalContext.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    var serial by remember { mutableIntStateOf(0) }
    var allowed by remember(active, serial) { mutableStateOf(false) }
    DisposableEffect(context, active) {
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                serial++
                allowed = false
            }
        }
        val resolver = context.contentResolver
        val registered = active && runCatching {
            resolver.registerContentObserver(Settings.Secure.getUriFor("enabled_notification_listeners"), false, observer)
        }.isSuccess
        onDispose { if (registered) resolver.unregisterContentObserver(observer) }
    }
    LaunchedEffect(active, serial) {
        if (active) {
            vm.core.digest.reconcile()
            allowed = withContext(Dispatchers.IO) { InboxAccess.notificationsAllowed(context) }
        }
    }
    if (!active || !allowed) return null
    val settings by vm.settings.collectAsStateWithLifecycle()
    val items by vm.infoItems.collectAsStateWithLifecycle()
    val access = remember(settings.notifFilter) { InboxAccess(notifications = true, filter = settings.notifFilter) }
    var parsed by remember(access) { mutableStateOf(emptyList<MailNotice>()) }
    LaunchedEffect(items, access) {
        val snapshot = items
        parsed = withContext(Dispatchers.Default) { MailIntake.notifications(snapshot, access) }
    }
    val visible = remember(items, parsed) {
        val byId = items.associateBy { it.id }
        parsed.mapNotNull { notice ->
            val latest = byId[notice.item.id] ?: return@mapNotNull null
            if (latest.copy(handled = notice.item.handled) == notice.item) notice.copy(item = latest) else null
        }
    }
    return visible
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MailHome(
    messages: List<MailNotice>?, accounts: () -> Unit, paste: () -> Unit, enter: () -> Unit, sample: () -> Unit, select: (String) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val materials = LocalSunaroVisuals.current.materials
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(SunaroSpace.gutter),
        verticalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                Text(stringResource(R.string.mail_assistant_intro), style = MaterialTheme.typography.headlineSmall)
                Text(stringResource(R.string.mail_assistant_about), style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                    Button(paste, colors = ButtonDefaults.buttonColors(containerColor = materials.ink,
                        contentColor = materials.onInk)) {
                        SunaroIcon(SunaroIcons.Copy, null)
                        Spacer(Modifier.width(SunaroSpace.sm))
                        Text(stringResource(R.string.mail_assistant_paste))
                    }
                    TextButton(accounts) { Text(stringResource(R.string.mail_accounts)) }
                    FilledTonalButton(enter) { Text(stringResource(R.string.mail_assistant_write)) }
                }
                Text(stringResource(R.string.mail_assistant_paste_disclosure),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
        if (messages.isNullOrEmpty()) {
            item {
                Surface(onClick = sample, modifier = Modifier.fillMaxWidth(), shape = SunaroRadius.Lg,
                    color = colors.secondary.copy(alpha = .10f), contentColor = colors.onSurface) {
                    Row(Modifier.padding(SunaroSpace.lg), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
                        SunaroIcon(SunaroIcons.Sparkle, null, size = SunaroSpace.xxl)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                            Text(stringResource(R.string.mail_assistant_sample), style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(R.string.mail_assistant_sample_detail), style = MaterialTheme.typography.bodyMedium)
                        }
                        SunaroIcon(SunaroIcons.ChevronRight, null)
                    }
                }
            }
            item { Text(stringResource(if (messages == null) R.string.mail_assistant_no_access else R.string.mail_assistant_none),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
        } else {
            item {
                Text(stringResource(R.string.mail_assistant_notices), style = MaterialTheme.typography.titleMedium)
                val waiting = messages.count { it.preview.needsReply && !it.item.handled }
                if (waiting > 0) Text(stringResource(R.string.mail_assistant_pending, waiting),
                    style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
            }
            items(messages, key = { it.item.id }) { notice ->
                val mail = notice.preview
                Surface({ select(notice.item.id) }, Modifier.fillMaxWidth(),
                    shape = SunaroRadius.Md, color = materials.card, contentColor = colors.onSurface) {
                    Column(Modifier.padding(SunaroSpace.lg), verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                        MailLabels(mail, notice.item.handled)
                        Text(mail.sender.ifBlank { notice.item.sourceLabel }, style = MaterialTheme.typography.labelLarge,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(mail.subject, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (mail.highlight != mail.subject) Text(mail.highlight, style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2, overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
