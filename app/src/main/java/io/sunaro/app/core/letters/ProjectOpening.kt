// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import io.sunaro.app.R
import io.sunaro.app.uiString
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.concurrent.atomic.AtomicBoolean

internal enum class OpeningAction(val question: Int, val guide: Int) {
    MOBILE(R.string.follow_mobile, R.string.follow_mobile_list),
    REGISTER(R.string.follow_register, R.string.follow_register_list),
    REVIEW(R.string.follow_review, R.string.follow_review_list),
    DEMO(R.string.follow_demo, R.string.follow_demo_list),
    REPLAN(R.string.follow_replan, R.string.follow_replan_list),
    VISIT(R.string.follow_visit, R.string.follow_visit_list),
    FINANCES(R.string.follow_finances, R.string.follow_finances_list),
    INTERVIEW(R.string.follow_interview, R.string.follow_interview_list),
    TRAVEL(R.string.follow_travel, R.string.follow_travel_list),
    STUDY(R.string.follow_study, R.string.follow_study_list),
    PERSONAL(R.string.follow_personal, R.string.follow_personal_list),
    PLAN(R.string.follow_plan, R.string.follow_plan_list)
}

/** The presentation object has no project facts, labels or artwork hints for a private preview. */
internal class ProjectOpening(
    val session: String, val projectId: String, val revision: String, val material: String,
    val title: String, val question: String, val source: String, val sensitive: Boolean,
    val landscape: Boolean, val pauseRevision: Long, val permission: () -> Boolean
) {
    private val active = AtomicBoolean(true)
    fun available() = active.get() && permission()
    fun finish() = active.compareAndSet(true, false)
}

private val shortDate get() = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
private fun timeLabel(at: Long) = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
    .format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT))

private fun FollowedProject.basis() = buildList {
    if (origin == BriefKind.MAIL) add(uiString(R.string.follow_mail))
    if (origin == BriefKind.CALENDAR) add(uiString(R.string.follow_calendar))
    if (facts.any { it.ref.kind == FollowSource.CHAT }) add("Chat")
    if (facts.any { it.ref.kind == FollowSource.VOICE }) add(uiString(R.string.follow_voice))
    if (facts.any { it.ref.kind == FollowSource.MEMORY }) add(uiString(R.string.follow_memory))
    if (facts.any { it.ref.kind == FollowSource.NIM_MEMORY }) add(uiString(R.string.follow_nim_memory))
}.joinToString(" · ")

private fun FollowedProject.change(): String = when {
    event?.kind == BriefAction.CANCEL -> uiString(R.string.follow_cancelled)
    event?.oldDay != null && event.newDay != null -> uiString(R.string.follow_moved,
        shortDate.format(java.time.LocalDate.ofEpochDay(event.oldDay)),
        shortDate.format(java.time.LocalDate.ofEpochDay(event.newDay)))
    event?.old != null && event.start != null -> uiString(R.string.follow_moved, timeLabel(event.old), timeLabel(event.start))
    event?.start != null -> uiString(R.string.follow_date, timeLabel(event.start))
    ProjectStep.APPROVED in steps -> uiString(R.string.follow_approved)
    ProjectStep.SUBMITTED in steps -> uiString(R.string.follow_submitted)
    deadline != null -> uiString(R.string.follow_date, shortDate.format(deadline))
    ProjectStep.OPEN in steps -> uiString(R.string.follow_opened)
    event != null || facts.last().changed -> uiString(R.string.follow_change)
    else -> ""
}

private fun FollowedProject.context() = listOf(change(), basis()).filter { it.isNotBlank() }.joinToString(" · ")

internal fun FollowedProject.opening(session: String, now: Long, pauseRevision: Long, permission: () -> Boolean): ProjectOpening {
    return ProjectOpening(session, id, revision, material(now),
        if (sensitive) "" else title,
        uiString(if (sensitive) R.string.follow_private else action.question),
        if (sensitive) "" else context(), sensitive, !sensitive && action == OpeningAction.REGISTER, pauseRevision, permission)
}

internal fun FollowedProject.reminderText(): String {
    if (sensitive) return uiString(R.string.follow_private)
    return uiString(R.string.follow_remind, title, context(), uiString(action.question))
}

internal data class ProjectAnswer(val question: String, val text: String)

/** Produce a closed, local drafting operation. No provider, web search, intent parser or tool receives the evidence. */
internal fun FollowedProject.guide(): ProjectAnswer {
    val details = listOf(title, contact, change()).filter { it.isNotBlank() }.joinToString(" · ")
    val content = buildString {
        appendLine("**$details**")
        appendLine()
        appendLine(uiString(action.guide))
        if (ProjectStep.PHONE in steps && action in setOf(OpeningAction.DEMO, OpeningAction.REVIEW))
            appendLine(uiString(R.string.follow_phone_extra))
        if (ProjectStep.LAUNCH in steps && action in setOf(
                OpeningAction.MOBILE, OpeningAction.DEMO, OpeningAction.REVIEW, OpeningAction.PLAN))
            appendLine(uiString(R.string.follow_launch_extra))
        appendLine()
        append(uiString(R.string.follow_basis, basis()))
    }
    return ProjectAnswer("$title · ${uiString(action.question)}", content)
}
