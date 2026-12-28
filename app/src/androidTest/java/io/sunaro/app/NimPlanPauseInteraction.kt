// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.core.emanator
import io.sunaro.app.core.plans.PlanDiscussion
import io.sunaro.app.core.plans.PlanScene
import io.sunaro.app.core.plans.PlanShelf
import io.sunaro.app.core.session.SessionScope
import kotlinx.coroutines.runBlocking

/** Seed completed turns only. All consent, quoting and deletion go through the home UI. */
internal fun NimInteraction.planCards() {
    val core = activity.emanator()
    val home = core.conversation
    val deck = core.planCards
    check(core.brain.mode.value == BrainMode.MIMIC && !core.deepSeekChat.isReady())
    check(core.settings.current().persona == HomePersona.DEFAULT && core.letters.target() == null)
    check(deck.model.isEmpty() && deck.shelf.value == PlanShelf())
    fun discussion(title: String, steps: String) : String {
        val id = core.sessions.createSession(SessionScope.MAIN).id
        val lines = listOf(ChatLine(role = ChatRole.USER, text = "帮我做一份$title"),
            ChatLine(role = ChatRole.ASSISTANT, text = "$title\n$steps",
                tags = mapOf("persona" to "DEFAULT", "planSource" to id)))
        val offer = requireNotNull(PlanDiscussion.offer(id, lines))
        check(core.sessions.saveLines(id, SessionScope.MAIN, lines))
        home.switchSession(id)
        waitFor("active home plan") { home.activeSessionId.value == id && home.currentPlan(offer) }
        automation.waitForIdle(300, 4_000)
        return offer.id
    }
    val first = discussion("周末阅读计划", "周六读两章散文，周日写一页读书笔记。")
    node(activity.getString(R.string.ui_plan_collection_not_now))
    tap(activity.getString(R.string.ui_plan_collection_not_now))
    waitFor("skip without saving") { first in deck.shelf.value.skipped && find(activity.getString(R.string.ui_plan_collection_create_card_2)) == null }
    check(deck.shelf.value.cards.isEmpty())
    val title = "海岛旅行计划"
    val steps = "第一天 沿海边骑车，傍晚看日落。\n第二天 坐早班船去灯塔。"
    val second = discussion(title, steps)
    node(activity.getString(R.string.ui_plan_collection_create_card_2))
    check(deck.shelf.value.cards.isEmpty())
    shot("plan-offer")
    tap(activity.getString(R.string.ui_plan_collection_create_card_2))
    waitFor("one approved version") { deck.shelf.value.cards.singleOrNull()?.id == second }
    val card = deck.shelf.value.cards.single()
    check(card.body == "$title\n$steps" && card.art.scene == PlanScene.COAST && deck.image(card) == null)
    check(core.store.read("plan-shelf", PlanShelf.serializer()) == deck.shelf.value)
    val saved = "已存入计划卡包  ›"
    tap(saved)
    node("插画设置")
    node(title)
    shot("plan-collection")
    tap("插画设置")
    node("当前使用本机插画")
    shot("plan-painter-local")
    tap("返回")
    tap(title)
    node("引用到主页")
    check(find("引用到 Nim") != null)
    shot("plan-detail")
    val messages = core.letters.state.value.messages
    tap("引用到 Nim")
    node("Nim 忙碌或未连接模型，卡片未发送。")
    check(core.letters.state.value.messages == messages && !core.letters.busy.value)
    tap("删除")
    node("删除这张计划卡？")
    tap("取消")
    check(deck.shelf.value.cards.single() == card)
    tap("引用到主页")
    waitFor("single direct home quote", 15_000) {
        !home.busy.value && home.lines.value.count {
            it.role == ChatRole.USER && it.tags["planQuote"] == "true" && it.text == card.quote()
        } == 1
    }
    check(find("引用到主页") == null && find(activity.getString(R.string.ui_plan_collection_create_card_2)) == null)
    shot("plan-quoted")
    // A second discussion of the same version reopens the saved card without duplicating it.
    check(discussion(title, steps) == second)
    tap(saved)
    tap(title)
    tap("删除")
    tap("删除卡片")
    node(activity.getString(R.string.ui_plan_collection_talk_through_next_plan_home))
    check(deck.shelf.value.cards.isEmpty() && second in deck.shelf.value.skipped)
    check(core.store.read("plan-shelf", PlanShelf.serializer()) == deck.shelf.value)
    tap("关闭")
    check(find(saved) == null && find(activity.getString(R.string.ui_plan_collection_create_card_2)) == null && sent.isEmpty())
}

/** A pause can come from another surface while a send dialog is already open. */
internal fun NimInteraction.pauseReview() {
    val service = activity.emanator().letters
    waitFor("Nim loaded") { chat.captureAllowed() && service.canAct(service.state.value.pauseRevision) }
    val before = service.state.value
    fun pause(value: Boolean) {
        runBlocking { service.pause(value).join() }
        waitFor("pause reflected in connector") { service.state.value.paused == value && chat.captureAllowed() != value }
        automation.waitForIdle(300, 4_000)
    }
    say("写邮件 lin@example.org 主题：设计评审 正文：请核对附件清单，确认后一起讨论。")
    val original = requireNotNull(chat.reply)
    if (chat.canConfirmInChat) tapIn("编辑")
    tapIn("核对")
    node("继续修改")
    shot("pause-before")
    pause(true)
    waitFor("old approval dismissed") { chat.reply !== original && find("继续修改") == null }
    check(chat.reply == original && !chat.canConfirmInChat && sent.isEmpty())
    checkNotNull(scrollToIn("核对"))
    check(find("按此发送") == null && find("确认发送") == null)
    tap("核对")
    val saveBtn = checkNotNull(scrollToIn("保存"))
    val saveControl = generateSequence(saveBtn) { it.parent }.firstOrNull { it.isClickable } ?: saveBtn
    if (saveControl.isEnabled) {
        tapIn("保存")
    }
    check(find("继续修改") == null && !chat.busy && sent.isEmpty())
    shot("pause-preserved")
    pause(false)
    check(!chat.canConfirmInChat && chat.reply == original && find("继续修改") == null)
    tapIn("核对")
    node("继续修改")
    tap("继续修改")
    tapIn("关闭")
    waitFor("close without sending") { chat.reply == null && sent.isEmpty() }
    pause(true)
    val refused = "写邮件 lin@example.org 主题：讨论 正文：请查收。"
    sendInput(refused)
    automation.waitForIdle(350, 5_000)
    check(node("input").text.toString() == refused && chat.reply == null && !chat.busy)
    shot("pause-input")
    say("查信")
    check(chat.rows.size == 3)
    say("第一封")
    node("明天下午三点开项目会，你方便参加吗？")
    check(chat.body != null && chat.suggestions.isEmpty() && chat.reply == null)
    check(service.state.value.paused && service.state.value.messages == before.messages)
    check(service.state.value.tasks == before.tasks && sent.isEmpty())
    shot("pause-manual-read")
    pause(false)
    waitFor("reply tools resume only by request") { chat.suggestions.isNotEmpty() }
    check(chat.reply == null && sent.isEmpty())
}
