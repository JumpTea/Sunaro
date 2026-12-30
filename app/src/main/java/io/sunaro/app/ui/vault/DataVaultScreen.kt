// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.vault

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import io.sunaro.app.R
import io.sunaro.app.core.vault.*
import io.sunaro.app.ui.components.fileSize
import io.sunaro.app.ui.theme.*
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.*

@Composable
internal fun DataVaultScreen(repository: LocalVaultRepository, dismiss: () -> Unit,
    reuse: ((VaultEntry) -> Boolean)?) {
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(VaultFilter.RECOMMENDED) }
    var entries by remember(repository) { mutableStateOf<List<VaultEntry>?>(null) }
    var deleting by remember { mutableStateOf<VaultEntry?>(null) }
    var busy by remember(repository) { mutableStateOf(false) }
    var error by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val materials = LocalSunaroVisuals.current.materials
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val results = remember(entries, query, filter) { entries.orEmpty().matching(filter, query) }
    fun refresh(action: () -> Unit = {}) {
        if (busy) return
        busy = true
        error = 0
        scope.launch {
            try {
                entries = withContext(Dispatchers.IO) { action(); repository.list() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                entries = emptyList()
                error = R.string.ui_vault_unavailable
            } finally {
                busy = false
            }
        }
    }
    LaunchedEffect(repository) { refresh() }

    Dialog(onDismissRequest = dismiss, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false
    )) {
        val view = LocalView.current
        val dark = LocalSunaroVisuals.current.isDark
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
                .imePadding().padding(horizontal = 18.dp)) {
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.ui_vault_title), Modifier.weight(1f).semantics { heading() },
                        style = MaterialTheme.typography.headlineSmall)
                    IconButton(dismiss) { SunaroIcon(SunaroIcons.Close, stringResource(R.string.action_close)) }
                }
                if (WindowInsets.ime.getBottom(LocalDensity.current) == 0)
                    Text(stringResource(R.string.ui_vault_detail), style = MaterialTheme.typography.bodySmall, color = muted)
                OutlinedTextField(query, { query = it.take(100) }, Modifier.fillMaxWidth().padding(top = 12.dp),
                    singleLine = true, shape = SunaroRadius.Md,
                    leadingIcon = { SunaroIcon(SunaroIcons.Search, null, size = 19.dp) },
                    placeholder = { Text(stringResource(R.string.ui_vault_search)) },
                    colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = materials.hairline,
                        focusedBorderColor = materials.ink, unfocusedContainerColor = materials.card))
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (section in VaultFilter.entries) {
                        val label = when (section) {
                            VaultFilter.RECOMMENDED -> R.string.ui_vault_recommended
                            VaultFilter.FAVORITES -> R.string.ui_vault_favorites
                            VaultFilter.ALL -> R.string.ui_vault_all
                        }
                        FilterChip(filter == section, { filter = section }, { Text(stringResource(label)) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = materials.ink,
                                selectedLabelColor = materials.onInk))
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (error != 0) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(error), Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    if (error == R.string.ui_vault_unavailable)
                        TextButton({ refresh() }, enabled = !busy) { Text(stringResource(R.string.ui_vault_retry)) }
                }
                if (reuse == null) Text(stringResource(R.string.ui_features_regular), style = MaterialTheme.typography.bodySmall)
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (entries != null && !busy && results.isEmpty() && error == 0) item {
                        Column(Modifier.fillParentMaxHeight().fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
                            SunaroIcon(SunaroIcons.Folder, null, tint = muted, size = 36.dp)
                            Text(stringResource(if (entries.isNullOrEmpty()) R.string.ui_vault_empty else R.string.ui_vault_no_match),
                                style = MaterialTheme.typography.bodyMedium, color = muted)
                        }
                    }
                    items(results, key = { it.id }) { entry ->
                        VaultCard(entry, busy, reuse = if (reuse == null) null else ({
                            if (!reuse(entry)) error = R.string.ui_vault_limits
                        }), favorite = { refresh { repository.toggleFavorite(entry.id) } },
                            delete = { deleting = entry })
                    }
                }
            }
        }
        deleting?.let { entry ->
            AlertDialog(onDismissRequest = { deleting = null },
                title = { Text(stringResource(R.string.ui_vault_delete_title)) },
                text = { Text(stringResource(R.string.ui_vault_delete_body, entry.title)) },
                confirmButton = {
                    TextButton({ deleting = null; refresh { repository.delete(entry.id) } }) {
                        Text(stringResource(R.string.ui_vault_delete), color = MaterialTheme.colorScheme.error)
                    }
                }, dismissButton = {
                    TextButton({ deleting = null }) { Text(stringResource(R.string.setup_cancel)) }
                })
        }
    }
}

@Composable
private fun VaultCard(entry: VaultEntry, busy: Boolean, reuse: (() -> Unit)?, favorite: () -> Unit, delete: () -> Unit) {
    val materials = LocalSunaroVisuals.current.materials
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val date = remember(entry.timestamp) { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(entry.timestamp)) }
    val type = if (entry.image) "JPEG" else entry.title.substringAfterLast('.').uppercase()
    Surface(shape = SunaroRadius.Md, color = materials.card, border = BorderStroke(.5.dp, materials.hairline)) {
        Column(Modifier.fillMaxWidth().padding(start = 14.dp, top = 8.dp, end = 8.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SunaroIcon(if (entry.image) SunaroIcons.Photo else SunaroIcons.Note, null, size = 22.dp)
                Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                    Text(entry.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text("$type · ${fileSize(entry.size)} · $date", style = MaterialTheme.typography.bodySmall, color = muted)
                }
                IconToggleButton(entry.favorite, { favorite() }, enabled = !busy,
                    colors = IconButtonDefaults.iconToggleButtonColors(checkedContainerColor = materials.ink,
                        checkedContentColor = materials.onInk)) {
                    SunaroIcon(SunaroIcons.Pin, stringResource(if (entry.favorite) R.string.ui_vault_unfavorite
                        else R.string.ui_vault_favorite), size = 19.dp)
                }
            }
            Text(entry.summary, Modifier.padding(top = 6.dp, end = 8.dp), maxLines = 3,
                overflow = TextOverflow.Ellipsis, color = muted, style = MaterialTheme.typography.bodyMedium)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically) {
                if (reuse != null) TextButton(reuse, Modifier.weight(1f, fill = false), enabled = !busy) {
                    SunaroIcon(SunaroIcons.Link, null, size = 17.dp)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.ui_vault_reuse))
                } else Spacer(Modifier.weight(1f))
                IconButton(delete, enabled = !busy) {
                    SunaroIcon(SunaroIcons.Trash, stringResource(R.string.ui_vault_delete), tint = muted, size = 18.dp)
                }
            }
        }
    }
}
