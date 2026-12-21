// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Called while holding the mailbox transaction lock, except for the cancellable timer. */
internal class LetterDispatch(
    private val delivery: MailDelivery,
    private val clock: () -> Long,
    private val grant: () -> LetterAccess,
    private val recipient: () -> String?,
    private val exists: (String) -> Boolean,
    private val shared: (PartnerMemory) -> List<MemoryLink>
) {
    fun reconcile(previous: Mailbox, box: Mailbox): Mailbox {
        val part = box.pending ?: return box
        val access = grant()
        val new = part.id != previous.pending?.id
        if (!part.valid(box, clock(), access, exists) ||
            (part.grant.destination.isNotEmpty() && part.grant.destination != recipient()) ||
            (!new && (box.memory != previous.memory || box.workGuidance != previous.workGuidance))) {
            return box.copy(pending = null)
        }
        val facts = if (access.destination.isEmpty() || !box.memory.active(access) || !box.memory.enabled)
            emptyList() else shared(box.memory)
        return when {
            facts == part.homeFacts -> box
            new -> box.copy(pending = part.copy(homeFacts = facts))
            else -> box.copy(pending = null)
        }
    }

    fun saved(previous: Mailbox, box: Mailbox) {
        if (box.pending != previous.pending) delivery.part(box.pending?.due ?: 0L)
    }

    /** WorkManager survives process death. An active process needn't wait for a batched wake-up. */
    fun start(scope: CoroutineScope, state: StateFlow<Mailbox>, deliver: suspend () -> Boolean) {
        scope.launch(Dispatchers.IO) {
            state.map { it.pending }.distinctUntilChanged().collectLatest { pending ->
                if (pending != null) {
                    val remaining = try {
                        Math.subtractExact(pending.due, clock())
                    } catch (_: ArithmeticException) {
                        Long.MAX_VALUE
                    }
                    delay(remaining.coerceIn(0, 30 * LetterPolicy.MINUTE))
                    deliver()
                }
            }
        }
    }
}
