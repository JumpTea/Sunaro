// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.letters

import kotlinx.serialization.Serializable

/** Defaults shape a preview only. No URL, message, account, filename or grant is part of a sample. */
@Serializable
internal enum class ChoiceKind { FORMAT, DEPTH, ALERT }

@Serializable
internal data class LocalDefault(
    val samples: List<Int> = emptyList(),
    val selected: Int? = null,
    val previous: Int? = null
) {
    // Propose from two choices, evaluate once on the next observation. A tie is discarded.
    val suggestion get() = samples.firstOrNull()?.takeIf { value ->
        samples.size == 3 && samples.all { it == value } && value != selected
    }

    fun observe(value: Int): LocalDefault {
        if (suggestion != null) return if (suggestion == value) this else copy(samples = listOf(value))
        val updated = samples + value
        return copy(samples = if (updated.size >= 3 && updated.distinct().size != 1) emptyList()
            else updated.takeLast(3))
    }
}

internal fun ChoiceKind.accepts(value: Int) = when (this) {
    ChoiceKind.FORMAT -> value in ReportFormat.entries.indices
    ChoiceKind.DEPTH -> value in 1..6
    ChoiceKind.ALERT -> value in MonitorCadence.entries.indices
}

internal enum class DefaultAction { OBSERVE, ACCEPT, REJECT, ROLLBACK }

internal fun ToolWorkflow.preference(kind: ChoiceKind, action: DefaultAction, value: Int? = null): ToolWorkflow? {
    val current = defaults[kind] ?: LocalDefault()
    val updated = when (action) {
        DefaultAction.OBSERVE -> if (learning && value != null && kind.accepts(value))
            current.observe(value) else return null
        DefaultAction.ACCEPT -> if (learning && value != null && kind.accepts(value) && current.suggestion == value)
            LocalDefault(selected = value, previous = current.selected) else return null
        DefaultAction.REJECT -> current.copy(samples = emptyList())
        DefaultAction.ROLLBACK -> LocalDefault(selected = current.previous)
    }
    return copy(defaults = defaults + (kind to updated))
}
