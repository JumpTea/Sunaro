// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import android.app.Instrumentation
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo as Node
import io.sunaro.app.core.letters.MemorySource
import io.sunaro.app.core.letters.MemoryTaskScope
import io.sunaro.app.core.mail.MailDraft
import io.sunaro.app.ui.MainActivity
import io.sunaro.app.ui.letters.ConnectorChat
import java.io.File

/** Pixel gestures and accessibility text insertion, restricted to the preview emulator lab. */
internal class NimInteraction(val lab: Instrumentation, val activity: MainActivity,
    val chat: ConnectorChat, val sent: List<MailDraft>, private val calendar: MeetingCalendarLab?) {
    val automation = lab.uiAutomation
    private val output = File(activity.cacheDir, "interaction").apply { mkdirs() }
    private val trace = File(output, "steps.txt")
    private fun log(label: String) = trace.appendText("$label calls=${sent.size}\n")
    fun shot(label: String) {
        Thread.sleep(350)
        val bitmap = checkNotNull(automation.takeScreenshot())
        File(output, "$label.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        log(label)
    }
    fun waitFor(label: String, timeoutMs: Long = 8_000, predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        while (true) {
            if (predicate()) return
            if (SystemClock.uptimeMillis() >= deadline) error(label)
            Thread.sleep(100)
        }
    }
    private fun Node.all(): Sequence<Node> = sequence {
        yield(this@all)
        for (i in 0 until childCount) getChild(i)?.let { yieldAll(it.all()) }
    }
    fun nodes(): Sequence<Node> {
        // Refreshing a child does not evict cached Compose parents or offscreen siblings.
        if (android.os.Build.VERSION.SDK_INT >= 33) automation.clearCache()
        val root = automation.rootInActiveWindow?.takeIf { it.packageName == activity.packageName }
            ?: return emptySequence()
        // A fresh tree already includes prefetched descendants. Refreshing each one makes
        // hundreds of extra binder calls and can mix different scroll positions in a snapshot.
        return root.all().filter { it.isVisibleToUser }
    }
    fun find(label: String): Node? {
        val all = nodes().toList()
        if (label == "input") {
            val editable = all.filter { !it.isPassword && (it.isEditable || it.actionList.any { a -> a.id == Node.ACTION_SET_TEXT }) }
            val prompts = setOf(activity.getString(R.string.mail_prompt), activity.getString(R.string.nim_local_prompt))
            return editable.firstOrNull { it.contentDescription?.toString() in prompts } ?: editable.firstOrNull()
        }
        return all.firstOrNull { it.text?.toString() == label || it.contentDescription?.toString() == label }
    }
    fun node(label: String): Node {
        var match: Node? = null
        waitFor("missing $label") { match = find(label); match != null }
        return checkNotNull(match)
    }
    private fun editorEmpty(): Boolean {
        val input = find("input") ?: return false
        return input.text?.toString().orEmpty().isEmpty() &&
            find(activity.getString(R.string.action_send)) == null && find("语音输入") != null
    }
    fun Node.rect() = Rect().also { getBoundsInScreen(it) }
    fun gesture(x: Int, from: Int, to: Int, ms: Long = 70) {
        val down = SystemClock.uptimeMillis()
        fun inject(type: Int, y: Int) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), type, x.toFloat(), y.toFloat(), 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            check(automation.injectInputEvent(event, true))
            event.recycle()
        }
        inject(MotionEvent.ACTION_DOWN, from)
        if (from != to) {
            for (i in 1..14) {
                Thread.sleep(ms / 14)
                inject(MotionEvent.ACTION_MOVE, from + (to - from) * i / 14)
            }
            if (ms > 200) Thread.sleep(140)
        } else Thread.sleep(ms)
        inject(MotionEvent.ACTION_UP, to)
        Thread.sleep(350)
    }
    fun tap(label: String) {
        val r = node(label).rect()
        log("tap $label $r")
        gesture(r.centerX(), r.centerY(), r.centerY())
    }
    private fun bottom() {
        val w = activity.window.decorView.width
        val h = activity.window.decorView.height
        gesture(w / 2, h * 7 / 10, h * 3 / 10, 350)
    }
    fun nodesIn(windowId: Int?): Sequence<Node> =
        nodes().filter { windowId == null || it.windowId == windowId }
    fun findIn(label: String, windowId: Int? = null): Node? =
        nodesIn(windowId).firstOrNull { it.text?.toString() == label || it.contentDescription?.toString() == label }
    private fun verticalScroller(windowId: Int?, action: Int): Node? {
        val direction = if (action == Node.ACTION_SCROLL_FORWARD) Node.AccessibilityAction.ACTION_SCROLL_DOWN
            else Node.AccessibilityAction.ACTION_SCROLL_UP
        val candidates = nodesIn(windowId).filter { node ->
            val actions = node.actionList
            val vertical = direction in actions || (actions.any { it.id == action } &&
                Node.AccessibilityAction.ACTION_SCROLL_LEFT !in actions && Node.AccessibilityAction.ACTION_SCROLL_RIGHT !in actions)
            vertical && !node.isEditable && node.rect().height() > 100
        }.toList()
        // Compose ModalBottomSheet can expose scroll actions on an outer sheet container that is
        // taller than the inner Column(verticalScroll). Prefer the inner isScrollable container.
        return candidates.filter { it.isScrollable }.minByOrNull { it.rect().height() }
            ?: candidates.minByOrNull { it.rect().height() }
    }

    fun scrollView(forward: Boolean, windowId: Int? = null): Boolean {
        val action = if (forward) Node.ACTION_SCROLL_FORWARD else Node.ACTION_SCROLL_BACKWARD
        // After a sheet changes size the accessibility tree can briefly lack scroll actions.
        val scrollable = verticalScroller(windowId, action) ?: run {
            lab.waitForIdleSync()
            automation.waitForIdle(250, 2_000)
            verticalScroller(windowId, action) ?: return false
        }
        val beforeText = visibleText(windowId)
        val beforeFirst = nodesIn(windowId).firstOrNull { !it.text.isNullOrBlank() }?.rect()?.top
        val beforeLast = nodesIn(windowId).lastOrNull { !it.text.isNullOrBlank() }?.rect()?.bottom
        val directional = if (forward) Node.AccessibilityAction.ACTION_SCROLL_DOWN else Node.AccessibilityAction.ACTION_SCROLL_UP
        var moved = false
        if (windowId != null && forward) {
            val dm = activity.resources.displayMetrics
            val bounds = scrollable.rect()
            val left = bounds.left.coerceAtLeast(16)
            val right = bounds.right.coerceAtMost(dm.widthPixels - 16)
            val safeTop = bounds.top.coerceAtLeast(16)
            val safeBottom = bounds.bottom.coerceAtMost(dm.heightPixels - 16)
            val h = safeBottom - safeTop
            if (right > left && h > 120) {
                val x = (left + right) / 2
                val top = safeTop + h / 10
                val bottom = safeBottom - h / 10
                moved = runCatching { gesture(x, bottom, top, 140); true }.getOrDefault(false)
            }
            if (!moved) {
                moved = scrollable.performAction(directional.id) || scrollable.performAction(action)
            }
        } else {
            moved = scrollable.performAction(directional.id) || scrollable.performAction(action)
        }
        if (!moved) return false
        automation.waitForIdle(150, 1_200)
        val afterText = visibleText(windowId)
        val afterFirst = nodesIn(windowId).firstOrNull { !it.text.isNullOrBlank() }?.rect()?.top
        val afterLast = nodesIn(windowId).lastOrNull { !it.text.isNullOrBlank() }?.rect()?.bottom
        return afterText != beforeText || afterFirst != beforeFirst || afterLast != beforeLast
    }
    fun visibleText(windowId: Int? = null): String =
        nodesIn(windowId).mapNotNull { it.text?.toString() }.joinToString("\n")
    fun waitForWindow(label: String, anchor: String): Int = waitForWindow(label) {
        it.text?.toString()?.contains(anchor) == true || it.contentDescription?.toString()?.contains(anchor) == true
    }
    // A sheet's fixed heading distinguishes it from a like-named button in the previous window.
    fun waitForSheet(title: String): Int = waitForWindow("missing sheet $title") {
        it.text?.toString() == title && androidx.core.view.accessibility.AccessibilityNodeInfoCompat.wrap(it).isHeading
    }
    private fun waitForWindow(label: String, matches: (Node) -> Boolean): Int {
        var windowId: Int? = null
        waitFor(label) {
            windowId = nodes().firstOrNull(matches)?.windowId
            windowId != null
        }
        automation.waitForIdle(250, 4_000)
        return checkNotNull(windowId)
    }
    fun scrollToIn(label: String, windowId: Int? = null, maxScrolls: Int = 10): Node? {
        findIn(label, windowId)?.let { return it }
        // A full backward page can split a multi-line control. Make one last pass with
        // overlapping forward viewports from the top of a sheet.
        for (forward in if (windowId != null) listOf(true, false, true) else listOf(true, false)) {
            for (step in 0 until maxScrolls) {
                if (!scrollView(forward, windowId)) break
                findIn(label, windowId)?.let { return it }
            }
        }
        if (windowId == null) {
            findIn(activity.getString(R.string.nim_bottom), null)?.let { latestBtn ->
                val r = latestBtn.rect()
                gesture(r.centerX(), r.centerY(), r.centerY())
                automation.waitForIdle(250, 2_000)
                findIn(label, null)?.let { return it }
            }
            repeat(6) {
                findIn(label, null)?.let { return it }
                bottom()
            }
        }
        return findIn(label, windowId)
    }
    fun tapIn(label: String, windowId: Int? = null, maxScrolls: Int = 10) {
        automation.waitForIdle(250, 3_000)
        val target = checkNotNull(scrollToIn(label, windowId, maxScrolls)) { "missing $label" }
        val controls = generateSequence(target) { it.parent }.takeWhile { it.windowId == target.windowId }
            .filter { it.isClickable && it.isVisibleToUser }.toList()
        val control = controls.firstOrNull { it.isCheckable } ?: controls.firstOrNull()
        val r = target.rect()
        log("tap $label $r")
        if (control != null) {
            check(control.isEnabled) { "cannot click $label" }
            val clicked = control.performAction(Node.ACTION_CLICK)
            if (!clicked) {
                val bounds = control.rect()
                gesture(bounds.centerX(), bounds.centerY(), bounds.centerY())
            }
            automation.waitForIdle(250, 2_500)
        } else {
            gesture(r.centerX(), r.centerY(), r.centerY())
            automation.waitForIdle(250, 2_500)
        }
    }
    fun waitForWithScroll(
        label: String,
        maxScrolls: Int,
        forward: Boolean = true,
        collect: Boolean = false,
        windowId: Int? = null,
        predicate: (String) -> Boolean
    ) {
        val seen = linkedSetOf<String>()
        fun checkText(): Boolean {
            val current = visibleText(windowId)
            if (!collect) return predicate(current)
            seen += current
            return predicate(seen.joinToString("\n"))
        }
        var scrolls = 0
        repeat(maxScrolls + 4) {
            if (checkText()) return
            if (scrolls < maxScrolls && scrollView(forward, windowId)) scrolls++ else Thread.sleep(150)
        }
        waitFor(label) { checkText() }
    }
    fun type(text: String) {
        tap("input")
        automation.waitForIdle(250, 5000)
        check(node("input").performAction(Node.ACTION_SET_TEXT, Bundle().apply {
            putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }))
        waitFor("input text") { find("input")?.text?.toString() == text }
        automation.waitForIdle(250, 5000)
    }
    fun sendInput(text: String) {
        type(text)
        val label = activity.getString(R.string.action_send)
        // Synchronize with the final IME inset. Never retry a send gesture.
        automation.waitForIdle(350, 5000)
        waitFor("send ready") {
            find(label)?.isEnabled == true && find("input")?.text?.toString() == text
        }
        val sendNode = node(label)
        val r = sendNode.rect()
        log("tap $label $r")
        if (!sendNode.performAction(Node.ACTION_CLICK)) {
            gesture(r.centerX(), r.centerY(), r.centerY())
        }
        automation.waitForIdle(250, 4000)
    }
    fun say(text: String) {
        sendInput(text)
        waitFor("input consumed") { editorEmpty() }
        waitFor("busy") { !chat.busy }
        automation.waitForIdle(250, 4000)
    }
    private fun longReview() {
        val body = (1..54).joinToString("\n") { "第"+it+"行，逐行核对会议安排。" }
        lab.runOnMainSync { check(chat.accept("写邮件 lin@example.org 主题：会议记录 正文：" + body,
            io.sunaro.app.core.mail.HomeMailRequest.nim("写邮件 lin@example.org 主题：会议记录 正文：" + body))) }
        waitFor("draft") { !chat.busy && chat.reply != null }
        Thread.sleep(750)
        check(!chat.canConfirmInChat)
        repeat(8) { if (find("核对") == null) bottom() }
        tap("核对")
        node("请滚动核对完整邮件")
        shot("before")
        tap("确认发送")
        check(sent.isEmpty() && chat.reply != null)
        tap("继续修改")
        check(find("确认发送") == null)
        tap("核对")
        node("请滚动核对完整邮件")
        val box = nodes().first { it.text?.contains("发件人") == true }.rect()
        repeat(22) {
            if (find("确认发送邮件？") == null) {
                gesture(box.centerX(), box.centerY() + box.height()/4, box.centerY() - box.height()/4, 330)
            }
        }
        node("确认发送邮件？")
        shot("reviewed")
        tap("确认发送")
        waitFor("unknown") { sent.size == 1 && !chat.busy && chat.reply == null }
        check(sent.single().body == body)
        shot("unknown")
    }

    private fun meetingChange() {
        val core = (activity.application as io.sunaro.app.core.CoreHost).core
        val state = core.letters.state
        val board = core.letters.tasks
        val zone = java.time.ZoneId.systemDefault()
        val d1 = java.time.LocalDate.now(zone).plusDays(1)
        val d2 = java.time.LocalDate.now(zone).plusDays(2)
        val due1 = d1.atTime(14, 15).atZone(zone).toInstant().toEpochMilli()
        val due2 = d1.atTime(14, 0).atZone(zone).toInstant().toEpochMilli()
        val expectedNewDue = d2.atTime(15, 45).atZone(zone).toInstant().toEpochMilli()

        // Part 1: Reschedule a unique existing reminder in place (no duplicate created).
        check(kotlinx.coroutines.runBlocking {
            board.createErrand(io.sunaro.app.core.letters.NimErrand(
                io.sunaro.app.core.letters.TaskKind.REMINDER, "项目评审会", due1))
        })
        check(state.value.tasks.size == 1)
        say("查看最近邮件")
        say("把第一封邮件里的会议改期")
        waitFor("reschedule diff shown") {
            nodes().any { it.text?.contains("会议改期") == true && it.text?.contains("原提醒") == true && it.text?.contains("新提醒") == true }
        }
        shot("meeting-reschedule-diff")
        tap("确认更新原提醒")
        waitFor("rescheduled in place") {
            !chat.busy && chat.meetingChange?.applied == true && state.value.tasks.size == 1 &&
                state.value.tasks.single().due == expectedNewDue
        }
        shot("meeting-reschedule-done")

        // Part 2: Cancel with 2 matching reminders -> user must disambiguate.
        check(kotlinx.coroutines.runBlocking {
            board.createErrand(io.sunaro.app.core.letters.NimErrand(
                io.sunaro.app.core.letters.TaskKind.REMINDER, "项目评审会", due2))
        })
        check(state.value.tasks.size == 2)
        say("按第二封邮件取消会议提醒")
        waitFor("ambiguous cancel shown") {
            nodes().any { it.text?.contains("找到 2 条同名提醒") == true }
        }
        repeat(4) {
            if (nodes().none { it.text?.contains("项目评审会") == true && it.text?.contains("14:00") == true }) bottom()
        }
        shot("meeting-cancel-ambiguous")
        val firstCandidate = nodes().first { it.text?.contains("项目评审会") == true && it.text?.contains("14:00") == true }
        val r = firstCandidate.rect()
        gesture(r.centerX(), r.centerY(), r.centerY())
        if (find("确认取消原提醒") == null) bottom()
        node("确认取消原提醒")
        tap("确认取消原提醒")
        waitFor("only picked reminder cancelled") {
            !chat.busy && chat.meetingChange?.applied == true &&
                state.value.tasks.count { it.handled } == 1 &&
                state.value.tasks.count { !it.handled } == 1
        }
        shot("meeting-cancel-done")
        check(sent.isEmpty())
    }

    private fun chainSlot() {
        val core = (activity.application as io.sunaro.app.core.CoreHost).core
        val state = core.letters.state
        val zone = java.time.ZoneId.systemDefault()
        val tomorrow = java.time.LocalDate.now(zone).plusDays(1)
        fun at(hour: Int, minute: Int = 0) = tomorrow.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
        val reads = java.util.concurrent.atomic.AtomicInteger()
        chat.readSlots = { _, _ ->
            when (reads.incrementAndGet()) {
                1, 2 -> listOf(io.sunaro.app.core.hub.BusySlot(at(12, 0), at(13, 0)))
                else -> listOf(
                    io.sunaro.app.core.hub.BusySlot(at(12, 0), at(13, 0)),
                    io.sunaro.app.core.hub.BusySlot(at(13, 30), at(14, 0))
                )
            }
        }
        check(state.value.tasks.isEmpty() && !state.value.paused)
        say("查看最近邮件")

        sendInput("把第二封里的待办列出来，再给第一项找明天下午半小时")
        node("保存清单")
        node("只保存清单（不找空档）")
        shot("chain-preview")
        tap("保存清单")
        waitFor("checklist saved and slot proposed") {
            chat.capture == null && !chat.busy && state.value.tasks.size == 1 && chat.pendingSlot?.slot != null
        }
        check(chat.pendingSlot?.slot?.startAt == at(13, 0))
        check(chat.pendingSlot?.slot?.endAt == at(13, 30))
        node("核对日历草稿")
        shot("chain-slot")

        tap("换时间")
        waitFor("next slot proposed") { !chat.busy && chat.pendingSlot?.slot?.startAt == at(13, 30) }
        shot("chain-next")

        tap("核对日历草稿")
        waitFor("conflict blocked") { !chat.busy && chat.pendingSlot?.conflict == true }
        waitFor("conflict message") { nodes().any { it.text?.contains("这段时间已有安排，未打开日历") == true } }
        node("重新找空档")
        shot("chain-conflict")

        tap("重新找空档")
        waitFor("rescheduled slot proposed") {
            !chat.busy && chat.pendingSlot?.conflict == false && chat.pendingSlot?.slot?.startAt == at(14, 0)
        }
        shot("chain-rescheduled")

        tap("取消后续")
        waitFor("follow-up cancelled") { chat.pendingSlot == null }
        node("已取消后续空档安排，待办清单已保留。")
        check(state.value.tasks.size == 1)
        shot("chain-cancelled")
        check(sent.isEmpty())
    }

    private fun agendaNote() {
        val core = (activity.application as io.sunaro.app.core.CoreHost).core
        val notes = core.notes
        val state = core.letters.state
        val board = core.letters.tasks
        val initial = notes.index.value
        val open = notes.activeDoc.value
        check(state.value.tasks.isEmpty() && !state.value.paused)

        say("查看最近邮件")
        sendInput("把第二封邮件里的待办整理成清单")
        node("保存清单")
        tap("保存清单")
        waitFor("checklist saved") { chat.capture == null && !chat.busy && state.value.tasks.size == 1 }

        // Open agenda sheet and check off the first item.
        if (find("处理待办") == null) {
            repeat(6) {
                if (find("处理待办") == null) {
                    if (!scrollView(forward = false)) {
                        val w = activity.window.decorView.width
                        val h = activity.window.decorView.height
                        gesture(w / 2, h * 3 / 10, h * 7 / 10, 300)
                    }
                }
            }
            repeat(6) {
                if (find("处理待办") == null && !scrollView(forward = true)) {
                    bottom()
                }
            }
        }
        tap("处理待办")
        val agendaWindow = waitForSheet(activity.getString(R.string.nim_agenda))
        waitForWithScroll("agenda checkbox", maxScrolls = 6, forward = true, windowId = agendaWindow) { all ->
            all.contains("核对文案，保留原链接")
        }
        tapIn("核对文案，保留原链接", agendaWindow)
        waitFor("first item checked") { state.value.tasks.singleOrNull()?.checked == setOf(0) }
        shot("agenda-checked")
        tap(activity.getString(R.string.action_close))
        automation.waitForIdle(250, 4000)

        // Capture remaining pending item into a note.
        sendInput("把没完成的事存成笔记")
        node("保存笔记")
        val preview = checkNotNull(chat.capture)
        check(preview.agenda?.itemCount == 1)
        check(preview.initial.text.contains("确认排期"))
        check(!preview.initial.text.contains("核对文案，保留原链接"))
        shot("agenda-preview")

        tap("保存笔记")
        waitFor("agenda note saved") { !chat.busy && chat.capture == null && notes.index.value.notes.size == initial.notes.size + 1 }
        val note = notes.index.value.notes.single { meta -> initial.notes.none { it.id == meta.id } }
        check(notes.previewNote(note.id)?.content?.contains("确认排期") == true)
        check(notes.activeDoc.value == open)

        // Same-title decoy note must not hijack the receipt link.
        check(notes.importDraft(note.title, "另一篇同名笔记"))
        check(notes.activeDoc.value == open)
        tap("查看笔记")
        waitFor("exact agenda note opened") {
            notes.activeDoc.value.id == note.id && nodes().any { it.isEditable && it.text?.toString()?.contains("确认排期") == true }
        }
        shot("agenda-open")
        lab.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        node("语音输入")

        // Completing the last remaining item during preview must refuse saving stale content.
        val countBeforeStale = notes.index.value.notes.size
        sendInput("把没完成的事存成笔记")
        node("保存笔记")
        val currentTask = state.value.tasks.single()
        check(kotlinx.coroutines.runBlocking { board.act(currentTask, io.sunaro.app.core.letters.ErrandAction.Toggle(1)) })
        waitFor("all checked") { state.value.tasks.singleOrNull()?.handled == true }
        tap("保存笔记")
        waitFor("stale agenda rejected") { !chat.busy && chat.capture == null }
        check(notes.index.value.notes.size == countBeforeStale)
        node("待办已全部完成或已清空，未保存过期笔记。")
        shot("agenda-stale")
        check(sent.isEmpty())
    }

    private fun capture(home: Boolean) {
        val core = (activity.application as io.sunaro.app.core.CoreHost).core
        val notes = core.notes
        val state = core.letters.state
        val initial = notes.index.value
        val open = notes.activeDoc.value
        check(state.value.tasks.isEmpty() && !state.value.paused)
        fun replace(value: String) {
            val last = nodes().last { it.isEditable }.rect()
            gesture(last.centerX(), last.centerY(), last.centerY())
            automation.waitForIdle(300, 4000)
            val field = nodes().last { it.isEditable }
            check(field.performAction(Node.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
            }))
            waitFor("review updated") { nodes().any { it.isEditable && it.text?.toString() == value } }
            automation.waitForIdle(250, 4000)
        }
        if (home) {
            node("添加附件")
            sendInput("记笔记：周五要带转接头")
            node("保存笔记")
            check(chat.capture?.initial?.text == "周五要带转接头")
            check("周五" !in chat.question)
            shot("capture-home")
        } else {
            say("查看最近邮件")
            check(chat.rows.size == 3)
            sendInput("把第二封邮件存成笔记")
            node("保存笔记")
            check(chat.selected === chat.rows[1] && chat.capture?.initial?.title == "请确认设计稿")
            check(chat.capture?.initial?.text == chat.body?.text)
            shot("capture-note")
            tap("取消")
            waitFor("dismissed") { chat.capture == null && editorEmpty() }
            check(notes.index.value == initial && state.value.tasks.isEmpty())
            sendInput("把这封邮件存成笔记")
            node("保存笔记")
        }
        val updated = if (home) "周五要带转接头和投影线" else "周五评审，带上更新后的方案。"
        replace(updated)
        node("保存笔记")
        if (!home) shot("capture-edit")
        check(notes.index.value == initial && notes.activeDoc.value == open)
        tap("保存笔记")
        if (!home) {
            node("暂时无法读取原信，修改已保留。请稍后再试。")
            check(notes.index.value == initial && notes.activeDoc.value == open)
            check(nodes().any { it.isEditable && it.text?.toString() == updated })
            shot("capture-retry")
            tap("保存笔记")
        }
        waitFor("note committed once") { !chat.busy && chat.capture == null && notes.index.value.notes.size == initial.notes.size + 1 }
        val note = notes.index.value.notes.single { meta -> initial.notes.none { it.id == meta.id } }
        check(notes.previewNote(note.id)?.content == updated && notes.activeDoc.value == open)
        check(state.value.tasks.isEmpty() && sent.isEmpty())
        node("已存入本机笔记本。")
        if (home) {
            // Even a newer note with the same title must not hijack the shortcut.
            check(notes.importDraft(note.title, "另一篇同名笔记"))
            check(notes.activeDoc.value == open)
            tap("查看笔记")
            waitFor("right note opened") {
                notes.activeDoc.value.id == note.id && nodes().any { it.isEditable && it.text?.toString() == updated }
            }
            shot("capture-open")
            lab.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            node("发起语音通话")
            check(sent.isEmpty())
            return
        }
        sendInput("把这封邮件里的待办整理成清单")
        node("保存清单")
        check(chat.capture?.initial?.lines == listOf("核对文案，保留原链接", "确认排期"))
        check(state.value.tasks.isEmpty())
        shot("capture-list")
        val lines = "核对文案，保留原链接\n确认周五排期"
        replace(lines)
        node("保存清单")
        shot("capture-edit-list")
        tap("保存清单")
        waitFor("checklist committed once") { chat.capture == null && !chat.busy && state.value.tasks.size == 1 }
        val item = state.value.tasks.single()
        check(item.goal == lines && !item.cloud && item.checklistCheckAt == 0L)
        check(state.value.messages.count { it.taskId == item.id } == 1 && sent.isEmpty())
        check(notes.index.value.notes.size == initial.notes.size + 1)
        say("还有什么要跟进的？")
        node("10 分钟后提醒")
        shot("capture-follow")
    }

    /** Intercept calendar insertion locally. A cancelled Activity result must never schedule a job. */
    private fun meeting() {
        val core = (activity.application as io.sunaro.app.core.CoreHost).core
        val state = core.letters.state
        check(state.value.meeting == null && state.value.tasks.isEmpty() && !state.value.paused)
        check(!core.deepSeekChat.isReady() && core.brain.mode.value == io.sunaro.app.core.brain.BrainMode.MIMIC)
        say("查看最近邮件")
        val command = "把第一封邮件里的会议加入日历，提前15分钟提醒我"
        say(command)
        node("在日历中核对")
        check(chat.meetingLead == 15 && chat.message.contains("14:15") && sent.isEmpty())
        shot("meeting-preview")
        val system = checkNotNull(calendar)
        tap("在日历中核对")
        waitFor("missing app cleaned up") {
            system.attempts == 1 && "没有可用的日历应用" in chat.message && state.value.meeting == null
        }
        check(state.value.tasks.isEmpty() && chat.meeting != null && find("不提醒") == null)
        shot("meeting-unavailable")
        tap("在日历中核对")
        waitFor("calendar holds focus") { system.pending != null && chat.meeting == null }
        val firstTicket = checkNotNull(state.value.meeting)
        check(core.connectorHub.workflows.snapshot(firstTicket.workflowId) == null && find("不提醒") == null)
        lab.runOnMainSync { system.returnToApp(false) }
        node("不提醒")
        check(state.value.tasks.isEmpty())
        shot("meeting-review")
        // A new preview must not hide or overwrite the outstanding question.
        say(command)
        node("请先确认或取消上一场会议的提醒。")
        check(state.value.meeting == firstTicket && system.attempts == 2)
        tap("不提醒")
        waitFor("dismiss without creating") { state.value.meeting == null && state.value.tasks.isEmpty() }
        tap("在日历中核对")
        waitFor("second review") { system.attempts == 3 && system.pending != null && chat.meeting == null }
        lab.runOnMainSync { system.returnToApp(true) }
        val confirm = "已按原时间保存，添加提醒"
        node(confirm)
        val ticket = checkNotNull(state.value.meeting)
        check(ticket.id != firstTicket.id && state.value.tasks.isEmpty())
        tap(confirm)
        waitFor("one reminder") { state.value.tasks.size == 1 && state.value.meeting == null }
        val task = state.value.tasks.single()
        check(task.scheduled == ticket.due && task.goal == "项目评审会" && !task.cloud && sent.isEmpty())
        shot("meeting-created")
        check(kotlinx.coroutines.runBlocking { core.letters.tasks.remove(task) })
    }

    private fun preferences() {
        val core = (activity.application as io.sunaro.app.core.CoreHost).core
        val service = core.nativeProfiles
        fun current() = checkNotNull(service.book.value)
        fun preferences() = checkNotNull(current().selected).preferences
        check(!preferences().enabled)
        tap("独立记忆")
        tap("自动记住表达偏好")
        tap("保存")
        waitFor("opt in locally") { preferences().enabled }
        check(kotlinx.coroutines.runBlocking {
            service.update(current()) {
                it.append("sample-b", "以后用中文回答，先说结论", "好的")
                    .transfer("sample-b", "sample-a", io.sunaro.app.core.brain.MemoryAction.SHARE)
            }
        })
        check(current().items.first().preferences.learned.isEmpty())
        tap("共享记忆")
        node("用中文回答")
        node("先说结论")
        shot("private-preferences")
        tap("忘记偏好 · 先说结论")
        tap("自动记住表达偏好")
        tap("自动记住表达偏好")
        node("用中文回答")
        check(find("先说结论") == null)
        tap("保存")
        waitFor("forget one") { preferences().learned.size == 1 }
        tap("共享记忆")
        type("仅作共同偏好测试")
        shot("preference-keyboard")
        tap("保存")
        node("确认")
        check(nodes().any { it.text?.toString()?.let { s ->
            "手填偏好" in s && "阅读" in s && "笔记" in s && "默认 AI" !in s
        } == true })
        tap("取消")
        check(current().items.all { it.memory.isEmpty() })
        tap("保存")
        tap("确认")
        waitFor("reviewed shared change") { current().items.all { it.memory == "仅作共同偏好测试" } }
        check(current().mainMemory.isEmpty() && current().items.first().preferences.learned.isEmpty())
        tap("共享记忆")
        tap("自动记住表达偏好")
        tap("保存")
        waitFor("off and purged") { !preferences().enabled && preferences().learned.isEmpty() }
        check(current().selected?.history?.size == 2 && current().items.first().history.isEmpty())
        check(sent.isEmpty())
        kotlinx.coroutines.runBlocking {
            for (profile in current().items) check(service.remove(current(), profile))
        }
    }

    private fun followups() {
        val core = (activity.application as io.sunaro.app.core.CoreHost).core
        val state = core.letters.state
        val board = core.letters.tasks
        check(!core.deepSeekChat.isReady() && core.brain.mode.value == io.sunaro.app.core.brain.BrainMode.MIMIC)
        check(state.value.tasks.isEmpty() && !state.value.paused)
        val reads = java.util.concurrent.atomic.AtomicInteger()
        val occupied = java.util.concurrent.atomic.AtomicReference<io.sunaro.app.core.hub.BusySlot>()
        chat.readSlots = { from, to ->
            if (reads.incrementAndGet() == 2) occupied.set(io.sunaro.app.core.hub.BusySlot(from, to))
            listOfNotNull(occupied.get())
        }
        say("还有哪些事需要我跟进？")
        node("目前没有未处理的提醒、清单或七天内到期的提醒。")
        val task = kotlinx.coroutines.runBlocking {
            checkNotNull(board.saveChecklist(io.sunaro.app.core.letters.NimErrand(
                io.sunaro.app.core.letters.TaskKind.CHECKLIST, "检查投影、带上转接头"), false))
        }
        waitFor("show local checklist") { find("10 分钟后提醒") != null }
        check(reads.get() == 0)
        shot("follow-up")
        tap("10 分钟后提醒")
        waitFor("schedule remaining items") { state.value.tasks.singleOrNull()?.checklistCheckAt?.let { it > 0 } == true }
        waitFor("receipt for snooze") { nodes().any { it.text?.contains("已设好剩余项提醒") == true } }
        check(state.value.tasks.single().id == task.id)
        check(kotlinx.coroutines.runBlocking { board.remove(state.value.tasks.single()) })
        check(kotlinx.coroutines.runBlocking {
            board.createErrand(io.sunaro.app.core.letters.NimErrand(io.sunaro.app.core.letters.TaskKind.REMINDER,
                "准备项目评审材料", System.currentTimeMillis() + 24 * 60 * 60_000L))
        })
        val eligible = io.sunaro.app.core.letters.NimFollowups.canSuggestSlot(state.value, System.currentTimeMillis(),
            java.time.ZoneId.systemDefault())
        say("给待办找个空档")
        node("查看待办")
        check(reads.get() == if (eligible) 1 else 0)
        shot("follow-gap")
        if (eligible) {
            tap("核对日历草稿")
            node("重新找空档")
            check(nodes().any { it.text?.contains("这段时间已有安排，未打开日历") == true &&
                it.text?.contains("可以先留出") == false })
            check(reads.get() == 2 && state.value.tasks.size == 1 && chat.handoffReceipt == null)
            shot("follow-conflict")
            tap("重新找空档")
            node("查看待办")
            check(reads.get() == 3 && find("重新找空档") == null)
            val slot = checkNotNull(occupied.get())
            val previous = io.sunaro.app.core.letters.NimFollowups.time(slot.start)
            check(nodes().none { it.text?.contains("可以先留出 $previous") == true })
            if (java.time.LocalTime.now().hour < 19) node("核对日历草稿")
            shot("follow-rescheduled")
        } else check(find("核对日历草稿") == null)
        check(kotlinx.coroutines.runBlocking { board.remove(state.value.tasks.single()) })
        check(sent.isEmpty())
    }
    private fun conversation() {
        say("帮我查一下今天的邮件")
        check(chat.rows.size == 3)
        shot("inbox")
        tap("请确认设计稿")
        node("请确认设计稿")
        node("明天下午三点开项目会，你方便参加吗？")
        check(chat.selected === chat.rows[1])
        shot("letter")
        say("讲个笑话")
        node("还没有连接聊天模型。仍可查邮件、写信或查看日历。")
        check(chat.selected === chat.rows[1] && chat.body != null)
        check(find("继续普通聊天？") == null)
        say("看一下第一封的原文")
        check(chat.selected === chat.rows.first() && chat.body != null)
        say("给第一封回，帮我委婉拒绝")
        check(chat.reply?.body?.contains("不太方便") == true)
        shot("composed")
        val before = chat.reply
        say("今天天气如何")
        node("还没有连接聊天模型。仍可查邮件、写信或查看日历。")
        check(chat.reply === before && sent.isEmpty())
        say("再简短些")
        val draft = checkNotNull(chat.reply)
        check(draft.body == "这次不太方便，还请谅解。")
        shot("short")
        check(chat.canConfirmInChat)
        say("发吧")
        check(sent.isEmpty())
        say("确认发送")
        check(sent.single() == draft)
        say("确认发送")
        check(sent.size == 1)
        shot("duplicate")
    }
    private fun background() {
        say("查信")
        say("给第一封回收到")
        type("本地未提交草稿")
        check(chat.editing)
        check(automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME))
        waitFor("stop") { !chat.active && chat.rows.isEmpty() && chat.reply == null && sent.isEmpty() }
        log("cleared")
        activity.startActivity(android.content.Intent(activity, MainActivity::class.java).apply {
            addFlags(android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        })
        val send = activity.getString(R.string.action_send)
        waitFor("resume") {
            activity.hasWindowFocus() && !chat.active && chat.rows.isEmpty() && chat.reply == null && sent.isEmpty()
        }
        waitFor("draft cleared") { editorEmpty() }
        check(!chat.active && chat.rows.isEmpty() && chat.reply == null && chat.editing.not())
        check(node("input").text?.toString().orEmpty().isEmpty())
        check(find("语音输入") != null && find(send) == null)
        shot("resume")
        check(sent.isEmpty())
    }

    private fun composeLetter() {
        say("查邮箱")
        say("给我讲个故事")
        node("还没有连接聊天模型。仍可查邮件、写信或查看日历。")
        waitFor("input cleared") { editorEmpty() }
        check(chat.rows.size == 3)
        say("写邮件给lin@example.org，明天下午三点见。")
        check(chat.reply?.validTo == true && chat.reply?.validSubject == true)
        say("主题改成明天见")
        say("正文改为明天下午四点见。")
        val expected = MailDraft("lin@example.org", "明天见", "明天下午四点见。")
        check(chat.reply == expected && chat.canConfirmInChat)
        shot("compose")
        say("确认发送")
        say("确认发送")
        check(sent.single() == expected)
    }

    private fun tools() {
        say("明天下午有哪些空档？")
        check(chat.time.contains("12:00–18:00"))
        shot("free")
        say("还剩什么")
        node("处理待办")
        say("这句仅留在本地")
        node("这句留在本机。可以说“读第一封”或“回复这封，说……”")
        waitFor("retained cleared") { editorEmpty() }
        check(find(activity.getString(R.string.action_send)) == null)
        shot("retained")
        say("给我讲个故事")
        node("还没有连接聊天模型。仍可查邮件、写信或查看日历。")
        shot("chat-restored")
        say("查看家居设备")
        node("还没有发现设备。可在「应用 → 智能家居」连接或刷新。")
        say("本地搜索 不存在的条目")
        check(chat.message.contains("没有匹配"))
        say("选择照片")
        node("从系统相册选择")
        shot("photo")
        check(sent.isEmpty())
    }

    /** Sample the actual composited surface, avoiding system bars and the gesture area. */
    private fun dragPage(start: Float, end: Float) {
        val view = activity.window.decorView
        val down = SystemClock.uptimeMillis()
        for (i in 0..16) {
            val type = when (i) { 0 -> MotionEvent.ACTION_DOWN; 16 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
            val x = view.width * (start + (end - start) * i / 16f)
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), type, x, view.height * .46f, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            check(automation.injectInputEvent(event, true))
            event.recycle()
            if (i == 10) {
                Thread.sleep(90)
                val bitmap = checkNotNull(automation.takeScreenshot())
                try {
                    var black = 0
                    for (r in 2..17) for (c in 1..19) {
                        val color = bitmap.getPixel(bitmap.width * c / 20, bitmap.height * r / 20)
                        if ((color and 0x00ffffff) == 0) black++
                    }
                    log("drag sample black=$black/304")
                    check(black < 10)
                } finally { bitmap.recycle() }
            }
            Thread.sleep(16)
        }
        Thread.sleep(650)
    }

    private fun initiative() {
        val label = activity.getString(R.string.nim_level)
        // Text and the Material range have the same label. Only the latter is adjustable.
        fun range() = nodes().firstOrNull { it.contentDescription?.toString() == label && it.rangeInfo != null }
        fun expect(level: Int) = waitFor("slider at $level") { range()?.rangeInfo?.current == level.toFloat() }
        fun drag(cancel: Boolean) {
            val rect = checkNotNull(range()).rect()
            val slop = android.view.ViewConfiguration.get(activity).scaledTouchSlop
            val down = SystemClock.uptimeMillis()
            fun send(action: Int, x: Int, dy: Int = slop) {
                val e = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    x.toFloat(), (rect.centerY() + dy).toFloat(), 0)
                try {
                    e.source = InputDevice.SOURCE_TOUCHSCREEN
                    check(automation.injectInputEvent(e, true))
                } finally { e.recycle() }
                Thread.sleep(85)
            }
            val left = rect.left + rect.width() / 15
            send(MotionEvent.ACTION_DOWN, left, 0)
            send(MotionEvent.ACTION_MOVE, left)
            send(MotionEvent.ACTION_MOVE, rect.centerX())
            send(MotionEvent.ACTION_MOVE, rect.right + 2, slop * 3)
            send(MotionEvent.ACTION_MOVE, rect.centerX())
            // The preview never applies a policy, even when crossing the highest stop.
            expect(0)
            send(if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, rect.centerX())
        }
        expect(0)
        drag(true)
        expect(0)
        drag(false)
        expect(1)
        // The welcome page moves the track to fit longer descriptions. Re-read its bounds.
        // Returning to the initial value must work without leaving and re-entering the page.
        for (target in listOf(2, 0, 2)) {
            automation.waitForIdle(350, 3000)
            val r = checkNotNull(range()).rect()
            val x = if (target == 2) r.right - r.width() / 15 else r.left + r.width() / 15
            gesture(x, r.centerY(), r.centerY())
            expect(target)
        }
        check(checkNotNull(range()).performAction(Node.ACTION_SCROLL_BACKWARD))
        expect(1)
        check(checkNotNull(range()).performAction(Node.AccessibilityAction.ACTION_SET_PROGRESS.id, Bundle().apply {
            putFloat(Node.ACTION_ARGUMENT_PROGRESS_VALUE, 0f)
        }))
        expect(0)
        for (i in 1..8) {
            if (range()?.isFocused == true) break
            lab.sendKeyDownUpSync(KeyEvent.KEYCODE_TAB)
            automation.waitForIdle(100, 2000)
        }
        check(range()?.isFocused == true)
        lab.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
        expect(1)
        lab.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT)
        expect(0)
    }

    fun verify(mode: String) {
        trace.writeText(mode + "\n")
        try {
            when (mode) {
                "wave6" -> wave6()
                "initiative" -> initiative()
                "meetingChange" -> meetingChange()
                "planCards" -> planCards()
                "pauseReview" -> pauseReview()
                "chainSlot" -> chainSlot()
                "agendaNote" -> agendaNote()
                "morningBrief" -> morningBrief()
                "routineTrust" -> {
                    routineTrust()
                    check(sent.isEmpty())
                }
                "profileBase" -> {
                    profileBase()
                    check(sent.isEmpty())
                }
                "homeNote", "capture" -> capture(mode == "homeNote")
                "meeting" -> meeting()
                "followups" -> followups()
                "preferences" -> preferences()
                "modelIcons" -> {
                    node("模型头像")
                    shot("model-icons")
                }
                "openingDismiss", "openingDisable" -> {
                    val label = activity.getString(R.string.opening_disable)
                    val dismiss = activity.getString(R.string.opening_dismiss)
                    val digestLabel = activity.getString(R.string.life_digest)
                    val devicesLabel = activity.getString(R.string.item_world)
                    val prompts = setOf(activity.getString(R.string.mail_prompt), activity.getString(R.string.nim_local_prompt))
                    var prevBody: Rect? = null
                    var prevClose: Rect? = null
                    var body = Rect()
                    var close = Rect()
                    var digest = Rect()
                    var devices = Rect()
                    var editor = Rect()
                    // Single-snapshot wait so we capture and tap well inside the 7s auto-retract window.
                    waitFor("opening hint at rest") {
                        val all = nodes().toList()
                        val bNode = all.firstOrNull { it.text?.toString() == label || it.contentDescription?.toString() == label }
                        val cNode = all.firstOrNull { it.text?.toString() == dismiss || it.contentDescription?.toString() == dismiss }
                        val dgNode = all.firstOrNull { it.text?.toString() == digestLabel || it.contentDescription?.toString() == digestLabel }
                        val dvNode = all.firstOrNull { it.text?.toString() == devicesLabel || it.contentDescription?.toString() == devicesLabel }
                        val editable = all.filter { !it.isPassword && (it.isEditable || it.actionList.any { a -> a.id == Node.ACTION_SET_TEXT }) }
                        val eNode = editable.firstOrNull { it.contentDescription?.toString() in prompts } ?: editable.firstOrNull()
                        if (bNode == null || cNode == null || dgNode == null || dvNode == null || eNode == null) {
                            prevBody = null; prevClose = null; return@waitFor false
                        }
                        val b = bNode.rect(); val c = cNode.rect()
                        val stable = b.left > 0 && b == prevBody && c == prevClose
                        prevBody = b; prevClose = c
                        if (!stable) return@waitFor false
                        body = b; close = c; digest = dgNode.rect(); devices = dvNode.rect(); editor = eNode.rect()
                        true
                    }
                    check(body.right < close.left && close.right <= activity.window.decorView.width)
                    check(body.bottom < digest.top && digest.top == devices.top)
                    val hintBitmap = checkNotNull(automation.takeScreenshot())
                    val target = if (mode == "openingDisable") body else close
                    log("tap ${if (mode == "openingDisable") label else dismiss} $target")
                    gesture(target.centerX(), target.centerY(), target.centerY())
                    try {
                        File(output, "opening-hint.png").outputStream().use {
                            hintBitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                        }
                        log("opening-hint")
                    } finally {
                        hintBitmap.recycle()
                    }
                    waitFor("opening hint retracted", timeoutMs = 3_000) { find(label) == null && find(dismiss) == null }
                    automation.waitForIdle(300, 4000)
                    check(node(digestLabel).rect() == digest)
                    check(node(devicesLabel).rect() == devices)
                    check(node("input").rect() == editor && sent.isEmpty())
                }
                "homeCards" -> {
                    val digest = node(activity.getString(R.string.life_digest)).rect()
                    val devices = node(activity.getString(R.string.item_world)).rect()
                    check(digest.right < devices.left)
                    check(kotlin.math.abs(digest.top - devices.top) <= 1)
                    check(sent.isEmpty())
                    shot("home-cards")
                }
                "smartHome" -> {
                    say("查看家居设备")
                    node("还没有发现设备。可在「应用 → 智能家居」连接或刷新。")
                    say("开灯")
                    node(activity.getString(R.string.ui_cap_home_why))
                    node(activity.getString(R.string.ui_cap_allow))
                    shot("no-lights")
                    tap(activity.getString(R.string.ui_cap_later))
                    type("管理智能家居")
                    tap(activity.getString(R.string.action_send))
                    node("智能家居")
                    node("Home Assistant")
                    shot("open-home")
                    check(sent.isEmpty())
                }
                "homeConnector" -> {
                    say("查看家居设备")
                    waitFor("devices listed") {
                        val all = nodes().mapNotNull { it.text?.toString() }.joinToString("\n")
                        all.contains("非实时状态") && all.contains("light.desk_left") &&
                            all.contains("light.desk_right") && all.contains("同名设备") &&
                            all.contains("离线不可用")
                    }
                    shot("home-devices")

                    type("打开台灯")
                    tap(activity.getString(R.string.action_send))
                    node("确认灯光操作")
                    waitFor("duplicate light notice") {
                        val all = nodes().mapNotNull { it.text?.toString() }.joinToString("\n")
                        all.contains("发现同名灯具") && all.contains("light.desk_left") &&
                            all.contains("light.desk_right") && all.contains("当前已关闭")
                    }
                    shot("home-duplicate-lights")
                    var rightLamp: Node? = null
                    waitFor("right lamp option") {
                        rightLamp = nodes().firstOrNull { it.text?.toString()?.contains("light.desk_right") == true }
                        rightLamp != null
                    }
                    val rightRect = checkNotNull(rightLamp).rect()
                    gesture(rightRect.centerX(), rightRect.centerY(), rightRect.centerY())
                    waitFor("right lamp confirmed") {
                        nodes().any { it.text?.toString()?.contains("设备报告已开启") == true }
                    }

                    say("打开卧室灯")
                    waitFor("offline light refused") {
                        nodes().any {
                            val t = it.text?.toString().orEmpty()
                            t.contains("离线") && t.contains("未执行操作")
                        }
                    }

                    say("打开加湿器")
                    waitFor("duplicate switch refused") {
                        nodes().any {
                            val t = it.text?.toString().orEmpty()
                            t.contains("发现多台同名设备") && t.contains("switch.humidifier_1") &&
                                t.contains("switch.humidifier_2")
                        }
                    }
                    shot("home-duplicate-switch")

                    type("打开书房风扇")
                    tap(activity.getString(R.string.action_send))
                    node("确认智能家居操作")
                    tap("确认")
                    waitFor("fan confirmed") {
                        nodes().any { it.text?.toString()?.contains("书房风扇") == true && it.text?.toString()?.contains("设备报告已开启") == true }
                    }

                    type("打开故障插座")
                    tap(activity.getString(R.string.action_send))
                    node("确认智能家居操作")
                    tap("确认")
                    waitFor("plug failure explicit") {
                        nodes().any {
                            val t = it.text?.toString().orEmpty()
                            t.contains("失败") && t.contains("设备未响应") && t.contains("未确认变更")
                        }
                    }
                    shot("home-failure")

                    tap("应用")
                    val appsWindow = waitForSheet(activity.getString(R.string.ui_cap_hub_title))
                    tapIn(activity.getString(R.string.ui_cap_more), appsWindow)
                    waitForWithScroll("connector scopes", maxScrolls = 10, forward = true, collect = true, windowId = appsWindow) { all ->
                        all.contains("连接状态") && all.contains("能读：") && all.contains("能写：") &&
                            all.contains("日历") && all.contains("智能家居") && all.contains("部分离线")
                    }
                    shot("connector-scopes")

                    tapIn(activity.getString(R.string.ui_cap_apps), appsWindow, maxScrolls = 16)
                    tapIn("飞书 / Lark", appsWindow, maxScrolls = 16)
                    val detailWindow = waitForSheet("飞书 / Lark")
                    checkNotNull(findIn(activity.getString(R.string.ui_cap_try), detailWindow))
                    tapIn(activity.getString(R.string.ui_cap_connect), detailWindow)
                    val oauthWindow = waitForWindow("oauth permissions", "权限与授权范围")
                    check(oauthWindow != detailWindow)
                    waitForWithScroll("oauth scope detail", maxScrolls = 6, forward = true, collect = true, windowId = oauthWindow) { all ->
                        all.contains("权限与授权范围") && all.contains("读取范围") && all.contains("写入范围")
                    }
                    shot("oauth-scope-detail")
                    check(sent.isEmpty())
                }
                "memoryAudit" -> {
                    say("你记住了什么？")
                    waitFor("memory explain") {
                        val all = nodes().mapNotNull { it.text?.toString() }.joinToString("\n")
                        all.contains("邮件回复先给结论") && all.contains("来自手动添加") &&
                            all.contains("邮件与拟稿") && all.contains("我偏好日程提醒提前十五分钟") &&
                            all.contains("来自对话学习") && all.contains("日程与待办") &&
                            all.contains("周末上午不排会") && all.contains("来自主页共享") &&
                            all.contains("不会共享给独立新增 AI")
                    }
                    shot("memory-explain")

                    sendInput("管理记忆")
                    val memoryWindow = waitForSheet(activity.getString(R.string.nim_memories))
                    val state = (activity.application as io.sunaro.app.core.CoreHost).core.letters.state
                    val before = state.value.memory
                    val original = before.saved.single { it.text == "邮件回复先给结论" }
                    val others = before.saved - original
                    check(original.resolvedSource() == MemorySource.MANUAL && original.resolvedScope() == MemoryTaskScope.MAIL)
                    check(others.single().resolvedScope() == MemoryTaskScope.AGENDA)
                    waitForWithScroll("memory boundary", maxScrolls = 6, windowId = memoryWindow) { it.contains("记忆边界") }
                    checkNotNull(scrollToIn("来源：来自手动添加 · 用于：邮件与拟稿", memoryWindow)) {
                        "missing memory source and scope"
                    }
                    shot("memory-panel")

                    val edit = activity.getString(R.string.nim_memory_edit)
                    val forget = activity.getString(R.string.nim_memory_forget)
                    val undo = activity.getString(R.string.nim_memory_undo)
                    fun memoryRow(scope: MemoryTaskScope): Map<String, Rect> {
                        // Compose may flatten several cards into one parent. Require a single contiguous
                        // title, source/scope and button pair in one viewport, in MemoryRow's order.
                        val labels = listOf(original.text, "来源：来自手动添加 · 用于：${scope.label}", edit, forget)
                        automation.waitForIdle(200, 4_000)
                        val title = checkNotNull(scrollToIn(labels[1], memoryWindow)) { "missing memory source" }
                        val viewport = verticalScroller(memoryWindow, Node.ACTION_SCROLL_FORWARD)?.rect()
                        if (viewport != null && title.rect().top > viewport.centerY()) {
                            // A page scroll would skip a split card. Move it up within the sheet.
                            gesture(viewport.centerX(), viewport.bottom - viewport.height() / 5,
                                viewport.top + viewport.height() / 3, 350)
                        }
                        val entries = nodesIn(memoryWindow).mapNotNull { node ->
                            node.text?.toString()?.takeIf(String::isNotBlank)?.let { it to node.rect() }
                        }.sortedWith(compareBy({ it.second.top }, { it.second.left })).toList()
                        val row = checkNotNull(entries.windowed(labels.size).singleOrNull { group ->
                            val editBounds = group[2].second
                            val forgetBounds = group[3].second
                            group.map { it.first } == labels && group[1].second.bottom <= editBounds.top &&
                                editBounds.top < forgetBounds.bottom && forgetBounds.top < editBounds.bottom
                        }) { "missing or ambiguous memory row actions" }
                        return row.toMap()
                    }
                    fun tapRowAction(scope: MemoryTaskScope, action: String) {
                        val r = memoryRow(scope).getValue(action)
                        val target = nodesIn(memoryWindow).firstOrNull { it.text?.toString() == action && it.rect() == r }
                        val clickable = target?.let { t ->
                            generateSequence(t) { it.parent }.takeWhile { it.windowId == memoryWindow }.firstOrNull { it.isClickable }
                        }
                        log("tap $action $r")
                        if (clickable == null || !clickable.performAction(Node.ACTION_CLICK)) {
                            gesture(r.centerX(), r.centerY(), r.centerY())
                        }
                        automation.waitForIdle(250, 2_500)
                    }

                    tapIn("撤销全部共享", memoryWindow)
                    waitFor("sharing removed") { state.value.memory == before.revokeAllSharing() }
                    checkNotNull(scrollToIn("选择已有记忆", memoryWindow)) { "missing sharing picker" }
                    check(findIn("撤销全部共享", memoryWindow) == null)
                    waitFor("missing 撤销上一次记忆改动") {
                        while (scrollView(false, memoryWindow)) { /* undo button is near top of sheet */ }
                        findIn(undo, memoryWindow) != null || scrollToIn(undo, memoryWindow) != null
                    }
                    shot("memory-revoked")

                    tapRowAction(MemoryTaskScope.MAIL, edit)
                    automation.waitForIdle(250, 3_000)
                    waitFor("missing 用于哪个任务") { scrollToIn("用于哪个任务", memoryWindow) != null }
                    check(scrollToIn(original.text, memoryWindow)?.isEditable == true) { "wrong memory editor" }
                    tapIn("日程与待办", memoryWindow)
                    tapIn(activity.getString(R.string.nim_memory_save), memoryWindow)
                    waitFor("memory edited scope") {
                        val saved = state.value.memory.saved
                        val updated = saved.singleOrNull { it.id == original.id } ?: return@waitFor false
                        updated.text == original.text && updated.resolvedScope() == MemoryTaskScope.AGENDA &&
                            updated.resolvedSource() == MemorySource.MANUAL && saved - updated == others
                    }
                    val edited = state.value.memory
                    memoryRow(MemoryTaskScope.AGENDA)
                    shot("memory-edited")

                    tapRowAction(MemoryTaskScope.AGENDA, forget)
                    waitFor("memory row forgotten") {
                        state.value.memory.saved == others && !visibleText(memoryWindow).contains(original.text)
                    }
                    waitFor("missing 撤销上一次记忆改动") {
                        while (scrollView(false, memoryWindow)) { /* return to top for undo */ }
                        findIn(undo, memoryWindow) != null || scrollToIn(undo, memoryWindow) != null
                    }
                    tapIn(undo, memoryWindow)
                    waitFor("memory restored") { state.value.memory == edited }
                    memoryRow(MemoryTaskScope.AGENDA)

                    automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                    Thread.sleep(500)

                    say("你记住了什么？")
                    waitFor("memory explain after revoke") {
                        val all = nodes().mapNotNull { it.text?.toString() }.joinToString("\n")
                        all.contains("邮件回复先给结论") && !all.contains("周末上午不排会")
                    }
                    shot("memory-after-revoke")
                    check(sent.isEmpty())
                }
                "routines" -> {
                    val state = (activity.application as io.sunaro.app.core.CoreHost).core.letters.state
                    say("保存例行任务：工作日早晨汇总会议和待办，并存笔记")
                    waitFor("routine saved reply") {
                        val all = nodes().mapNotNull { it.text?.toString() }.joinToString("\n")
                        all.contains("已保存例行任务") && all.contains("工作日早晨 08:30") &&
                            all.contains("允许自动执行（只读）") && all.contains("需逐次确认")
                    }
                    shot("routine-saved")

                    say("试跑工作日早晨汇总会议和待办")
                    waitFor("routine dry run chat") {
                        val all = nodes().mapNotNull { it.text?.toString() }.joinToString("\n")
                        all.contains("试跑结果") && all.contains("允许自动执行（只读）") &&
                            all.contains("仍需逐次确认的步骤") && all.contains("未执行任何写入")
                    }
                    shot("routine-dryrun-chat")

                    sendInput("管理例行任务")
                    val routineWindow = waitForSheet("例行任务")
                    val routine = state.value.routines.single()
                    check(routine.title.contains("工作日早晨汇总会议和待办") && routine.history.size == 1 && !routine.paused)
                    fun currentRoutine() = state.value.routines.singleOrNull { it.id == routine.id }
                    waitForWithScroll("routine panel", maxScrolls = 6, collect = true, windowId = routineWindow) { all ->
                        all.lines().contains(routine.title) && all.lines().contains("运行中") &&
                            all.contains("允许自动执行（只读）") && all.contains("需逐次确认（写入/外部操作）")
                    }
                    checkNotNull(scrollToIn("记录 (1)", routineWindow, maxScrolls = 8)) { "missing 记录 (1)" }
                    shot("routine-panel")

                    tapIn("试跑", routineWindow)
                    // Poll without scrolling while async persistence updates the visible button count.
                    waitFor("routine history count 2") {
                        currentRoutine()?.history?.size == 2 && findIn("记录 (2)", routineWindow) != null
                    }
                    waitForWithScroll("routine dry run in panel", maxScrolls = 6, forward = true, collect = true, windowId = routineWindow) { all ->
                        all.contains("试跑结果")
                    }
                    tapIn("记录 (2)", routineWindow)
                    waitForWithScroll("routine history shown", maxScrolls = 6, forward = true, collect = true, windowId = routineWindow) { all ->
                        all.contains("试跑 · 自动只读")
                    }
                    shot("routine-history")
                    // Collapse history so the card fits comfortably when toggling pause/resume.
                    waitFor("routine history toggle") {
                        while (scrollView(false, routineWindow)) { /* return to card buttons */ }
                        scrollToIn("记录 (2)", routineWindow, maxScrolls = 12) != null
                    }
                    tapIn("记录 (2)", routineWindow, maxScrolls = 12)
                    automation.waitForIdle(200, 2_000)

                    tapIn("暂停", routineWindow, maxScrolls = 12)
                    waitFor("routine pause saved") { currentRoutine()?.paused == true }
                    checkNotNull(scrollToIn("恢复", routineWindow, maxScrolls = 8)) { "missing 恢复" }
                    checkNotNull(scrollToIn("已暂停", routineWindow, maxScrolls = 8)) { "routine paused" }
                    tapIn("恢复", routineWindow)
                    waitFor("routine resume saved") { currentRoutine()?.paused == false }
                    waitFor("missing 暂停") { scrollToIn("暂停", routineWindow, maxScrolls = 12) != null }
                    checkNotNull(scrollToIn("运行中", routineWindow, maxScrolls = 12)) { "routine resumed" }
                    shot("routine-resumed")
                    check(sent.isEmpty())
                }
                "continuity" -> {
                    say("项目有什么变化？")
                    waitFor("project meaningful changes") {
                        val all = nodes().mapNotNull { it.text?.toString() }.joinToString("\n")
                        all.contains("长期项目有意义的变化") && all.contains("光伏材料对比") &&
                            all.contains("引用来源有新版本更新") && all.contains("初稿完成") &&
                            all.contains("其余 1 个项目") && !all.contains("静默归档调研")
                    }
                    shot("project-changes")

                    fun approveMerge() {
                        val state = (activity.application as io.sunaro.app.core.CoreHost).core.letters.state
                        val before = state.value.tasks
                        say("核对跨设备进度")
                        tap(activity.getString(R.string.ui_cap_manage))
                        val window = waitForSheet("跨设备加密同步")
                        check(state.value.tasks == before)
                        tapIn(activity.getString(R.string.ui_cap_sync_approve), window)
                    }
                    approveMerge()
                    waitFor("sync reconciled") {
                        val all = nodes().mapNotNull { it.text?.toString() }.joinToString("\n")
                        all.contains("断线重连核对完成") && all.contains("拦截重复创建 1 项") &&
                            all.contains("新增接续 1 项") && all.contains("跳过已完成/已删除 1 项")
                    }
                    shot("sync-reconciled")
                    lab.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    waitFor("return to composer") { editorEmpty() }

                    say("还剩什么")
                    waitFor("deduped pending tasks") {
                        val all = nodes().mapNotNull { it.text?.toString() }.joinToString("\n")
                        all.contains("待处理") && !all.contains("旧会议提醒")
                    }
                    shot("tasks-deduped")

                    approveMerge()
                    waitFor("reconcile idempotent") {
                        nodes().any { it.text?.toString()?.contains("新增接续 0 项") == true }
                    }
                    lab.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    waitFor("return to composer") { editorEmpty() }

                    tap("应用")
                    val appsWindow = waitForSheet(activity.getString(R.string.ui_cap_hub_title))
                    tapIn(activity.getString(R.string.ui_cap_apps), appsWindow)
                    tapIn(activity.getString(R.string.ui_cap_other), appsWindow)
                    tapIn(activity.getString(R.string.ui_cap_sync), appsWindow, maxScrolls = 12)
                    tapIn(activity.getString(R.string.ui_cap_manage), waitForSheet(activity.getString(R.string.ui_cap_sync)))
                    val syncWindow = waitForSheet("跨设备加密同步")
                    waitForWithScroll("sync sheet policy", maxScrolls = 6, forward = true, collect = true, windowId = syncWindow) { all ->
                        all.contains("同步设置") && all.contains("跨设备接续策略") && all.contains(activity.getString(R.string.ui_cap_sync_approve))
                    }
                    shot("sync-sheet")
                    check(sent.isEmpty())
                }
                "brief" -> {
                    node("今天有什么要处理？")
                    shot("landing")
                    tap("应用")
                    val appsWindow = waitForSheet(activity.getString(R.string.ui_cap_hub_title))
                    tapIn(activity.getString(R.string.ui_cap_more), appsWindow)
                    checkNotNull(scrollToIn("今日简报", appsWindow)) { "missing 今日简报" }
                    checkNotNull(scrollToIn("查看今天的邮件", appsWindow)) { "missing 查看今天的邮件" }
                    shot("applications")
                    tapIn("今日简报", appsWindow)
                    node("明天的项目会议")
                    check(chat.rows.size == 3 && chat.time.contains("忙碌时段"))
                    shot("day-brief")
                    say("第二封")
                    check(chat.selected === chat.rows[1])
                    node("明天下午三点开项目会，你方便参加吗？")
                    shot("day-follow")
                    check(sent.isEmpty())
                }
                "file" -> {
                    say("选择文件")
                    node("本机预览\n本周例会记录")
                    check(chat.message.contains("本周例会记录") && sent.isEmpty())
                    shot("file")
                }
                "compact" -> {
                    node("发起语音通话")
                    node("应用")
                    node("input")
                    shot("compact-start")
                    say("今天有什么要处理？")
                    waitFor("brief") { chat.rows.size == 3 }
                    shot("compact-brief")
                    say("读第一封")
                    check(chat.selected === chat.rows[0])
                    shot("compact-mail")
                    check(sent.isEmpty())
                }
                "motion" -> {
                    node("添加附件")
                    dragPage(.7f, .56f)
                    node("添加附件")
                    dragPage(.82f, .16f)
                    node("发起语音通话")
                    dragPage(.18f, .32f)
                    node("发起语音通话")
                    tap("发起语音通话")
                    node("返回聊天")
                    shot("call-entry")
                    tap("返回聊天")
                    node("发起语音通话")
                    dragPage(.2f, .85f)
                    node("添加附件")
                    check(sent.isEmpty())
                }
                "homeMail" -> {
                    node("添加附件")
                    say("查看最近邮件")
                    node("收起邮件")
                    node("请确认设计稿")
                    check(chat.rows.size == 3)
                    shot("home-mail")
                    say("看一下第二封的原文")
                    check(chat.selected === chat.rows[1])
                    node("明天下午三点开项目会，你方便参加吗？")
                    shot("home-letter")
                    tap("收起邮件")
                    node("添加附件")
                    check(find("请确认设计稿") == null && sent.isEmpty())
                    say("我还有什么要跟进的？")
                    node("发起语音通话")
                    node("目前没有未处理的提醒、清单或七天内到期的提醒。")
                    check(sent.isEmpty())
                }
                "receipt" -> {
                    node("明天下午三点有一场项目会议。")
                    node("Nim 的回应 ❤️")
                    val shapes = nodes().filter { it.contentDescription?.toString() == "逗逗 Nim" }.toList()
                    check(shapes.size == 3)
                    for (shape in shapes) {
                        val r = shape.rect()
                        gesture(r.centerX(), r.centerY(), r.centerY())
                    }
                    shot("receipt")
                    tap("Nim 的回应 ❤️")
                    waitFor("remove reaction") { find("Nim 的回应 ❤️") == null }
                    check(sent.isEmpty())
                }
                "homeVoice" -> {
                    tap("主页语音输入")
                    node("早上好")
                    check(find("暂停录音") == null)
                    shot("home-wave")
                    tap("停止并编辑")
                    waitFor("home draft") { find("input")?.text?.toString() == "早上好" }
                    shot("home-edit")
                    check(node("input").performAction(Node.ACTION_SET_TEXT, Bundle().apply {
                        putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
                    }))
                    tap("主页语音输入")
                    node("新的一天")
                    tap("发送转写文字")
                    val hint = activity.getString(R.string.setup_model)
                    waitFor("offline route") { find(hint) != null ||
                        (find("input") != null && find("新的一天") != null && find("主页语音输入") != null) }
                    shot("home-offline")
                    if (find(hint) != null) {
                        tap(activity.getString(R.string.setup_later))
                        waitFor("retained offline") { find("input")?.text?.toString() == "新的一天" }
                        check(node("input").performAction(Node.ACTION_SET_TEXT, Bundle().apply {
                            putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
                        }))
                    } else {
                        check(node("input").text?.toString() != "新的一天")
                        log("local chat accepted")
                    }
                    tap("主页语音输入")
                    node("开灯")
                    tap("发送转写文字")
                    val demoTitle = activity.getString(R.string.lamp_demo_title)
                    node(demoTitle)
                    node(activity.getString(R.string.lamp_demo_body))
                    node(activity.getString(R.string.house_sample_on))
                    shot("home-sent")
                    tap(activity.getString(R.string.lamp_close))
                    waitFor("demo dismissed") { find(demoTitle) == null }
                    node("主页语音输入")
                    check(sent.isEmpty())
                }
                "media" -> {
                    node("添加附件")
                    for ((source, name) in listOf("相册" to "photo", "相机" to "camera", "文件" to "doc")) {
                        tap("添加附件")
                        tap(source)
                        node("移除附件")
                        val expected = if (name == "doc") "文档 · 6 字" else "图片 · 1 张"
                        node(expected)
                        shot("preview-" + name)
                        tap(expected)
                        if (name == "doc") node("本周例会记录")
                        shot("review-" + name)
                        tap(activity.getString(R.string.action_close))
                        tap("移除附件")
                        waitFor("removed") { find("移除附件") == null }
                    }
                    check(File(activity.cacheDir, "chat-captures").listFiles().orEmpty().none { it.extension == "jpg" })
                    check(sent.isEmpty())
                }
                "navigation" -> {
                    fun swipe(right: Boolean) {
                        val width = activity.window.decorView.width
                        val y = activity.window.decorView.height * .5f
                        val down = SystemClock.uptimeMillis()
                        for (i in 0..18) {
                            val type = when (i) { 0 -> MotionEvent.ACTION_DOWN; 18 -> MotionEvent.ACTION_UP; else -> MotionEvent.ACTION_MOVE }
                            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), type, width * (if (right) .18f + i * .034f else .82f - i * .034f), y, 0)
                            event.source = InputDevice.SOURCE_TOUCHSCREEN
                            check(automation.injectInputEvent(event, true))
                            event.recycle()
                            Thread.sleep(16)
                        }
                        automation.waitForIdle(350, 4000)
                    }
                    fun systemBack() {
                        check(automation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK))
                        automation.waitForIdle(350, 4000)
                    }
                    fun checkPlanTarget() {
                        val minSize = (48 * activity.resources.displayMetrics.density).toInt()
                        val target = node("计划卡包").rect()
                        check(target.width() >= minSize && target.height() >= minSize)
                        tap("计划卡包")
                        node("插画设置")
                        tap("关闭")
                    }
                    node("主页")
                    node("全部功能")
                    checkPlanTarget()
                    swipe(right = false)
                    node("添加附件")
                    shot("home")
                    tap("添加附件")
                    node("相册")
                    node("相机")
                    node("文件")
                    shot("attachments")
                    tap(activity.getString(R.string.action_close))
                    tap("全部功能")
                    node("摘录分析")
                    shot("features")
                    val first = node("摘录分析").rect()
                    val second = node(activity.getString(R.string.brief_mails)).rect()
                    check(first.top == second.top && first.right < second.left)
                    swipe(right = true)
                    node("摘录分析")
                    systemBack()
                    node("添加附件")
                    tap("全部功能")
                    node("摘录分析")
                    val home = activity.getString(R.string.item_world)
                    if (find(home) == null) bottom()
                    tap(home)
                    node(activity.getString(R.string.action_close))
                    node(home)
                    node(activity.getString(R.string.house_connect))
                    tap(activity.getString(R.string.action_close))
                    node("摘录分析")
                    automation.waitForIdle(350, 4000)
                    tap("Nim")
                    node("语音输入")
                    checkPlanTarget()
                    shot("nim")
                    swipe(right = true)
                    node("语音输入")
                    check(find("添加附件") == null)
                    systemBack()
                    node("添加附件")
                    shot("returned")
                    check(sent.isEmpty())
                }
                "wave" -> {
                    tap("语音输入")
                    node("暂停录音")
                    node("早上好")
                    shot("wave")
                    tap("暂停录音")
                    node("继续录音")
                    shot("pause")
                    tap("继续录音")
                    node("新的一天")
                    tap("停止并编辑")
                    waitFor("text in editor") { find("input")?.text?.toString() == "早上好\n新的一天" }
                    shot("edited")
                    check(chat.rows.isEmpty())
                    check(node("input").performAction(Node.ACTION_SET_TEXT, Bundle().apply {
                        putCharSequence(Node.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "")
                    }))
                    tap("语音输入")
                    node("查看最近邮件")
                    tap("发送转写文字")
                    waitFor("voice query") { chat.rows.size == 3 && !chat.busy }
                    shot("sent")
                    check(sent.isEmpty())
                }
                "quick" -> {
                    say("写邮件 test@example.org 主题：打招呼 正文：你好")
                    check(chat.canConfirmInChat)
                    tap("按此发送")
                    waitFor("once") { sent.size == 1 && !chat.busy }
                    check(chat.reply == null && chat.message.contains("未知"))
                    say("确认发送")
                    check(sent.size == 1)
                }
                "dot" -> {
                    tap("发起语音通话")
                    node("返回聊天")
                    shot("call")
                    tap("返回聊天")
                    val mic = node("语音输入").rect()
                    gesture(mic.centerX(), mic.centerY(), mic.centerY(), 740)
                    node("转文字，编辑后再发")
                    shot("voice")
                    tap("取消")
                    say("查看最近邮件")
                    automation.waitForIdle(450, 5000)
                    val ask = node("查看最近邮件").rect()
                    Thread.sleep(150)
                    check(ask == node("查看最近邮件").rect())
                    log("long press $ask")
                    gesture(ask.centerX(), ask.centerY(), ask.centerY(), 740)
                    node("引用回复")
                    shot("menu")
                    tap("👍")
                    node("我 的回应 👍")
                    say("写邮件 test@example.org 主题：会议 正文：下午三点开会")
                    node("保留原文")
                    shot("meeting")
                    tap("保留原文")
                    waitFor("date cleared") { chat.dateChoice == null }
                    say("发新邮件")
                    node("保留原稿")
                    shot("switch")
                    tap("另写一封")
                    waitFor("new draft") { !chat.busy && chat.reply?.to == "" }
                    check(sent.isEmpty())
                }
                "agent" -> {
                    say("是谁敲了我的门")
                    check(chat.rows.size == 3)
                    say("最上边那位说了啥")
                    check(chat.selected === chat.rows.first())
                    say("发新邮件")
                    check(chat.incomplete && chat.message.contains("发给谁"))
                    say("不发了")
                    say("让纸飞机飞出去吧")
                    check(chat.message == "这封信要寄到哪个邮箱呢？")
                    shot("intent")
                    say("lin@example.org")
                    say("给我写几句问候")
                    check(chat.reply == MailDraft("lin@example.org", "问候", "愿你今天一切顺利。"))
                    check(sent.isEmpty() && chat.canConfirmInChat)
                    shot("draft")
                    say("确认发送")
                    say("确认发送")
                    check(sent.single().subject == "问候")
                }
                "natural" -> {
                    say("帮我发个邮件")
                    check(chat.incomplete && chat.message.contains("发给谁"))
                    shot("ask")
                    say("lin@example.org")
                    check(chat.message.contains("说什么"))
                    say("周五上午十点在会议室见。")
                    check(chat.reply == MailDraft("lin@example.org", "来信", "周五上午十点在会议室见。"))
                    say("不发了")
                    say("帮我给林夏发个邮箱，内容是明天下午见")
                    check(chat.incomplete && chat.reply?.to == "")
                    say("lin@example.org")
                    check(chat.reply?.body == "明天下午见")
                    say("不发了")
                    say("帮我给lin@example.org发个邮件，内容是自由发挥")
                    check(chat.reply?.subject == "问候")
                    say("重新写得正式一点")
                    check(chat.reply == MailDraft("lin@example.org", "诚挚问候", "您好，祝您工作顺利。"))
                    check(sent.isEmpty() && chat.canConfirmInChat)
                    shot("written")
                    say("确认发送")
                    say("确认发送")
                    check(sent.single().subject == "诚挚问候")
                }
                "arrival" -> {
                    waitFor("auto headers") { chat.rows.size == 3 && !chat.busy }
                    check(find("有新邮件，查看收件箱") == null)
                    node("明天的项目会议")
                    shot("arrival")
                    tap("明天的项目会议")
                    node("明天下午三点开项目会，你方便参加吗？")
                    say("下一封")
                    check(chat.selected === chat.rows[1])
                    say("明天下午有哪些空档？")
                    check(chat.time.contains("12:00–18:00") && chat.selected === chat.rows[1])
                    check(sent.isEmpty())
                }
                "long" -> longReview()
                "chat" -> conversation()
                "stop" -> background()
                "tools" -> tools()
                "compose" -> composeLetter()
                else -> error("mode")
            }
            log("PASS")
        } catch (e: Exception) {
            log("FAIL " + e.message + " " + e.stackTrace.filter { it.className.startsWith("io.sunaro.app.") }.take(4).joinToString(" ← "))
            shot("failure")
            throw e
        }
    }
}
