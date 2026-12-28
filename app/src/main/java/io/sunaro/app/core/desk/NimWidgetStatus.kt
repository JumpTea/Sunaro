// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.core.desk

/** Strictly aggregate, privacy-safe counts rendered in the Glance widget Nim status bar. */
data class NimWidgetStatus(
    val paused: Boolean,
    val morningLabel: String,
    val agendaLabel: String
)

object NimWidgetStatusFormatter {
    fun format(paused: Boolean, morningPending: Int, agendaPending: Int): NimWidgetStatus {
        val safeMorning = morningPending.coerceAtLeast(0)
        val safeAgenda = agendaPending.coerceAtLeast(0)
        return NimWidgetStatus(
            paused = paused,
            morningLabel = if (paused) "Nim 已暂停" else "晨报 $safeMorning",
            agendaLabel = "待办 $safeAgenda"
        )
    }
}
