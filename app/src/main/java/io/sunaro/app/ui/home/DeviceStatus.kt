// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import android.text.format.Formatter
import androidx.compose.ui.res.stringResource
import io.sunaro.app.R
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import io.sunaro.app.core.DeferralPermission
import io.sunaro.app.core.device.MemorySchedule
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.sunaro.app.core.device.DeviceState
import io.sunaro.app.core.device.readDeviceState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun DeviceStatus(dreamingEnabled: Boolean, permission: DeferralPermission, setPermission: (Boolean) -> Unit,
    schedule: MemorySchedule
) {
    val context = LocalContext.current
    io.sunaro.app.ui.hub.MobileHubEntry()
    var revision by remember { mutableIntStateOf(0) }
    val state by produceState<DeviceState?>(null, revision) {
        value = withContext(Dispatchers.IO) { readDeviceState(context) }
    }
    val snapshot = state ?: return Text("正在读取本机状态…")
    val reasons = snapshot.reasons
    val unknown = "未读取"
    fun bytes(value: Long?) = value?.let { Formatter.formatShortFileSize(context, it) } ?: unknown
    val thermal = when (snapshot.thermal) {
        0 -> "正常"
        1 -> "轻微"
        2 -> "中等"
        null -> unknown
        else -> "较高"
    }
    val source = when (snapshot.plugged) {
        true -> "已接电"
        false -> "电池供电"
        null -> unknown
    }
    val saver = snapshot.saver?.let { if (it) "已开启" else "已关闭" } ?: unknown
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(reasons.joinToString(" · ").ifEmpty { "当前负载建议" }, style = MaterialTheme.typography.titleMedium)
            Text(snapshot.advice)
            Text(when {
                !dreamingEnabled -> "后台记忆整理已关闭"
                permission != DeferralPermission.ALLOWED -> "仅提供建议 · 不改变后台计划"
                reasons.isEmpty() -> "允许按计划整理记忆"
                else -> "暂缓新的后台记忆整理，前台对话照常"
            }, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
        }
    }
    listOf(
        "电量" to ((snapshot.percent?.let { "$it%" } ?: unknown) + " · " + source),
        "省电模式" to saver,
        "系统热压力" to thermal,
        "可用内存" to bytes(snapshot.availableMemory),
        "可用存储" to bytes(snapshot.storageFree)
    ).forEach { (label, value) ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value)
        }
    }
    if (dreamingEnabled && permission == DeferralPermission.UNDECIDED) {
        Text("推荐在低电量、省电、热压力升高或内存、存储紧张时，暂缓后台记忆整理。本机保留最近 12 条调度记录，不含对话或原始读数。")
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = { setPermission(false) }) { Text("不再推荐") }
            Button(onClick = { setPermission(true) }) { Text("允许自动暂缓") }
        }
    }
    if (permission == DeferralPermission.ALLOWED) {
        TextButton(onClick = { setPermission(false) }) { Text("关闭自动暂缓与记录") }
    }
    Text("仅在本机分析。可在「设置 → 记忆与规则」更改授权。", style = MaterialTheme.typography.bodySmall)
    OutlinedButton(onClick = { revision++ }, Modifier.fillMaxWidth()) { Text("刷新状态") }
    val entries by schedule.entries.collectAsStateWithLifecycle()
    if (entries.isNotEmpty() || permission == DeferralPermission.ALLOWED) {
        HorizontalDivider()
        Text("记忆整理 · 调度记录", style = MaterialTheme.typography.titleMedium)
        val writeFailed by schedule.writeFailed.collectAsStateWithLifecycle()
        if (writeFailed) Text(stringResource(R.string.schedule_write_failed), color = MaterialTheme.colorScheme.error)
        if (entries.isEmpty()) Text("暂无记录。定时或对话累积触发后会显示结果，刷新状态不会执行整理。")
        val formatter = remember { java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault()) }
        entries.forEach { entry ->
            Column {
                Text(entry.outcome, style = MaterialTheme.typography.titleSmall)
                Text("${formatter.format(java.util.Date(entry.time))} · ${entry.trigger} · ${entry.reason}",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (entries.isNotEmpty()) {
            val scope = rememberCoroutineScope()
            var confirm by remember { mutableStateOf(false) }
            var failed by remember { mutableStateOf(false) }
            if (failed) Text("清除失败，请重试")
            TextButton(onClick = { confirm = true }) { Text("清空调度记录") }
            if (confirm) AlertDialog(onDismissRequest = { confirm = false },
                title = { Text("清空本机调度记录？") },
                text = { Text("不会删除记忆或更改授权。") },
                confirmButton = { TextButton(onClick = {
                    confirm = false
                    scope.launch { failed = !schedule.clear() }
                }) { Text("清空") } },
                dismissButton = { TextButton(onClick = { confirm = false }) { Text("取消") } })
        }
    }
}
