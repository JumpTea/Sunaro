// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import io.sunaro.app.uiString
import androidx.core.content.edit
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.sunaro.app.core.store.CoreHttp
import io.sunaro.app.core.store.awaitResponse
import io.sunaro.app.R
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import io.sunaro.app.ui.settings.SegmentTabButton
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import io.sunaro.app.core.world.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import io.sunaro.app.ui.components.ChromeIconButton
import io.sunaro.app.ui.theme.*

internal fun extensionStore(context: android.content.Context) =
    context.getSharedPreferences("extension_library", 0)

@Composable
internal fun PluginMarket(
    nodes: List<PhysicalNode>, connect: () -> Unit, run: (PhysicalNode, String) -> Unit,
    initialTab: Int, refreshing: Boolean, onClose: () -> Unit
) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(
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
            Column(Modifier.windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))
                .imePadding().padding(horizontal = SunaroSpace.gutter, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)) {
                MarketContents(nodes, connect, run, initialTab, refreshing, onClose)
            }
        }
    }
}

@Composable
private fun MarketHighlights(onSelect: (HomeTemplate) -> Unit, onCreate: () -> Unit) {
    val visuals = LocalSunaroVisuals.current
    val home = HomeTemplate(1, uiString(R.string.ui_plugin_market_coming_home), LampOperation.ON)
    val night = HomeTemplate(1, uiString(R.string.ui_plugin_market_good_night), LampOperation.OFF)
    Column(Modifier.fillMaxWidth().clip(SunaroRadius.Xl)
        .background(Brush.linearGradient(listOf(Color(0xFF26253E), Color(0xFF49374D), Color(0xFF884F38))))
        .clickable(role = Role.Button) { onSelect(home) }.padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.ui_plugin_market_featured_smart_home), color = Color(0xFFFFD4B5),
                style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            SunaroIcon(SunaroIcons.Sun, null, tint = Color(0xFFFFCF97), size = 34.dp)
        }
        Text(stringResource(R.string.ui_plugin_market_turn_light_when_you_get), style = MaterialTheme.typography.headlineSmall, color = Color.White)
        Text(stringResource(R.string.ui_plugin_market_pick_light_save_action_as),
            style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.84f))
        Row(Modifier.padding(top = 6.dp).background(Color.White, SunaroRadius.Pill)
            .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.ui_plugin_market_preview_template), color = Color(0xFF302433), style = MaterialTheme.typography.labelLarge)
            SunaroIcon(SunaroIcons.ChevronRight, null, tint = Color(0xFF302433), size = 16.dp)
        }
    }
    Text(stringResource(R.string.ui_plugin_market_more_options), style = MaterialTheme.typography.titleMedium)
    ToolRow(SunaroIcons.Home, uiString(R.string.ui_plugin_market_good_night), uiString(R.string.ui_plugin_market_turn_off_light_before_bed)) { onSelect(night) }
    ToolRow(SunaroIcons.Plus, uiString(R.string.ui_plugin_market_create_lighting_template), uiString(R.string.ui_plugin_market_name_choose_an_action_export), onCreate)
    Text(stringResource(R.string.ui_plugin_market_community_extensions), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.ui_plugin_market_public_submissions_are_closed_import),
        style = MaterialTheme.typography.bodyMedium, color = visuals.muted)
}

@Composable
@Suppress("DEPRECATION")
private fun MarketContents(
    nodes: List<PhysicalNode>, connect: () -> Unit,
    run: (PhysicalNode, String) -> Unit, initialTab: Int, refreshing: Boolean, onClose: () -> Unit
) {
    var tab by rememberSaveable { mutableIntStateOf(initialTab) }
    val clipboard = LocalClipboardManager.current
    var title by rememberSaveable { mutableStateOf(uiString(R.string.ui_plugin_market_good_night)) }
    var operation by rememberSaveable { mutableStateOf(LampOperation.OFF) }
    var removing by rememberSaveable { mutableStateOf<String?>(null) }
    var message by rememberSaveable { mutableStateOf("") }
    val template = runCatching { HomeTemplate(1, title, operation) }.getOrNull()
    val context = LocalContext.current
    var source by remember { mutableStateOf<TemplateSource?>(null) }
    val store = remember { extensionStore(context) }
    var saved by remember { mutableStateOf(store.getStringSet("lamps", emptySet()).orEmpty().toSet()) }
    fun updateLibrary(values: Set<String>) {
        saved = values
        store.edit { putStringSet("lamps", values) }
    }
    fun preview(imported: HomeTemplate?) {
        source = null
        if (imported == null) message = context.getString(R.string.template_invalid)
        else {
            tab = 2
            title = imported.title
            operation = imported.operation
            message = uiString(R.string.ui_plugin_market_preview_ready_review_action)
        }
    }
    val scope = rememberCoroutineScope()
    val resolver = context.contentResolver
    var pending by rememberSaveable { mutableStateOf("") }
    val exportFile = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val payload = pending
        pending = ""
        if (uri != null) scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    require(HomeTemplate.parse(payload) != null)
                    requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(payload.toByteArray()) }
                }.isSuccess
            }
            message = if (ok) uiString(R.string.ui_plugin_market_template_exported) else uiString(R.string.ui_plugin_market_could_not_write_file)
        }
    }
    val importFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) source = TemplateSource.File(uri)
    }
    LaunchedEffect(source) {
        val job = source ?: return@LaunchedEffect
        message = ""
        val imported = try {
            withContext(Dispatchers.IO) { job.load(resolver) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (source === job) {
                source = null
                message = context.getString(if (job is TemplateSource.File) R.string.template_read_error
                    else R.string.template_download_error)
            }
            return@LaunchedEffect
        }
        if (source === job) preview(imported)
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        ChromeIconButton(SunaroIcons.Back, uiString(R.string.ui_plan_collection_back), onClose)
        Text(stringResource(R.string.ui_plugin_market_plugin_market), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        Text(stringResource(R.string.ui_plugin_market_developer_preview), style = MaterialTheme.typography.labelMedium, color = LocalSunaroVisuals.current.muted)
    }
    Row(Modifier.fillMaxWidth().clip(SunaroRadius.Md)
        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)).padding(4.dp)) {
        listOf(uiString(R.string.ui_plugin_market_featured), if (saved.isEmpty()) uiString(R.string.ui_plugin_market_mine) else uiString(R.string.ui_plugin_market_mine_2, saved.size), uiString(R.string.ui_plugin_market_create)).forEachIndexed { index, label ->
            SegmentTabButton(label, tab == index, {
                source = null
                message = ""
                tab = index
            }, Modifier.weight(1f))
        }
    }
    val scroll = rememberScrollState()
    LaunchedEffect(tab) { scroll.scrollTo(0) }
    Column(Modifier.fillMaxWidth().verticalScroll(scroll).padding(bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)) {
        if (tab == 0) {
            MarketHighlights(onSelect = ::preview, onCreate = {
                title = ""
                message = ""
                operation = LampOperation.ON
                tab = 2
            })
            return@Column
        }
        if (tab == 1) {
            Text(stringResource(R.string.ui_plugin_market_my_extensions), style = MaterialTheme.typography.titleMedium)
            if (saved.isEmpty()) {
                ToolRow(SunaroIcons.Sparkle, uiString(R.string.ui_plugin_market_no_saved_templates), uiString(R.string.ui_plugin_market_pick_featured_template_get_started)) { tab = 0 }
            }
            saved.sorted().forEach { raw ->
                val item = HomeTemplate.parse(raw) ?: return@forEach
                Row(Modifier.fillMaxWidth().clip(SunaroRadius.Lg)
                    .background(LocalSunaroVisuals.current.materials.card)
                    .clickable(role = Role.Button) { preview(item) }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    SunaroIcon(if (item.operation == LampOperation.ON) SunaroIcons.Sun else SunaroIcons.Home,
                        null, tint = MaterialTheme.colorScheme.primary, size = 22.dp)
                    Column(Modifier.weight(1f)) {
                        Text(item.title, style = MaterialTheme.typography.titleSmall)
                        Text(item.operation.label, style = MaterialTheme.typography.bodySmall,
                            color = LocalSunaroVisuals.current.muted)
                    }
                    ChromeIconButton(SunaroIcons.Trash, uiString(R.string.ui_plugin_market_remove, item.title), { removing = raw })
                }
            }
            removing?.let { raw ->
                AlertDialog(onDismissRequest = { removing = null },
                    title = { Text(stringResource(R.string.ui_plugin_market_remove_template)) },
                    text = { Text(uiString(R.string.ui_plugin_market_remove_from_device_only_devices, HomeTemplate.parse(raw)?.title.orEmpty())) },
                    confirmButton = { TextButton(onClick = {
                        updateLibrary(saved - raw)
                        removing = null
                    }) { Text(stringResource(R.string.ui_plugin_market_remove_2), color = MaterialTheme.colorScheme.error) } },
                    dismissButton = { TextButton(onClick = { removing = null }) { Text(stringResource(R.string.ui_plan_collection_cancel)) } })
            }
            Text(stringResource(R.string.ui_plugin_market_import_template), style = MaterialTheme.typography.titleMedium)
            if (source != null) {
                Text(stringResource(R.string.template_loading), style = MaterialTheme.typography.bodySmall)
                LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton({ source = null; message = "" }) { Text(stringResource(R.string.template_cancel)) }
                return@Column
            }
            ToolRow(SunaroIcons.Plus, uiString(R.string.ui_plugin_market_choose_file), uiString(R.string.ui_plugin_market_import_json_from_device_cloud)) {
                importFile.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
            }
            ToolRow(SunaroIcons.Copy, uiString(R.string.ui_plugin_market_paste_template), uiString(R.string.ui_plugin_market_read_template_from_clipboard)) {
                preview(HomeTemplate.parse(clipboard.getText()?.text.orEmpty()))
            }
            ToolRow(SunaroIcons.Link, uiString(R.string.ui_plugin_market_download_from_github), uiString(R.string.ui_plugin_market_use_raw_file_link_from)) {
                val raw = clipboard.getText()?.text.orEmpty().trim()
                val url = raw.toHttpUrlOrNull()
                if (url == null || !url.isHttps || url.host != "raw.githubusercontent.com" || url.port != 443 ||
                    url.username.isNotEmpty() || url.password.isNotEmpty() || !url.encodedPath.endsWith(".json")) {
                    message = uiString(R.string.ui_plugin_market_copy_raw_github_https_link)
                } else {
                    if (source == null) source = TemplateSource.Raw(url)
                }
            }
            if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodySmall)
            return@Column
        }
        Text(stringResource(R.string.ui_plugin_market_lighting_template), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.template_privacy),
            style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(title, { title = it.take(24).dropLastWhile { ch -> ch.isHighSurrogate() }; message = "" },
            modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.ui_plugin_market_template_name)) }, isError = template == null)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            LampOperation.entries.forEach { op ->
                FilterChip(selected = operation == op, onClick = { operation = op; message = "" },
                    label = { Text(op.label) })
            }
        }
        val installed = template != null && template.export() in saved
        Button(onClick = {
            template?.let { updateLibrary(saved + it.export()) }
            message = uiString(R.string.ui_plugin_market_added_my_extensions_smart_home)
        }, enabled = template != null && !installed, modifier = Modifier.fillMaxWidth()) {
            Text(if (installed) uiString(R.string.ui_plugin_market_added_my_extensions) else uiString(R.string.ui_plugin_market_add_my_extensions))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(enabled = template != null, modifier = Modifier.weight(1f), onClick = {
                template?.let { clipboard.setText(AnnotatedString(it.export())) }
                message = uiString(R.string.ui_plugin_market_template_copied_paste_share)
            }) { Text(stringResource(R.string.ui_plugin_market_copy_template)) }
            OutlinedButton(enabled = template != null, modifier = Modifier.weight(1f), onClick = {
                pending = template?.export().orEmpty()
                exportFile.launch("sunaro-light.json")
            }) { Text(stringResource(R.string.ui_plugin_market_export_file)) }
        }
        if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodySmall)
        TemplateExecution(template, nodes, refreshing, connect, run)
    }
}

private sealed interface TemplateSource {
    class File(val uri: android.net.Uri) : TemplateSource
    class Raw(val url: okhttp3.HttpUrl) : TemplateSource

    suspend fun load(resolver: android.content.ContentResolver): HomeTemplate? = when (this) {
        is File -> requireNotNull(resolver.openInputStream(uri)).use(HomeTemplate::read)
        is Raw -> {
            val client = CoreHttp.shared.newBuilder().followRedirects(false).retryOnConnectionFailure(false)
                .callTimeout(20, java.util.concurrent.TimeUnit.SECONDS).build()
            client.newCall(Request.Builder().url(url).build()).awaitResponse().use {
                check(it.isSuccessful)
                requireNotNull(it.body).byteStream().use(HomeTemplate::read)
            }
        }
    }
}
