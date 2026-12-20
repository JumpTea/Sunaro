// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

/** Bind a local draft to its visible recipient, including a new grant for the same service. */
internal data class ProjectRecipient(val target: LetterTarget, val approvedAt: Long) {
    companion object {
        fun from(access: LetterAccess, target: LetterTarget?): ProjectRecipient? =
            if (target == null || !access.enabled || target.id.isBlank() || access.destination != target.id ||
                access.cloudSince <= 0) null else ProjectRecipient(target, access.cloudSince)
    }
}

/** Settings can revoke the model outside the inbox, including while the process is stopped. */
internal fun Mailbox.reconcileProjects(access: LetterAccess, time: Long): Mailbox {
    val connected = access.enabled && access.cloudSince > 0 && access.destination.isNotBlank()
    val updated = tasks.map { task ->
        if (!task.cloud || task.offline || (connected && task.destination == access.destination &&
                task.approvedAt == access.cloudSince)) return@map task
        val active = task.runnable || task.phase == TaskPhase.RUNNING || task.proposed != null
        val next = if (active) task.transition(time, TaskPhase.PAUSED, TaskEvent.PAUSED) else task
        next.stopWatch(time, TaskEvent.WATCH_STOPPED)
            .copy(proposed = null, lookup = null, secondLookup = null, candidates = emptyList())
    }
    val retained = messages.map { line ->
        if (line.offer != null && (!connected || line.time < access.cloudSince))
            line.copy(offer = null, offerClosed = true)
        else line
    }
    val current = currentGuidance()
    return copy(tasks = updated, messages = retained, guidance = "",
        workGuidance = if (current.draft || current.approved(access)) current else WorkGuidance(),
        memory = if (connected && memory.active(access)) memory else PartnerMemory())
}
