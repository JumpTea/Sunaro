// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.core.plans.*
import io.sunaro.app.ui.shell.SunaroViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Base64
import java.util.Date

@Composable
internal fun PlanPrompt(vm: SunaroViewModel, offer: PlanOffer, open: () -> Unit) {
    val deck = vm.core.planCards
    val shelf by deck.shelf.collectAsStateWithLifecycle()
    val nimPaused = vm.core.letters.state.collectAsStateWithLifecycle().value.paused
    val scope = rememberCoroutineScope()
    var deciding by remember(offer) { mutableStateOf(false) }
    if (shelf.cards.any { it.id == offer.id }) {
        TextButton(onClick = open) { Text("已存入计划卡包  ›") }
        return
    }
    if (!shelf.pending(offer)) return
    fun choose(accept: Boolean) {
        if (deciding) return
        deciding = true
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                deck.resolve(offer, accept) { vm.core.conversation.currentPlan(offer) }
            }
            if (!ok) vm.showBanner("计划已变化或暂时无法保存，请重新核对。")
            deciding = false
        }
    }
    Column(Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(20.dp))
        .background(MaterialTheme.colorScheme.surfaceContainerLow)) {
        PlanIllustration(PlanArt.from(offer.title + "\n" + offer.body), Modifier.fillMaxWidth().height(88.dp))
        Text("要把「${offer.title}」整理成卡片吗？", Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp),
            style = MaterialTheme.typography.titleSmall)
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { choose(false) }, enabled = !deciding) { Text("先不用") }
            FilledTonalButton(onClick = { choose(true) }, enabled = !deciding) { Text("同意制卡") }
        }
    }
}

@Composable
private fun PlanCover(deck: PlanCards, card: PlanCard) {
    val revision by deck.revision.collectAsStateWithLifecycle()
    val image by produceState<androidx.compose.ui.graphics.ImageBitmap?>(null, card.id, revision) {
        value = withContext(Dispatchers.IO) {
            deck.image(card)?.let { raw -> runCatching {
                val bytes = Base64.getDecoder().decode(raw)
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                bounds.inJustDecodeBounds = false
                while (maxOf(bounds.outWidth, bounds.outHeight) / bounds.inSampleSize.coerceAtLeast(1) > 1024)
                    bounds.inSampleSize = bounds.inSampleSize.coerceAtLeast(1) * 2
                android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)?.asImageBitmap()
            }.getOrNull() }
        }
    }
    val size = Modifier.fillMaxWidth().aspectRatio(2.15f)
    image?.let { Image(it, null, size, contentScale = ContentScale.Crop) } ?: PlanIllustration(card.art, size)
}

@Composable
internal fun PlanCollection(vm: SunaroViewModel, session: String, dismiss: () -> Unit, sent: (Boolean) -> Unit) {
    val deck = vm.core.planCards
    val shelf by deck.shelf.collectAsStateWithLifecycle()
    val nimPaused = vm.core.letters.state.collectAsStateWithLifecycle().value.paused
    val scope = rememberCoroutineScope()
    var selection by remember { mutableStateOf<String?>(null) }
    var settings by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var convertingTodos by remember { mutableStateOf(false) }
    var todoDraftText by remember { mutableStateOf("") }
    var todoFeedback by remember { mutableStateOf("") }
    var submitted by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val card = shelf.cards.firstOrNull { it.id == selection }
    fun back() {
        error = ""
        when { settings -> settings = false; card != null -> selection = null; else -> dismiss() }
    }
    fun quote(toNim: Boolean) {
        if (submitted || card == null || card !in deck.shelf.value.cards || session != vm.activeSessionId.value) return
        submitted = true
        val accepted = if (toNim) vm.core.letters.sendPlan(card) else vm.core.conversation.sendPlan(session, card)
        if (accepted) sent(toNim) else {
            submitted = false
            error = if (toNim) "Nim 忙碌或未连接模型，卡片未发送。" else "主页会话已切换或正在回复，卡片未发送。"
        }
    }
    Dialog(onDismissRequest = ::back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding().widthIn(max = 720.dp).padding(horizontal = 16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = ::back) { Text(if (card == null && !settings) "关闭" else "返回") }
                    Text(if (settings) "卡片插画" else "计划卡包", style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f))
                    if (!settings && card == null) TextButton({ settings = true }) { Text("插画设置") }
                    if (card != null) TextButton({ removing = true }) { Text("删除") }
                }
                if (settings) PainterEditor(deck) { settings = false }
                else key(selection) {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(18.dp),
                        contentPadding = PaddingValues(vertical = 12.dp)) {
                        if (shelf.cards.isEmpty()) item {
                            PlanIllustration(PlanArt.from("旅行"), Modifier.fillMaxWidth().aspectRatio(2.15f).clip(RoundedCornerShape(24.dp)))
                            Text("和主页聊聊你的下一份计划", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 18.dp))
                            Text("聊出具体安排时，点「同意制卡」就会收在这里。", style = MaterialTheme.typography.bodyMedium)
                        }
                        items(if (card == null) shelf.cards else listOf(card), key = { it.id }) { entry ->
                            val interactive = if (card == null) Modifier.clickable { selection = entry.id } else Modifier
                            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerLow).then(interactive)) {
                                PlanCover(deck, entry)
                                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                    Text(DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(entry.savedAt)),
                                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(entry.title, style = MaterialTheme.typography.titleLarge)
                                    if (card == null) Text(entry.body, maxLines = 2, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    else SelectionContainer { Text(entry.body, style = MaterialTheme.typography.bodyLarge) }
                                }
                            }
                        }
                    }
                    if (todoFeedback.isNotBlank()) Text(todoFeedback, color = MaterialTheme.colorScheme.primary)
                    if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error)
                    if (card != null) Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilledTonalButton({ quote(false) }, Modifier.weight(1f), contentPadding = PaddingValues(8.dp)) { Text("引用到主页") }
                            Button({ quote(true) }, Modifier.weight(1f), contentPadding = PaddingValues(8.dp)) { Text("引用到 Nim") }
                        }
                        OutlinedButton({
                            todoFeedback = ""
                            error = ""
                            todoDraftText = PlanCardTodos.extractLines(card.body, card.title)
                                .joinToString("\n")
                                .take(600)
                            convertingTodos = true
                        }, Modifier.fillMaxWidth()) { Text("转为待办清单") }
                    }
                }
            }
        }
        if (convertingTodos && card != null) {
            val draft = remember(todoDraftText) {
                io.sunaro.app.core.mail.CaptureDraft(io.sunaro.app.core.mail.CaptureKind.CHECKLIST, "", todoDraftText)
            }
            val problem = draft.problem()
            AlertDialog(
                onDismissRequest = { convertingTodos = false },
                title = { Text("转为待办清单") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("每行一件待办，确认后保存到 Nim，原计划卡保持不变。", style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(
                            todoDraftText,
                            { todoDraftText = it },
                            Modifier.fillMaxWidth(),
                            minLines = 3,
                            maxLines = 8,
                            label = { Text("待办事项") }
                        )
                        if (problem != null) {
                            Text(problem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        if (nimPaused) {
                            Text("Nim 已暂停，恢复后再保存待办清单。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                },
                dismissButton = { TextButton({ convertingTodos = false }) { Text("取消") } },
                confirmButton = {
                    TextButton(
                        enabled = !nimPaused && problem == null,
                        onClick = {
                            val lines = draft.lines
                            convertingTodos = false
                            scope.launch {
                                val saved = withContext(Dispatchers.IO) {
                                    vm.core.letters.tasks.saveChecklistLines(lines)
                                }
                                if (saved) todoFeedback = "已将 ${lines.size} 项内容保存到 Nim 待办。"
                                else error = "未能保存清单，请检查待办数量或暂停状态。"
                            }
                        }
                    ) { Text("保存清单") }
                }
            )
        }
        if (removing && card != null) AlertDialog(onDismissRequest = { removing = false }, title = { Text("删除这张计划卡？") },
            text = { Text("原会话和已经发出的引用会保留。") }, dismissButton = { TextButton({ removing = false }) { Text("取消") } },
            confirmButton = { TextButton({
                removing = false
                scope.launch {
                    if (withContext(Dispatchers.IO) { deck.remove(card) }) selection = null else error = "删除失败，请重试。"
                }
            }) { Text("删除卡片") } })
    }
}

@Composable
private fun PainterEditor(deck: PlanCards, done: () -> Unit) {
    var endpoint by remember { mutableStateOf("") }
    var model by remember { mutableStateOf("") }
    var secret by remember { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    val selected by produceState("") { value = withContext(Dispatchers.IO) { deck.model } }
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    fun apply(remove: Boolean) {
        if (saving) return
        saving = true
        scope.launch {
            val ok = withContext(Dispatchers.IO) { if (remove) deck.disconnect() else deck.configure(endpoint, model, secret) }
            saving = false
            if (ok) { secret = ""; done() } else error = true
        }
    }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text(if (selected.isBlank()) "当前使用本机插画" else "优先使用 $selected", style = MaterialTheme.typography.titleMedium) }
        item { Text("制卡时只发送场景、光线等画面描述。绘图可能产生服务费。未配置或出图失败时保留本机插画。支持返回 Base64 图片的 OpenAI 兼容接口。") }
        item { OutlinedTextField(endpoint, { endpoint = it }, Modifier.fillMaxWidth(), singleLine = true, enabled = !saving,
            label = { Text("绘图接口完整地址") }, placeholder = { Text("https://…/v1/images/generations") }) }
        item { OutlinedTextField(model, { model = it }, Modifier.fillMaxWidth(), singleLine = true, enabled = !saving, label = { Text("绘图模型名称") }) }
        item { OutlinedTextField(secret, { secret = it }, Modifier.fillMaxWidth(), singleLine = true, enabled = !saving,
            label = { Text("绘图 API 密钥") }, visualTransformation = PasswordVisualTransformation()) }
        if (error) item { Text("未能保存，请检查 HTTPS 地址、模型名称和密钥。", color = MaterialTheme.colorScheme.error) }
        item { Button({ apply(false) }, Modifier.fillMaxWidth(), enabled = !saving) { Text("保存并用于新卡") } }
        if (selected.isNotBlank()) item { TextButton({ apply(true) }, enabled = !saving) { Text("移除配置，改用本机插画") } }
    }
}
