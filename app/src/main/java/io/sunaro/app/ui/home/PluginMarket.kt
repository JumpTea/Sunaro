// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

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
    val home = HomeTemplate(1, "回家", LampOperation.ON)
    val night = HomeTemplate(1, "晚安", LampOperation.OFF)
    Column(Modifier.fillMaxWidth().clip(SunaroRadius.Xl)
        .background(Brush.linearGradient(listOf(Color(0xFF26253E), Color(0xFF49374D), Color(0xFF884F38))))
        .clickable(role = Role.Button) { onSelect(home) }.padding(22.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("内置精选  /  智能家居", color = Color(0xFFFFD4B5),
                style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            SunaroIcon(SunaroIcons.Sun, null, tint = Color(0xFFFFCF97), size = 34.dp)
        }
        Text("回家，点一盏灯", style = MaterialTheme.typography.headlineSmall, color = Color.White)
        Text("选一盏灯，把开灯动作保存为自己的模板。",
            style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.84f))
        Row(Modifier.padding(top = 6.dp).background(Color.White, SunaroRadius.Pill)
            .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("预览模板", color = Color(0xFF302433), style = MaterialTheme.typography.labelLarge)
            SunaroIcon(SunaroIcons.ChevronRight, null, tint = Color(0xFF302433), size = 16.dp)
        }
    }
    Text("更多用法", style = MaterialTheme.typography.titleMedium)
    ToolRow(SunaroIcons.Home, "晚安", "睡前关闭指定的灯") { onSelect(night) }
    ToolRow(SunaroIcons.Plus, "制作灯光模板", "自己命名，选择动作，导出分享", onCreate)
    Text("社区扩展", style = MaterialTheme.typography.titleMedium)
    Text("公开投稿暂未开放。收到别人分享的模板后，可在「我的」中导入文件或粘贴模板。",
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
    var title by rememberSaveable { mutableStateOf("晚安") }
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
            message = "已载入预览，请核对动作"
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
            message = if (ok) "模板已导出" else "未能写入文件"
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
        ChromeIconButton(SunaroIcons.Back, "返回", onClose)
        Text("插件市场", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        Text("开发预览", style = MaterialTheme.typography.labelMedium, color = LocalSunaroVisuals.current.muted)
    }
    Row(Modifier.fillMaxWidth().clip(SunaroRadius.Md)
        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)).padding(4.dp)) {
        listOf("精选", if (saved.isEmpty()) "我的" else "我的 · ${saved.size}", "制作").forEachIndexed { index, label ->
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
            Text("我的扩展", style = MaterialTheme.typography.titleMedium)
            if (saved.isEmpty()) {
                ToolRow(SunaroIcons.Sparkle, "还没有保存模板", "去精选看看，选一个模板开始。") { tab = 0 }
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
                    ChromeIconButton(SunaroIcons.Trash, "移除${item.title}", { removing = raw })
                }
            }
            removing?.let { raw ->
                AlertDialog(onDismissRequest = { removing = null },
                    title = { Text("移除模板？") },
                    text = { Text("只从本机移除「${HomeTemplate.parse(raw)?.title.orEmpty()}」，不会操作设备。") },
                    confirmButton = { TextButton(onClick = {
                        updateLibrary(saved - raw)
                        removing = null
                    }) { Text("移除", color = MaterialTheme.colorScheme.error) } },
                    dismissButton = { TextButton(onClick = { removing = null }) { Text("取消") } })
            }
            Text("导入模板", style = MaterialTheme.typography.titleMedium)
            if (source != null) {
                Text(stringResource(R.string.template_loading), style = MaterialTheme.typography.bodySmall)
                LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton({ source = null; message = "" }) { Text(stringResource(R.string.template_cancel)) }
                return@Column
            }
            ToolRow(SunaroIcons.Plus, "选择文件", "从本机或云盘导入 JSON") {
                importFile.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
            }
            ToolRow(SunaroIcons.Copy, "粘贴模板", "读取剪贴板中的模板内容") {
                preview(HomeTemplate.parse(clipboard.getText()?.text.orEmpty()))
            }
            ToolRow(SunaroIcons.Link, "从 GitHub 下载", "使用剪贴板中的 Raw 文件链接") {
                val raw = clipboard.getText()?.text.orEmpty().trim()
                val url = raw.toHttpUrlOrNull()
                if (url == null || !url.isHttps || url.host != "raw.githubusercontent.com" || url.port != 443 ||
                    url.username.isNotEmpty() || url.password.isNotEmpty() || !url.encodedPath.endsWith(".json")) {
                    message = "请先复制 GitHub Raw 的 HTTPS JSON 链接"
                } else {
                    if (source == null) source = TemplateSource.Raw(url)
                }
            }
            if (message.isNotEmpty()) Text(message, style = MaterialTheme.typography.bodySmall)
            return@Column
        }
        Text("灯光模板", style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.template_privacy),
            style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(title, { title = it.take(24).dropLastWhile { ch -> ch.isHighSurrogate() }; message = "" },
            modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("模板名称") }, isError = template == null)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            LampOperation.entries.forEach { op ->
                FilterChip(selected = operation == op, onClick = { operation = op; message = "" },
                    label = { Text(op.label) })
            }
        }
        val installed = template != null && template.export() in saved
        Button(onClick = {
            template?.let { updateLibrary(saved + it.export()) }
            message = "已添加，可在智能家居的「我的扩展」中找到。"
        }, enabled = template != null && !installed, modifier = Modifier.fillMaxWidth()) {
            Text(if (installed) "已添加到我的扩展" else "添加到我的扩展")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(enabled = template != null, modifier = Modifier.weight(1f), onClick = {
                template?.let { clipboard.setText(AnnotatedString(it.export())) }
                message = "模板已复制，可粘贴分享"
            }) { Text("复制模板") }
            OutlinedButton(enabled = template != null, modifier = Modifier.weight(1f), onClick = {
                pending = template?.export().orEmpty()
                exportFile.launch("sunaro-light.json")
            }) { Text("导出文件") }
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
