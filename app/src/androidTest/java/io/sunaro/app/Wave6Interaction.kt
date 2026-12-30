// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo as Node
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import io.sunaro.app.core.letters.Letter
import io.sunaro.app.core.letters.Mailbox
import io.sunaro.app.ui.letters.LetterStream
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.core.brain.ReasoningEffort
import io.sunaro.app.ui.home.titleId
import io.sunaro.app.core.vault.SentAttachment
import io.sunaro.app.core.brain.isTemporaryChat
import io.sunaro.app.core.connectors.HubApp
import io.sunaro.app.core.emanator
import io.sunaro.app.core.plans.PlanDiscussion
import io.sunaro.app.core.session.SessionScope
import io.sunaro.app.core.vault.LocalAttachment
import io.sunaro.app.core.vault.LocalDocumentParser
import io.sunaro.app.core.vault.LocalVaultRepository
import io.sunaro.app.ui.components.previewLabel
import io.sunaro.app.ui.home.Feature
import io.sunaro.app.ui.home.FeaturePins
import io.sunaro.app.ui.home.HomeDrawerContainer
import io.sunaro.app.ui.letters.ConnectorChat
import io.sunaro.app.ui.letters.LettersScreen
import io.sunaro.app.ui.letters.LocalMailConversation
import io.sunaro.app.ui.settings.SettingsScreen
import io.sunaro.app.ui.shell.*
import java.io.File

private fun Context.retryDocument() = File(cacheDir, "exports/wave6-retry.txt")

/** Only the Android picker and permission response are substituted. The reader sees a real content URI. */
private class Wave6Picker(private val context: Context) : ActivityResultRegistryOwner {
    override val activityResultRegistry = object : ActivityResultRegistry() {
        override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
            input: I, options: ActivityOptionsCompat?) {
            when (contract) {
                is ActivityResultContracts.StartActivityForResult -> {
                    check((input as Intent).action == Intent.ACTION_OPEN_DOCUMENT)
                    val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", context.retryDocument())
                    dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(uri))
                }
                is ActivityResultContracts.RequestPermission -> {
                    check(input == Manifest.permission.RECORD_AUDIO)
                    dispatchResult(requestCode, Activity.RESULT_CANCELED, null)
                }
                else -> error("Unexpected external activity")
            }
        }
    }
}

// Mount the real Nim timeline without sending anything or editing the user's mailbox.
private var previewMailbox by mutableStateOf<Mailbox?>(null)

/** LiveVisionLab, nimInteraction=wave6. Exercise the production pages at 320dp and 130% font scale. */
@Composable
internal fun Wave6Host(vm: SunaroViewModel, chat: ConnectorChat) {
    var collapsed by remember { mutableStateOf(false) }
    var tab by remember { mutableStateOf(MainTab.HOME) }
    var settings by remember { mutableStateOf(false) }
    val context = LocalContext.current
    // Other lab modes can grant media permissions. This scenario never opens a real capture device.
    val denied = remember(context) {
        object : ContextWrapper(context) {
            override fun checkSelfPermission(permission: String): Int = when (permission) {
                Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA -> PackageManager.PERMISSION_DENIED
                else -> super.checkSelfPermission(permission)
            }
        }
    }
    val width = LocalWindowInfo.current.containerSize.width
    if (width <= 0) return
    val phase = when {
        settings -> ShellPhase.SETTINGS
        tab == MainTab.NIM -> ShellPhase.LETTERS
        else -> ShellPhase.HOME
    }
    CompositionLocalProvider(
        LocalContext provides denied,
        LocalDensity provides Density(width / 320f, 1.3f),
        LocalActivityResultRegistryOwner provides remember(context) { Wave6Picker(context) },
        LocalMailConversation provides chat
    ) {
        val fixture = previewMailbox
        if (fixture != null) Column(Modifier.fillMaxSize()) {
            LetterStream(fixture, shape = 0, read = null, inspect = {}, project = {}, reply = {},
                research = {}, dismiss = {}, follow = {})
        } else PageDeck(phase, tab == MainTab.TOOLS) { page, tools ->
            val active = if (page == ShellPhase.LETTERS) MainTab.NIM else if (tools) MainTab.TOOLS else MainTab.HOME
            CompositionLocalProvider(LocalNavigation provides MainNavigation(active, collapsed, { collapsed = !collapsed }) { tab = it }) {
                when (page) {
                    ShellPhase.SETTINGS -> SettingsScreen(vm, onBack = { settings = false }, onOpenThemeGallery = {})
                    ShellPhase.LETTERS -> LettersScreen(vm, connector = chat) { tab = MainTab.HOME }
                    else -> HomeDrawerContainer(showToolGuide = false, onToolGuide = {}, vm = vm,
                        onOpenSettings = { settings = true }, onOpenWorld = {},
                        onLetters = { tab = MainTab.NIM }, onNimQuery = { _, _ -> error("Unexpected handoff") })
                }
            }
        }
    }
}

private fun NimInteraction.label(id: Int) = activity.getString(id)

private fun NimInteraction.backTo(id: Int) {
    lab.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
    node(label(id))
    automation.waitForIdle(300, 4_000)
    check(!activity.isFinishing)
}

private fun NimInteraction.tabNode(tab: MainTab): Node {
    val title = label(tab.label)
    // The Nim header and All Features heading can repeat a tab's label.
    return checkNotNull(nodes().filter { it.contentDescription?.toString() == title && it.text.isNullOrBlank() }.maxByOrNull { it.rect().bottom })
}

private fun NimInteraction.checkBar(selected: MainTab) {
    waitFor("navigation tabs") {
        MainTab.entries.all { tab ->
            val title = label(tab.label)
            nodes().any { it.contentDescription?.toString() == title && it.text.isNullOrBlank() }
        }
    }
    automation.waitForIdle(350, 4_000)
    val tabs = MainTab.entries.map { tabNode(it) }
    val bounds = tabs.map { it.rect() }
    val unit = activity.window.decorView.width / 320f
    check(bounds.all { it.height() in (44 * unit).toInt()..(49 * unit).toInt() })
    check(bounds.all { !it.isEmpty } && bounds.zipWithNext().all { (a, b) -> a.right <= b.left })
    val center = activity.window.decorView.width / 2
    check(kotlin.math.abs(bounds[1].centerX() - center) <= 1)
    check(kotlin.math.abs(bounds.first().centerX() + bounds.last().centerX() - center * 2) <= 2)
    check(tabs.map { node -> generateSequence(node) { it.parent }.any { it.isSelected } } ==
        MainTab.entries.map { it == selected })
    check(node("input").rect().bottom <= bounds.minOf { it.top })
}

private fun NimInteraction.switchTo(tab: MainTab) {
    val r = tabNode(tab).rect()
    gesture(r.centerX(), r.centerY(), r.centerY())
    checkBar(tab)
}

private fun NimInteraction.planEntry(plus: Int) {
    tapIn(label(R.string.ui_home_tools_plan_cards))
    node(label(R.string.ui_plan_collection_artwork_settings))
    check(find(label(R.string.ui_compact_navigation_home)) == null)
    tapIn(label(R.string.ui_plan_collection_artwork_settings))
    node(label(R.string.ui_plan_collection_card_artwork))
    backTo(R.string.ui_plan_collection_artwork_settings)
    backTo(plus)
}

/** Seed just the two finished bubbles. Only tapping Create may store the plan. */
private fun NimInteraction.saveHomePlan() {
    val core = activity.emanator()
    val home = core.conversation
    val deck = core.planCards
    check(deck.model.isEmpty() && deck.shelf.value.cards.isEmpty())
    val original = home.activeSessionId.value
    val id = core.sessions.createSession(SessionScope.MAIN).id
    val title = "Study plan " + id.takeLast(5)
    val lines = listOf(
        ChatLine(role = ChatRole.USER, text = "Make me a study plan"),
        ChatLine(role = ChatRole.ASSISTANT, text = "$title\n1. Read a chapter\n2. Review the exercises",
            tags = mapOf("persona" to "DEFAULT", "planSource" to id))
    )
    val offer = requireNotNull(PlanDiscussion.offer(id, lines))
    try {
        check(core.sessions.saveLines(id, SessionScope.MAIN, lines))
        home.switchSession(id)
        waitFor("plan source") { home.currentPlan(offer) }
        node(label(R.string.ui_plan_collection_create_card_2))
        waitFor("plan prose") { nodes().any { it.text?.contains("Review the exercises") == true } }
        check(nodes().none { node ->
            listOf("要点概览", "计划与步骤", "日程与步骤", "Key points", "Schedule and steps").any {
                node.text?.contains(it) == true
            }
        })
        check(deck.shelf.value.cards.isEmpty())
        tapIn(label(R.string.ui_plan_collection_create_card_2))
        waitFor("one saved card") { deck.shelf.value.cards.singleOrNull()?.body == offer.body }
        switchTo(MainTab.NIM)
        tapIn(label(R.string.ui_home_tools_plan_cards))
        tapIn(title)
        node(label(R.string.ui_plan_collection_quote_home))
        backTo(R.string.ui_plan_collection_artwork_settings)
        backTo(R.string.nim_compose_tools)
        switchTo(MainTab.HOME)
    } finally {
        home.switchSession(original)
        home.deleteSession(id)
        deck.shelf.value.cards.singleOrNull { it.id == offer.id }?.let { check(deck.remove(it)) }
    }
}

// The query can be identical to the translated title. Only the card exposes the pin action.
private fun NimInteraction.selectFeature(feature: Feature, pin: Boolean = false) {
    val title = label(feature.title)
    var card: Node? = null
    waitFor("feature card $title") {
        card = nodes().firstOrNull { it.contentDescription?.toString() == title }
            ?.let { generateSequence(it) { node -> node.parent }.firstOrNull { node -> node.isLongClickable } }
        card != null
    }
    check(checkNotNull(card).performAction(if (pin) Node.ACTION_LONG_CLICK else Node.ACTION_CLICK))
    automation.waitForIdle(250, 4_000)
}

private fun NimInteraction.searchAndPin() {
    switchTo(MainTab.TOOLS)
    val pins = FeaturePins(activity.emanator().store)
    val initial = pins.load()
    val pinned = Feature.PLANS.name in initial
    try {
        type("计划卡包")
        var ime = false
        lab.runOnMainSync {
            ime = ViewCompat.getRootWindowInsets(activity.window.decorView)
                ?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        if (ime) waitFor("search hides navigation") { find(label(R.string.ui_compact_navigation_home)) == null }
        selectFeature(Feature.PLANS, pin = true)
        waitFor("persist pin change") { (Feature.PLANS.name in pins.load()) != pinned }
        tapIn(label(R.string.ui_features_clear))
        checkBar(MainTab.TOOLS)
        type("PLAN CARDS")
        selectFeature(Feature.PLANS, pin = true)
        waitFor("restore pin") { pins.load() == initial }
        tapIn(label(R.string.ui_features_clear))
        checkBar(MainTab.TOOLS)
        backTo(R.string.cd_attach)
    } finally {
        if (pins.load() != initial) check(pins.toggle(Feature.PLANS) == initial)
    }
}

private fun NimInteraction.openVault(plus: Int) {
    tapIn(label(plus))
    val sheet = waitForSheet(label(if (plus == R.string.cd_attach) R.string.ui_home_attachments_add_attachment
        else R.string.nim_inbox_tools))
    tapIn(label(R.string.ui_vault_title), sheet)
    waitForSheet(label(R.string.ui_vault_title))
}

private fun NimInteraction.checkTray(file: LocalAttachment) {
    node(file.previewLabel())
    check("https://" !in visibleText())
    check(find(label(R.string.ui_vault_retry)) == null)
    tapIn(file.previewLabel())
    val sheet = waitForSheet(file.title)
    check("https://" !in visibleText(sheet))
    checkNotNull(scrollToIn(file.excerpt, sheet))
    backTo(R.string.ui_home_attachments_remove_attachment)
    tapIn(label(R.string.ui_home_attachments_remove_attachment))
    waitFor("remove from tray") { find(label(R.string.ui_home_attachments_remove_attachment)) == null }
}

private fun NimInteraction.attachments() {
    val vault = LocalVaultRepository(activity.emanator().store)
    check(vault.list().isEmpty()) { "Use an empty preview vault" }
    openVault(R.string.cd_attach)
    node(label(R.string.ui_vault_empty))
    backTo(R.string.cd_attach)
    val retry = activity.retryDocument()
    retry.parentFile!!.mkdirs()
    check(retry.createNewFile())
    try {
        tapIn(label(R.string.cd_attach))
        tapIn(label(R.string.ui_home_attachments_files), waitForSheet(label(R.string.ui_home_attachments_add_attachment)))
        node(label(R.string.ui_vault_retry))
        retry.writeText("Local retry fixture")
        tapIn(label(R.string.ui_vault_retry))
        checkTray(LocalDocumentParser.read(retry.name, retry.inputStream()))
    } finally {
        check(retry.delete())
    }

    val fixture = LocalDocumentParser.read("review.txt", "Local vault fixture".byteInputStream())
    vault.save(listOf(fixture), temporary = false)
    val entry = vault.list().single()
    check(entry.sha256 == fixture.digest)
    try {
        switchTo(MainTab.TOOLS)
        type("Data vault")
        selectFeature(Feature.VAULT)
        waitForSheet(label(R.string.ui_vault_title))
        backTo(R.string.ui_features_clear)
        checkBar(MainTab.TOOLS)
        selectFeature(Feature.VAULT)
        waitForSheet(label(R.string.ui_vault_title))
        node(fixture.title)
        tapIn(label(R.string.ui_vault_reuse))
        checkBar(MainTab.HOME)
        checkTray(fixture)
        for (plus in listOf(R.string.cd_attach, R.string.nim_compose_tools)) {
            if (plus == R.string.nim_compose_tools) switchTo(MainTab.NIM)
            openVault(plus)
            node(fixture.title)
            tapIn(label(R.string.ui_vault_reuse))
            checkTray(fixture)
            check(vault.list().single() == entry)
        }
    } finally {
        vault.delete(entry.id)
    }
}

private fun NimInteraction.capabilities() {
    val app = HubApp.FEISHU
    val core = activity.emanator()
    val prompt = app.prompts().first()
    check(!app.connected(core.connectorHub.overview.value))
    val before = core.letters.state.value
    tapIn(label(R.string.ui_connected_apps_apps))
    val sheet = waitForSheet(label(R.string.ui_cap_hub_title))
    node(label(R.string.ui_cap_device_info))
    tapIn(label(R.string.ui_cap_skills), sheet)
    node(label(R.string.ui_cap_skill_info))
    tapIn(label(R.string.ui_cap_apps), sheet)
    tapIn(label(app.title), sheet)
    tapIn(label(R.string.ui_cap_try), waitForSheet(label(app.title)))
    waitFor("example in Nim draft") { find("input")?.text?.toString() == prompt }
    check(find(label(R.string.ui_cap_hub_title)) == null && core.letters.state.value.messages == before.messages)
    tapIn(label(R.string.action_send))
    fun dismissCard() {
        node(label(R.string.ui_cap_go))
        tapIn(label(R.string.ui_cap_later))
        waitFor("capability dismissed") { find(label(R.string.ui_cap_later)) == null }
    }
    dismissCard()
    switchTo(MainTab.HOME)
    val lines = core.conversation.lines.value
    sendInput(prompt)
    dismissCard()
    check(core.conversation.lines.value == lines && core.letters.state.value.messages == before.messages)
    check(!app.connected(core.connectorHub.overview.value) && core.letters.state.value.grants == before.grants)
}

private fun NimInteraction.settings() {
    switchTo(MainTab.TOOLS)
    type("Settings")
    selectFeature(Feature.SETTINGS)
    node(label(R.string.settings_back))
    waitFor("settings hides navigation") { find(label(R.string.ui_compact_navigation_home)) == null }
    tapIn(label(R.string.item_digest))
    tapIn(label(R.string.hub_title))
    val panel = waitForSheet(label(R.string.hub_title))
    for (tab in listOf(R.string.hub_settings, R.string.hub_study, R.string.hub_now)) {
        tapIn(label(tab), panel)
        waitFor("hub tab selected") { generateSequence(findIn(label(tab), panel)) { it?.parent }.any { it?.isSelected == true } }
        when (tab) {
            R.string.hub_settings -> node(label(R.string.hub_grant_explain))
            R.string.hub_study -> node(label(R.string.hub_method))
        }
    }
    backTo(R.string.section_info_sources)
    check(find(label(R.string.hub_study)) == null)
    backTo(R.string.settings_title)
    tapIn(label(R.string.item_memory))
    node(label(R.string.ui_cap_home_info))
    tapIn(label(R.string.ui_cap_nim))
    node(label(R.string.ui_cap_guide_example))
    checkNotNull(scrollToIn(label(R.string.ui_cap_summary)))
    tapIn(label(R.string.ui_cap_home_ai))
    checkNotNull(scrollToIn(label(R.string.ui_cap_home_info)))
}

private fun NimInteraction.quickThinking() {
    val settings = activity.emanator().settings
    val before = settings.current().brain.reasoningEffort
    val alternate = if (before == ReasoningEffort.MEDIUM) ReasoningEffort.LOW else ReasoningEffort.MEDIUM
    fun pill(): String {
        val suffix = activity.getString(R.string.ui_model_switch, "")
        return nodes().mapNotNull { it.contentDescription?.toString() }.first { it.endsWith(suffix) }
    }
    try {
        for (level in listOf(alternate, before)) {
            tapIn(pill())
            node(label(R.string.ui_model_level))
            check(find(label(R.string.spirit_title)) == null)
            tapIn(label(R.string.ui_model_level))
            tapIn(label(level.titleId))
            waitFor("selected thinking level") {
                settings.current().brain.reasoningEffort == level && find(label(R.string.ui_model_level)) == null
            }
            if (level != ReasoningEffort.DEFAULT) check(label(level.titleId) in pill())
        }
    } finally {
        if (settings.current().brain.reasoningEffort != before) {
            check(settings.update { it.copy(brain = it.brain.copy(reasoningEffort = before)) })
        }
    }
}

private fun NimInteraction.voiceSpacingAndPhoto() {
    val core = activity.emanator()
    val home = core.conversation
    val original = home.activeSessionId.value
    val id = core.sessions.createSession(SessionScope.MAIN).id
    try {
        val bitmap = android.graphics.Bitmap.createBitmap(90, 64, android.graphics.Bitmap.Config.ARGB_8888)
        val buffer = java.io.ByteArrayOutputStream()
        bitmap.eraseColor(0xffc39158.toInt())
        check(bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, buffer))
        bitmap.recycle()
        val file = LocalAttachment("sunrise.jpg", "image/jpeg", buffer.toByteArray())
        val preview = core.store.thumbnails.prepare(listOf(file), id, temporary = false)
        checkNotNull(core.store.thumbnails.read(preview.single()))
        val lines = listOf(
            ChatLine(role = ChatRole.USER, text = "Look", tags = SentAttachment.tags(preview)),
            ChatLine(role = ChatRole.ASSISTANT, text = "Spoken reply",
                tags = mapOf("source" to "voice", "voiceExpanded" to "**Written detail**"))
        )
        check(core.sessions.saveLines(id, SessionScope.MAIN, lines))
        home.switchSession(id)
        node("Written detail")
        automation.waitForIdle(400, 4_000)
        val gap = node("Written detail").rect().top - node("Spoken reply").rect().bottom
        check(kotlin.math.abs(gap - activity.window.decorView.width * 24f / 320f) <= 2)
        tapIn(file.title)
        node(label(R.string.action_close))
        backTo(R.string.cd_attach)
        nimAttachmentPreviews(file.bytes)
    } finally {
        home.switchSession(original)
        home.deleteSession(id)
    }
}

private fun NimInteraction.nimAttachmentPreviews(jpeg: ByteArray) {
    val owner = "temporary-" + java.util.UUID.randomUUID()
    val cache = activity.emanator().store.thumbnails
    val images = List(6) { LocalAttachment("photo-$it.jpg", "image/jpeg", jpeg) }
    val doc = LocalDocumentParser.read("readme.txt", "Preview in Nim".byteInputStream())
    try {
        val previews = cache.prepare(images + doc, owner, temporary = true)
        val line = Letter("Review these", 1L, mine = true, chatOnly = true, attachments = previews)
        lab.runOnMainSync { previewMailbox = Mailbox(messages = listOf(line)) }
        val cells = images.map { node(it.title).rect() }
        check(cells.all { !it.isEmpty })
        for (row in cells.chunked(3)) {
            check(row.zipWithNext().all { (a, b) -> a.top == b.top && a.right <= b.left })
        }
        check(cells[0].bottom <= cells[3].top)
        tapIn(images.last().title)
        tapIn(label(R.string.action_close))
        tapIn(doc.title)
        node(doc.excerpt)
        tapIn(label(R.string.action_close))
    } finally {
        lab.runOnMainSync { previewMailbox = null }
        cache.clear(owner)
    }
    checkBar(MainTab.HOME)
}

internal fun NimInteraction.wave6() {
    val core = activity.emanator()
    check(core.brain.mode.value == BrainMode.MIMIC && core.letters.target() == null && !core.deepSeekChat.isReady())
    check(core.settings.current().persona == HomePersona.DEFAULT && !core.conversation.activeSessionId.value.isTemporaryChat)
    checkBar(MainTab.HOME)
    quickThinking()
    voiceSpacingAndPhoto()
    val before = node("input").rect()
    tapIn(label(R.string.nav_collapse))
    waitFor("navigation collapsed") { find(label(R.string.ui_compact_navigation_home)) == null }
    automation.waitForIdle(350, 4_000)
    val handle = node(label(R.string.nav_expand)).rect()
    val after = node("input").rect()
    check(after.bottom > before.bottom && handle.bottom <= after.top)
    check(after.left == before.left && after.right == before.right)
    tapIn(label(R.string.nav_expand))
    checkBar(MainTab.HOME)
    planEntry(R.string.cd_attach)
    saveHomePlan()
    searchAndPin()
    core.conversation.toggleTemporary()
    try {
        node(label(R.string.history_temporary_label))
        tapIn(label(R.string.cd_open_voice_live))
        node(label(R.string.ui_home_voice_video))
        waitFor("voice hides navigation") { find(label(R.string.ui_compact_navigation_home)) == null }
        check(find(label(R.string.live_intro)) == null)
        tapIn(label(R.string.ui_home_voice_video))
        waitForSheet(label(R.string.live_intro))
        backTo(R.string.ui_home_voice_end)
        backTo(R.string.cd_open_voice_live)
    } finally {
        if (core.conversation.activeSessionId.value.isTemporaryChat) core.conversation.toggleTemporary()
    }
    node(label(R.string.ui_home_tools_plan_cards))
    attachments()
    planEntry(R.string.nim_compose_tools)
    capabilities()
    settings()
    check(sent.isEmpty())
}
