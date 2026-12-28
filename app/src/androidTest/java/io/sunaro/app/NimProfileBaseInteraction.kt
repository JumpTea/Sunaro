// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import android.os.Bundle
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo as Node
import io.sunaro.app.core.emanator
import io.sunaro.app.core.letters.NimMemoryAudit
import io.sunaro.app.core.profile.ProfileLanguage
import io.sunaro.app.core.profile.ProfileSchedulePreset
import io.sunaro.app.core.profile.ProfileSurface
import io.sunaro.app.core.profile.UserProfileStore

private const val NAME = "云帆七号"
private const val MASTER = "启用全局用户画像底座"
private const val CLEAR = "清空画像底座"
private const val BASE = "全局用户画像底座"
private const val ISOLATED = "Nim 专属隔离记忆"
private const val MAIL = "邮件回复先给结论"
private const val CALENDAR = "我偏好日程提醒提前十五分钟"
private const val HOME = "周末上午不排会"
private const val SHARING = "共享范围：默认 AI、Nim 个人智能体、大肥鱼"

/** Only the production editor writes the profile. The lab reads back both memory and disk. */
internal fun NimInteraction.profileBase() {
    val core = activity.emanator()
    val store = core.profileBase
    val file = core.store.fileFor(UserProfileStore.FILE_KEY)
    val initial = store.current
    val mailbox = core.letters.state.value
    val facts = core.memory.profile.value.facts.toList()
    val originals = mailbox.memory.saved.associateBy { it.id }
    check(originals.size == 2 && originals.values.map { it.text }.toSet() == setOf(MAIL, CALENDAR))
    check(facts.any { it.summary == HOME })
    check(!initial.enabled && !initial.hasContent() && !store.unreadable.value && !file.exists())
    fun checkMemories() {
        val current = core.letters.state.value
        check(current.memory.saved.associateBy { it.id } == originals && current.memory == mailbox.memory)
        check(current.messages == mailbox.messages && core.memory.profile.value.facts == facts)
    }

    waitForWithScroll("disabled profile in settings", 8, collect = true) { BASE in it && "未启用" in it }
    val settings = checkNotNull(scrollToIn("编辑画像底座")).windowId
    val editor = openProfileEditor(settings, "编辑画像底座")
    val master = profileSwitch(editor, MASTER)
    check(!master.isChecked && master.isEnabled) { "unexpected profile default" }
    tapIn(MASTER, editor)
    waitFor("profile enabled in draft") { findIn(MASTER, editor)?.switchRow()?.isChecked == true }
    enterProfileName(editor, "demo@example.invalid")
    tapIn("保存", editor)
    waitForWithScroll("email rejection", 4, forward = false, windowId = editor) {
        "称呼不能包含邮箱地址" in it
    }
    check(store.current == initial && !file.exists())
    shot("profile-base-invalid")

    enterProfileName(editor, NAME)
    tapIn(ProfileLanguage.ZH_CN.label, editor)
    waitFor("language chip selected") {
        val node = findIn(ProfileLanguage.ZH_CN.label, editor)
        node != null && generateSequence(node) { it.parent }.takeWhile { it.windowId == editor }
            .any { it.isCheckable && it.isChecked }
    }
    tapIn(ProfileSchedulePreset.SHIFT_FLEX.label, editor)
    waitFor("schedule chip selected") {
        val node = findIn(ProfileSchedulePreset.SHIFT_FLEX.label, editor)
        node != null && generateSequence(node) { it.parent }.takeWhile { it.windowId == editor }
            .any { it.isCheckable && it.isChecked }
    }
    automation.waitForIdle(250, 3_000)
    val defaults = setOf(ProfileSurface.HOME_DEFAULT, ProfileSurface.NIM, ProfileSurface.WHALE)
    for (surface in ProfileSurface.entries) {
        check(profileSwitch(editor, surface.label).isChecked == (surface in defaults)) {
            "unexpected profile switch $surface"
        }
    }
    shot("profile-base-sharing")
    tapIn("保存", editor)
    waitFor("saved profile in settings") { store.current.enabled && nodesIn(settings).any() }
    val saved = store.current
    check(saved.generation > initial.generation && saved.preferredName == NAME)
    check(saved.language == ProfileLanguage.ZH_CN && saved.schedulePreset == ProfileSchedulePreset.SHIFT_FLEX) {
        "unexpected saved profile lang=${saved.language} sched=${saved.schedulePreset}"
    }
    check(!saved.sharePolicy.nativeExtra && !saved.sharePolicy.characterCard)
    check(saved.sharePolicy.includedNativeIds.isEmpty() && saved.sharePolicy.includedCardIds.isEmpty())
    check(NAME !in file.readBytes().toString(Charsets.UTF_8) && UserProfileStore(core.store).current == saved)
    for (surface in ProfileSurface.entries) {
        val block = store.snapshotFor(surface, "unapproved-fixture", "a".repeat(64)).block
        if (surface in defaults) {
            check("称呼：$NAME" in block && MAIL !in block && CALENDAR !in block && HOME !in block)
        } else check(block.isEmpty())
    }
    checkNotNull(scrollToIn(BASE, settings))
    waitForWithScroll("profile summary in settings", 4, collect = true, windowId = settings, predicate = ::hasProfile)
    shot("profile-base-settings")

    lab.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
    node("input")
    val explanation = explainMemory()
    check(BASE in explanation && ISOLATED in explanation)
    val profile = explanation.substringBefore(ISOLATED)
    check(hasProfile(profile) && MAIL !in profile && CALENDAR !in profile && HOME !in profile)
    val privatePart = explanation.substringAfter(ISOLATED).trim()
    check(NAME !in privatePart && BASE !in privatePart && NimMemoryAudit.BOUNDARY_NOTE in privatePart)
    checkMemories()
    shot("profile-base-nim-explain")

    sendInput("管理记忆")
    val title = activity.getString(R.string.nim_memories)
    val panel = waitForSheet(title)
    waitForWithScroll("profile on memory panel", 4, collect = true, windowId = panel) {
        BASE in it && hasProfile(it)
    }
    shot("profile-base-memory-panel")
    waitForWithScroll("isolated memory boundary", 6, collect = true, windowId = panel) {
        ISOLATED in it && NimMemoryAudit.BOUNDARY_NOTE in it
    }
    val reopened = openProfileEditor(panel, "编辑 / 清空画像底座")
    check(profileNameField(reopened).text?.toString() == NAME) { "lost saved name" }
    val confirm = activity.getString(R.string.setup_confirm)
    fun requestClear(): Int {
        tapIn(CLEAR, reopened)
        val dialog = waitForWindow("profile clear confirmation", confirm)
        check(dialog != reopened && findIn(CLEAR, dialog) != null && findIn(confirm, dialog)?.isEnabled == true)
        check(store.current == saved && file.exists())
        return dialog
    }
    tapIn(activity.getString(R.string.setup_cancel), requestClear())
    waitFor("clear cancelled") { findIn(CLEAR, reopened) != null }
    check(store.current == saved && UserProfileStore(core.store).current == saved)
    tapIn(confirm, requestClear())
    val cleared = waitForSheet(title)
    waitForWithScroll("profile disabled after clear", 5, forward = false, windowId = cleared) {
        "当前未启用" in it && NAME !in it
    }
    check(!store.current.enabled && !store.current.hasContent() && store.current.generation > saved.generation)
    check(!file.exists() && !store.unreadable.value)
    val reloaded = UserProfileStore(core.store)
    check(!reloaded.unreadable.value && !reloaded.current.enabled && !reloaded.current.hasContent())
    check(ProfileSurface.entries.all { store.snapshotFor(it).block.isEmpty() })
    shot("profile-base-cleared")
    tapIn(activity.getString(R.string.action_close), cleared)
    node("input")
    check(explainMemory() == privatePart)
    checkMemories()
}

private fun hasProfile(text: String): Boolean = "称呼：$NAME" in text && "语言：简体中文" in text &&
    "作息：${ProfileSchedulePreset.SHIFT_FLEX.label}" in text && text.lineSequence().any { it == SHARING }

private fun NimInteraction.openProfileEditor(parent: Int, button: String): Int {
    tapIn(button, parent)
    // The settings card, memory panel and editor all mention the profile in their titles.
    val window = waitForSheet(BASE)
    waitFor("profile editor footer") {
        window != parent && findIn(CLEAR, window) != null && findIn("保存", window) != null
    }
    return window
}

private fun Node.switchRow(): Node? = generateSequence(this) { it.parent }
    .firstOrNull { it.windowId == windowId && it.isCheckable }

private fun NimInteraction.profileSwitch(window: Int, label: String): Node =
    checkNotNull(scrollToIn(label, window)?.switchRow()) { "missing profile switch $label" }

private fun NimInteraction.profileNameField(window: Int): Node {
    val label = checkNotNull(scrollToIn("称呼", window)) { "missing profile name field" }
    // The field description can be on a wrapper around the editable text node.
    return checkNotNull(nodesIn(window).firstOrNull { node ->
        !node.isPassword && node.isEnabled && node.actionList.any { it.id == Node.ACTION_SET_TEXT } &&
            (node == label || generateSequence(node.parent) { it.parent }.any { it == label } ||
                generateSequence(label.parent) { it.parent }.any { it == node })
    }) { "missing editable name control" }
}

private fun NimInteraction.enterProfileName(window: Int, value: String) {
    val field = profileNameField(window)
    check(field.performAction(Node.ACTION_SET_TEXT, Bundle().apply {
        putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
    })) { "cannot edit profile name" }
    waitFor("profile name changed") { profileNameField(window).text?.toString() == value }
}

private fun NimInteraction.explainMemory(): String {
    say("你记住了什么？")
    var answer: String? = null
    waitFor("Nim memory explanation with all three sources") {
        answer = nodes().mapNotNull { it.text?.toString() }.firstOrNull {
            MAIL in it && CALENDAR in it && HOME in it && "来自手动添加 · 用于：邮件与拟稿" in it &&
                "来自对话学习 · 用于：日程与待办" in it && "来自主页共享" in it && NimMemoryAudit.BOUNDARY_NOTE in it
        }
        answer != null
    }
    return checkNotNull(answer).trim()
}
