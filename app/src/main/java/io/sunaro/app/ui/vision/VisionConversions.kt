// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.vision

import android.widget.Toast
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.core.mail.CaptureDraft
import io.sunaro.app.core.mail.CaptureKind
import io.sunaro.app.core.vision.VisionConversionFlow
import io.sunaro.app.core.vision.VisionTargetKind
import io.sunaro.app.ui.shell.SunaroViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

internal val visionPillPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)

// Keep a single frozen selection per screen, independent of streaming captions and recycled rows.
internal class VisionConversionState {
    class Request(val kind: VisionTargetKind, val text: String)
    var pending by mutableStateOf<Request?>(null)
    var saving by mutableStateOf(false)
}

@Composable
internal fun VisionConversionBar(text: String, state: VisionConversionState, modifier: Modifier = Modifier) {
    if (text.isBlank()) return
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((kind, label) in listOf(
            VisionTargetKind.NOTE to "存笔记", VisionTargetKind.CHECKLIST to "转待办",
            VisionTargetKind.CALENDAR_DRAFT to "日历草稿", VisionTargetKind.PLAN_CARD to "存计划卡"
        )) {
            OutlinedButton(
                onClick = { state.pending = VisionConversionState.Request(kind, text) },
                enabled = !state.saving && state.pending == null,
                contentPadding = visionPillPadding
            ) { Text(label, style = MaterialTheme.typography.labelLarge) }
        }
    }
}

@Composable
internal fun VisionConversionDialog(vm: SunaroViewModel, state: VisionConversionState) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val request = state.pending ?: return
    val session = remember(request) { vm.activeSessionId.value }
    LifecycleResumeEffect(request) {
        onPauseOrDispose { if (state.pending === request) state.pending = null }
    }
    fun feedback(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    fun save(success: String, failure: String, write: suspend () -> Boolean) {
        state.saving = true
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO) { vm.activeSessionId.value == session && write() }
                feedback(if (saved) success else failure)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                feedback(failure)
            } finally {
                state.saving = false
            }
        }
    }

    val title: String
    val message: String
    val action: String
    val confirm: (() -> Unit)?
    when (request.kind) {
        VisionTargetKind.NOTE -> {
            val (name, body) = remember(request) { VisionConversionFlow.toNoteDraft(request.text) }
            title = "存为本机笔记"
            message = "$name\n\n$body"
            action = "确认保存"
            confirm = { save("已保存到笔记本", "未能保存笔记") { vm.core.notes.importDraft(name, body) } }
        }
        VisionTargetKind.CHECKLIST -> {
            val paused = vm.core.letters.state.collectAsStateWithLifecycle().value.paused
            val lines = remember(request) { VisionConversionFlow.toChecklistLines(request.text) }
            val problem = remember(lines, paused) {
                when {
                    paused -> "Nim 已暂停，恢复后再保存待办清单。"
                    lines.isEmpty() -> "未识别到可保存的待办项。"
                    else -> CaptureDraft(CaptureKind.CHECKLIST, "", lines.joinToString("\n")).problem()
                }
            }
            title = "整理为 Nim 待办"
            message = problem ?: lines.joinToString("\n") { "• $it" }
            action = "保存清单"
            confirm = if (problem != null) null else ({
                save("已保存 " + lines.size + " 项待办", "未能保存待办清单") {
                    vm.core.letters.tasks.saveChecklistLines(lines) { vm.activeSessionId.value == session }
                }
            })
        }
        VisionTargetKind.CALENDAR_DRAFT -> {
            val draft = remember(request) { VisionConversionFlow.toCalendarDraft(request.text) }
            title = "日历草稿"
            action = "打开日历"
            if (draft == null) {
                message = "请提供一个明确的日期和 24 小时制时间，例如 2027年3月5日 14:30。"
                confirm = null
            } else {
                val step = draft.calendarStep()
                val start = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(draft.start))
                message = "$start · " + step.durationMinutes + " 分钟\n将以下内容交给日历应用，仍需在日历里保存。\n\n" + draft.description
                confirm = {
                    try {
                        context.startActivity(step.intent())
                    } catch (_: RuntimeException) {
                        feedback("无法打开日历，请检查是否有可用的日历应用。")
                    }
                }
            }
        }
        VisionTargetKind.PLAN_CARD -> {
            val offer = remember(request) { VisionConversionFlow.toPlanOffer(request.text, session) }
            title = "存入计划卡包"
            action = "确认制卡"
            if (offer == null) {
                message = "需要至少两行可整理的计划内容。"
                confirm = null
            } else {
                message = offer.title + "\n\n" + offer.body +
                    "\n\n如已配置插画模型，将发送场景和画面描述生成封面，可能产生费用。"
                confirm = {
                    save("已保存到计划卡包", "卡片已保存、曾跳过或暂时无法保存") {
                        vm.core.planCards.resolve(offer, accept = true) { vm.activeSessionId.value == offer.session }
                    }
                }
            }
        }
    }
    AlertDialog(
        onDismissRequest = { state.pending = null },
        title = { Text(title) },
        text = { Text(message, Modifier.verticalScroll(rememberScrollState())) },
        dismissButton = { TextButton({ state.pending = null }) { Text(if (confirm == null) "知道了" else "取消") } },
        confirmButton = {
            if (confirm != null) FilledTonalButton(onClick = {
                if (state.pending === request && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    state.pending = null
                    if (vm.activeSessionId.value == session) confirm() else feedback("会话已切换，请重新确认。")
                }
            }) { Text(action) }
        }
    )
}
