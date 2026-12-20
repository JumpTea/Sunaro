// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.letters.*
import io.sunaro.app.ui.panels.SunaroSheet
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ReportLab(box: LetterBox, close: () -> Unit) {
    val task = box.state.collectAsState().value.tasks.single()
    var selected by remember { mutableStateOf(emptyList<Evidence>()) }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    SunaroSheet("本机报告验收", close, stableHeight = true) {
        if (failed) Text("验收未通过")
        Text(task.goal)
        SourceWatchPanel(task, box.tasks, true, busy, { block ->
            busy = true
            scope.launch {
                try { failed = !withContext(Dispatchers.IO) { block() } }
                finally { busy = false }
            }
        }) { selected = it }
        ExportReviewedReport(task, box, busy)
        ReportSource(box, null, selected.isNotEmpty()) { selected = listOf(it) }
        if (selected.isNotEmpty()) EvidenceList(selected)
    }
}
