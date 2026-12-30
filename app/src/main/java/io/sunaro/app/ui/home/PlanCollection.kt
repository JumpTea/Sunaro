// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.compose.ui.res.stringResource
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.core.brain.isTemporaryChat
import io.sunaro.app.core.plans.*
import io.sunaro.app.ui.components.ChromeIconButton
import io.sunaro.app.ui.shell.ChatHeader
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.rememberActionHaptic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Base64
import java.util.Date

@Composable
internal fun PlanButton(open: () -> Unit, modifier: Modifier = Modifier) {
    val tap = rememberActionHaptic()
    ChromeIconButton(SunaroIcons.Plans, stringResource(R.string.ui_home_tools_plan_cards),
        { tap(); open() }, modifier = modifier, size = ChatHeader.action, iconSize = 21.dp,
        container = androidx.compose.ui.graphics.Color.Transparent)
}

@Composable
internal fun PlanPrompt(
    vm: SunaroViewModel,
    offer: PlanOffer,
    resolve: suspend (Boolean) -> Boolean = { accept ->
        vm.core.planCards.resolve(offer, accept) { vm.core.conversation.currentPlan(offer) }
    },
    open: () -> Unit
) {
    val deck = vm.core.planCards
    val shelf by deck.shelf.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var deciding by remember(offer) { mutableStateOf(false) }
    if (shelf.cards.any { it.id == offer.id }) {
        TextButton(onClick = open) { Text(stringResource(R.string.ui_plan_collection_saved_plan_cards)) }
        return
    }
    if (!shelf.pending(offer)) return
    fun choose(accept: Boolean) {
        if (deciding) return
        deciding = true
        scope.launch {
            val ok = withContext(Dispatchers.IO) { resolve(accept) }
            if (!ok) vm.showBanner(uiString(R.string.ui_plan_collection_plan_changed_could_not_be))
            deciding = false
        }
    }
    val materials = LocalSunaroVisuals.current.materials
    Column(Modifier.fillMaxWidth().padding(top = 12.dp).clip(SunaroRadius.Lg)
        .background(materials.card)) {
        PlanIllustration(PlanArt.from(offer.title + "\n" + offer.body), Modifier.fillMaxWidth().height(88.dp))
        Text(stringResource(R.string.ui_plan_collection_create_card), Modifier.padding(16.dp, 12.dp, 16.dp, 4.dp),
            style = MaterialTheme.typography.titleSmall)
        Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { choose(false) }, enabled = !deciding) { Text(stringResource(R.string.ui_plan_collection_not_now)) }
            Button(onClick = { choose(true) }, enabled = !deciding,
                colors = ButtonDefaults.buttonColors(containerColor = materials.ink, contentColor = materials.onInk)) {
                Text(stringResource(R.string.ui_plan_collection_create_card_2))
            }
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
    val homeAvailable = !session.isTemporaryChat && vm.settings.collectAsStateWithLifecycle().value.persona == HomePersona.DEFAULT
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
            error = if (toNim) uiString(R.string.ui_plan_collection_nim_busy_has_no_model) else uiString(R.string.ui_plan_collection_home_chat_changed_still_replying)
        }
    }
    Dialog(onDismissRequest = ::back, properties = DialogProperties(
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
                .imePadding().widthIn(max = 720.dp).padding(horizontal = 16.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = ::back) { Text(if (card == null && !settings) uiString(R.string.ui_plan_collection_close) else uiString(R.string.ui_plan_collection_back)) }
                    Text(if (settings) uiString(R.string.ui_plan_collection_card_artwork) else uiString(R.string.ui_home_tools_plan_cards), style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f))
                    if (!settings && card == null) {
                        val artwork = stringResource(R.string.ui_plan_collection_artwork_settings)
                        if (ChatHeader.current() == ChatHeader.COMPACT)
                            IconButton({ settings = true }) { SunaroIcon(SunaroIcons.Settings, artwork) }
                        else TextButton({ settings = true }) { Text(artwork) }
                    }
                    if (card != null) TextButton({ removing = true }) { Text(stringResource(R.string.ui_plan_collection_delete)) }
                }
                if (settings) PainterEditor(deck) { settings = false }
                else key(selection) {
                    LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(18.dp),
                        contentPadding = PaddingValues(vertical = 12.dp)) {
                        if (shelf.cards.isEmpty()) item {
                            PlanIllustration(PlanArt.from("旅行"), Modifier.fillMaxWidth().aspectRatio(2.15f).clip(RoundedCornerShape(24.dp)))
                            Text(stringResource(R.string.ui_plan_collection_talk_through_next_plan_home), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 18.dp))
                            Text(stringResource(R.string.ui_plan_collection_once_you_have_plan_tap), style = MaterialTheme.typography.bodyMedium)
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
                            FilledTonalButton({ quote(false) }, Modifier.weight(1f), enabled = homeAvailable,
                                contentPadding = PaddingValues(8.dp)) { Text(stringResource(R.string.ui_plan_collection_quote_home)) }
                            Button({ quote(true) }, Modifier.weight(1f), contentPadding = PaddingValues(8.dp)) { Text(stringResource(R.string.ui_plan_collection_quote_nim)) }
                        }
                        OutlinedButton({
                            todoFeedback = ""
                            error = ""
                            todoDraftText = PlanCardTodos.extractLines(card.body, card.title)
                                .joinToString("\n")
                                .take(600)
                            convertingTodos = true
                        }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.ui_plan_collection_convert_checklist)) }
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
                title = { Text(stringResource(R.string.ui_plan_collection_convert_checklist)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.ui_plan_collection_enter_one_task_per_line), style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(
                            todoDraftText,
                            { todoDraftText = it },
                            Modifier.fillMaxWidth(),
                            minLines = 3,
                            maxLines = 8,
                            label = { Text(stringResource(R.string.ui_plan_collection_tasks)) }
                        )
                        if (problem != null) {
                            Text(problem, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        if (nimPaused) {
                            Text(stringResource(R.string.ui_plan_collection_resume_nim_save_checklist), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                    }
                },
                dismissButton = { TextButton({ convertingTodos = false }) { Text(stringResource(R.string.ui_plan_collection_cancel)) } },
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
                                if (saved) todoFeedback = uiString(R.string.ui_plan_collection_saved_tasks_nim, lines.size)
                                else error = uiString(R.string.ui_plan_collection_could_not_save_check_task)
                            }
                        }
                    ) { Text(stringResource(R.string.ui_plan_collection_save_checklist)) }
                }
            )
        }
        if (removing && card != null) AlertDialog(onDismissRequest = { removing = false }, title = { Text(stringResource(R.string.ui_plan_collection_delete_plan_card)) },
            text = { Text(stringResource(R.string.ui_plan_collection_original_chat_any_quotes_you)) }, dismissButton = { TextButton({ removing = false }) { Text(stringResource(R.string.ui_plan_collection_cancel)) } },
            confirmButton = { TextButton({
                removing = false
                scope.launch {
                    if (withContext(Dispatchers.IO) { deck.remove(card) }) selection = null else error = uiString(R.string.ui_plan_collection_could_not_delete_try_again)
                }
            }) { Text(stringResource(R.string.ui_plan_collection_delete_card)) } })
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
        item { Text(if (selected.isBlank()) uiString(R.string.ui_plan_collection_using_local_artwork) else uiString(R.string.ui_plan_collection_prefer, selected), style = MaterialTheme.typography.titleMedium) }
        item { Text(stringResource(R.string.ui_plan_collection_only_visual_details_such_as)) }
        item { OutlinedTextField(endpoint, { endpoint = it }, Modifier.fillMaxWidth(), singleLine = true, enabled = !saving,
            label = { Text(stringResource(R.string.ui_plan_collection_full_image_endpoint_url)) }, placeholder = { Text("https://…/v1/images/generations") }) }
        item { OutlinedTextField(model, { model = it }, Modifier.fillMaxWidth(), singleLine = true, enabled = !saving, label = { Text(stringResource(R.string.ui_plan_collection_image_model_name)) }) }
        item { OutlinedTextField(secret, { secret = it }, Modifier.fillMaxWidth(), singleLine = true, enabled = !saving,
            label = { Text(stringResource(R.string.ui_plan_collection_image_api_key)) }, visualTransformation = PasswordVisualTransformation()) }
        if (error) item { Text(stringResource(R.string.ui_plan_collection_could_not_save_check_https), color = MaterialTheme.colorScheme.error) }
        item { Button({ apply(false) }, Modifier.fillMaxWidth(), enabled = !saving) { Text(stringResource(R.string.ui_plan_collection_save_new_cards)) } }
        if (selected.isNotBlank()) item { TextButton({ apply(true) }, enabled = !saving) { Text(stringResource(R.string.ui_plan_collection_remove_settings_use_local_artwork)) } }
    }
}
