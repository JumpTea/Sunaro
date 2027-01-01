// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.letters.Letter
import io.sunaro.app.core.letters.LetterAccess
import io.sunaro.app.core.letters.Mailbox
import io.sunaro.app.core.letters.visibleReceipts
import io.sunaro.app.ui.home.ConversationDrawer
import io.sunaro.app.ui.home.DrawerAction
import io.sunaro.app.ui.shell.LocalNavigation
import io.sunaro.app.ui.shell.MainTab
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.*

internal fun nimHistory(messages: List<Letter>, query: String): List<Letter> {
    val term = query.trim()
    return messages.visibleReceipts().asReversed().filter { it.text.contains(term, ignoreCase = true) }
}

@Composable
internal fun LettersPanels.NimDrawer(
    vm: SunaroViewModel,
    config: LetterAccess,
    box: Mailbox,
    busy: Boolean,
    openPlans: () -> Unit,
    openSummary: () -> Unit,
    openSettings: () -> Unit,
    jump: (Letter) -> Unit
) {
    val navigation = LocalNavigation.current
    var history by remember { mutableStateOf(false) }
    fun close() {
        if (history) history = false else drawer = false
    }
    BackHandler(onBack = ::close)
    if (history) {
        Surface(Modifier.fillMaxSize()) {
            NimHistory(box.messages, ::close) { letter ->
                drawer = false
                jump(letter)
            }
        }
    } else {
        ConversationDrawer(
            vm, close = ::close, history = { history = true }, plans = { drawer = false; openPlans() },
            summary = { drawer = false; openSummary() },
            features = { drawer = false; navigation?.select(MainTab.TOOLS) },
            settings = { drawer = false; openSettings() }
        ) {
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp).lensSurface(SunaroRadius.Md)) {
                CompactPartnerHeader(config, box, busy) { drawer = false; activity = "" }
            }
            DrawerAction(SunaroIcons.Note, stringResource(R.string.fusion_projects)) { drawer = false; project = "" }
            DrawerAction(SunaroIcons.Bell, stringResource(R.string.nim_agenda)) { drawer = false; agenda = true }
            DrawerAction(SunaroIcons.Link, stringResource(R.string.ui_connected_apps_apps)) { drawer = false; discover = true }
            DrawerAction(SunaroIcons.Settings, stringResource(R.string.fusion_nim_preferences)) { drawer = false; options = true }
            LocalSourceHints(vm)
        }
    }
}

@Composable
private fun NimHistory(messages: List<Letter>, back: () -> Unit, jump: (Letter) -> Unit) {
    var query by remember { mutableStateOf("") }
    val matches = remember(messages, query) { nimHistory(messages, query) }
    val title = stringResource(R.string.fusion_nim_search)
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = SunaroSpace.gutter)
        .semantics { paneTitle = title }) {
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(back, Modifier.size(48.dp)) {
                SunaroIcon(SunaroIcons.Back, stringResource(R.string.fusion_drawer_back))
            }
            Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
        }
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true,
            shape = SunaroRadius.Pill, placeholder = { Text(title) },
            leadingIcon = { SunaroIcon(SunaroIcons.Search, null, size = 20.dp) })
        if (matches.isEmpty()) Text(stringResource(R.string.fusion_nim_history_empty),
            Modifier.padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite })
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = SunaroSpace.md)) {
            items(matches) { letter ->
                Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { jump(letter) }
                    .heightIn(min = 56.dp).padding(12.dp)) {
                    val author = stringResource(if (letter.mine) R.string.ui_nim_bubbles_me else R.string.fusion_nim)
                    Text("$author · ${errandTime(letter.time)}", style = MaterialTheme.typography.labelMedium, color = lensSecondary())
                    Text(letter.text, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
