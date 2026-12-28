// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import android.Manifest
import android.app.TimePickerDialog
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.core.brief.humanizeCalendarName
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.mail.MailAccounts
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.panels.PreferenceIcons
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val morningDate = DateTimeFormatter.ofPattern("M月d日 HH:mm", Locale.CHINA)
internal fun morningTime(time: Long?) = time?.takeIf { it > 0 }?.let {
    Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(morningDate)
} ?: "尚未核对"
private fun minuteText(minute: Int) = String.format(Locale.ROOT, "%02d:%02d", minute / 60, minute % 60)
// AndroidBriefReader joins display name and account. Keep the grant and its identity unchanged.
private val BriefChoice.displayLabel: String
    get() {
        if (source.kind != BriefKind.CALENDAR) return label
        val account = label.substringAfter(" · ", "").trim()
        val name = humanizeCalendarName(label.substringBefore(" · "), account)
        return if (account.isBlank() || name == account) name else "$name · $account"
    }

private fun BriefDirectory.label(source: BriefSource): String = choices.firstOrNull { it.source == source }?.displayLabel
    ?: "${source.kind.label} · 暂不可用（${source.key.take(6)}）"

@Composable
internal fun MorningCard(state: BriefState, open: () -> Unit) {
    val now = System.currentTimeMillis()
    Surface(onClick = open, shape = SunaroRadius.Lg, color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(SunaroSpace.md), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("本机晨报", style = MaterialTheme.typography.titleSmall)
            Text(buildList {
                if (state.checked > 0) add("${morningTime(state.checked)} · ${state.pending(now).size} 项待确认")
                if (state.missing.isNotEmpty()) add("${state.missing.size} 个来源待补查")
                if (state.needsReview(now)) add("请检查已授权的来源")
            }.joinToString("\n"), style = MaterialTheme.typography.bodyMedium)
            Text("展开晨报", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun BriefHint(text: String) = Text(text, style = MaterialTheme.typography.bodySmall,
    color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
internal fun RoutineSources(briefs: LocalBriefings, state: BriefState, rule: NimRoutine, enabled: Boolean, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val original = state.scopes[rule.id]
    val eligible = state.grants.filterValues { grant -> rule.steps.any { it.kind == grant.source.kind.step && it.effectiveAutoRun } }
    var follow by remember(original, eligible) { mutableStateOf(original == null) }
    var keys by remember(original, eligible) { mutableStateOf(original ?: eligible.keys) }
    var directory by remember { mutableStateOf<BriefDirectory?>(null) }
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(briefs, eligible) { directory = briefs.refresh() }
    SunaroSheet("读取范围", close, stableHeight = true) {
        Text(rule.title, style = MaterialTheme.typography.titleMedium)
        BriefHint("只影响这条规则。跟随晨报会包含以后新增的同类来源。手选后，即使全部取消，也不会自动加入新来源。")
        SourceToggle("跟随晨报", follow, enabled && !busy) { follow = it }
        if (eligible.isEmpty()) BriefHint("暂无可用来源。请在 Nim 的应用中打开本机晨报，先授权邮箱或日历。")
        for ((key, grant) in eligible) {
            val label = directory?.label(grant.source) ?: "正在核对来源…"
            SourceToggle(label, follow || key in keys, enabled && !follow && !busy && directory != null) {
                keys = if (it) keys + key else keys - key
            }
        }
        if (!follow && keys.isEmpty()) BriefHint("这条规则将跳过邮箱和日历。")
        if (!enabled) BriefHint("恢复 Nim 并选择 1 档或 2 档后可更改范围。")
        if (failed) Text("范围已变化，请重新核对。", color = MaterialTheme.colorScheme.error)
        Button({
            busy = true
            scope.launch {
                failed = !briefs.select(rule, if (follow) null else keys, state.grants)
                busy = false
                if (!failed) close()
            }
        }, enabled = enabled && !busy && directory != null) { Text("保存范围") }
    }
}

@Composable
private fun SourceToggle(label: String, checked: Boolean, enabled: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, enabled, Role.Checkbox, change),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Checkbox(checked, null, enabled = enabled)
        Text(label, Modifier.weight(1f))
    }
}

private data class ProposedSource(val choice: BriefChoice, val affected: Map<String, String>)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MorningPanel(
    service: LetterBox,
    briefs: LocalBriefings,
    access: LetterAccess,
    accounts: MailAccounts,
    clock: () -> Long = System::currentTimeMillis,
    close: () -> Unit
) {
    val state by briefs.state.collectAsStateWithLifecycle()
    val problem by briefs.problem.collectAsStateWithLifecycle()
    val box by service.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val enabled = !problem && !box.paused && box.pauseRevision >= 0 && effectiveRoutineTier(access) > 0
    var directory by remember { mutableStateOf<BriefDirectory?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var manage by remember { mutableStateOf(state.grants.isEmpty() || state.needsReview(clock())) }
    var settings by remember { mutableStateOf(false) }
    var proposed by remember(enabled, state.grants, state.scopes, box.routines) { mutableStateOf<ProposedSource?>(null) }
    var review by remember(enabled, box.pauseRevision) { mutableStateOf<VerifiedMorning?>(null) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var now by remember { mutableLongStateOf(clock()) }
    var foreground by remember { mutableStateOf(false) }
    var sessionGen by remember { mutableIntStateOf(0) }
    var page by remember(state.checked) { mutableIntStateOf(1) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) notice = "没有日历读取权限，仍可使用邮箱。"
        reload++
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        foreground = true
        sessionGen++
        reload++
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        foreground = false
        sessionGen++
        review = null
        proposed = null
        directory = null
    }
    LaunchedEffect(foreground, reload, manage) {
        if (!foreground) return@LaunchedEffect
        now = clock()
        directory = briefs.refresh(picker = manage)
        while (true) { now = clock(); delay(1_000) }
    }
    fun perform(block: suspend () -> String) {
        if (busy) return
        busy = true
        notice = ""
        scope.launch {
            try { notice = block() } finally { busy = false; now = clock() }
        }
    }
    val verified = review
    LaunchedEffect(verified, enabled, foreground, state, now) {
        if (verified != null && (!enabled || !foreground || !verified.valid())) {
            review = null
        }
    }
    if (verified != null && enabled && foreground && verified.valid()) {
        MorningReview(briefs, service, accounts, verified, state, box.tasks, now) { result ->
            review = null
            notice = result
        }
        return
    }
    val pending = proposed
    if (pending != null && foreground) {
        val choice = pending.choice
        SunaroSheet("授权只读", { if (!busy) proposed = null }, dismissible = !busy) {
            Text(choice.displayLabel, style = MaterialTheme.typography.titleMedium)
            val data = if (choice.source.kind == BriefKind.MAIL) "新邮件正文，包括已在别处读过的来信" else "会议详情和忙闲时间"
            Text("允许 Nim 在后台和锁屏时读取该来源的$data。只在本机处理，原文不会发给模型。")
            BriefHint("首次和中断后最多回看 7 天。建议、时间和来源链接加密保留 7 天。授权持续到撤销、换号或权限失效，每 30 天提示检查。")
            Text("将跟随新增来源的例行任务", style = MaterialTheme.typography.titleSmall)
            if (pending.affected.isEmpty()) BriefHint("没有受影响的规则。")
            pending.affected.values.forEach { Text("• $it") }
            BriefHint("手选范围的规则保持原样。授权不允许自动发信或修改日历。")
            Button({ perform {
                val saved = briefs.authorize(choice.source, pending.affected)
                proposed = null
                reload++
                if (saved) "已授权只读。" else "来源或规则已变化，请重新核对。"
            } }, enabled = enabled && !busy) { Text("确认授权只读") }
            TextButton({ proposed = null }, enabled = !busy) { Text("暂不授权") }
        }
        return
    }
    SunaroSheet("本机晨报", close, stableHeight = true) {
        if (problem) {
            Text("无法安全读取晨报，自动检查已停止。可清空本机晨报和授权后重新设置。", color = MaterialTheme.colorScheme.error)
            var confirm by remember { mutableStateOf(false) }
            if (!confirm) OutlinedButton({ confirm = true }) { Text("清空晨报与授权") }
            else Button({ perform { if (withContext(Dispatchers.IO) { briefs.clear() }) "已清空。" else "未能清空，请检查本机存储。" } }) {
                Text("确认清空晨报与授权")
            }
            if (notice.isNotBlank()) Text(notice)
            return@SunaroSheet
        }
        if (!enabled) Text(if (box.paused) "Nim 已暂停。仍可撤销来源或关闭定时晨报。" else "选择 1 档或 2 档可启用本机晨报。")
        val book = directory
        val waiting = state.pending(now).sortedByDescending { it.important }
        val missing = state.missing.size
        if (book != null) {
            Text(when {
                state.grants.isEmpty() -> "从一个邮箱或日历开始"
                state.checked == 0L -> "已选 ${state.grants.size} 个来源，还没有核对"
                else -> "${waiting.size} 项待确认 · ${morningTime(state.checked)}"
            }, style = MaterialTheme.typography.titleMedium)
            if (missing > 0) BriefHint("有 $missing 个来源未查完。下方可能包含上次的结果，定时晨报会在当天补查。")
            if (state.needsReview(now)) BriefHint("已有来源满 30 天，请检查读取范围。授权仍然有效。")
        } else BriefHint("正在核对授权…")
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (notice.isNotBlank()) Text(notice, color = MaterialTheme.colorScheme.primary)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.grants.isNotEmpty()) Button({ perform {
                val completed = briefs.scan()
                "本次完整核对了 ${completed.size} 个来源。"
            } }, enabled = enabled && !busy && book != null) { Text("立即核对") }
            if (missing > 0) OutlinedButton({ perform {
                briefs.scan(retry = true)
                if (briefs.state.value.missing.isEmpty()) "已补查。" else "部分来源仍待补查。"
            } }, enabled = enabled && !busy) { Text("补查缺失来源") }
            OutlinedButton({ manage = !manage }) {
                SunaroIcon(if (manage) SunaroIcons.ChevronDown else SunaroIcons.Link, null, size = 16.dp)
                Spacer(Modifier.width(6.dp))
                Text(if (manage) "收起来源" else "管理来源")
            }
            FilledTonalButton({ settings = !settings }) {
                SunaroIcon(PreferenceIcons.Clock, null, size = 16.dp)
                Spacer(Modifier.width(6.dp))
                Text(state.minute?.let { "每天 ${minuteText(it)}" } ?: "设置时间")
            }
        }
        if (settings) {
            BriefHint("按当地时间每天检查一次，22 点到次日 8 点保持安静。通知只显示就绪提示和待确认数量。实际送达受系统调度影响。")
            val minute = state.minute ?: 510
            var picking by remember { mutableStateOf(false) }
            if (picking) DisposableEffect(context) {
                val dialog = TimePickerDialog(context, { _, hour, min ->
                    val selected = hour * 60 + min
                    if (selected !in FIRST_BRIEF_MINUTE..LAST_BRIEF_MINUTE) notice = "请选择 08:00 至 21:59。"
                    else perform { if (briefs.schedule(selected)) "已设为每天 ${minuteText(selected)}。" else "未能设置时间。" }
                }, minute / 60, minute % 60, true)
                dialog.setOnDismissListener { picking = false }
                dialog.show()
                onDispose { dialog.dismiss() }
            }
            if (state.grants.isEmpty()) BriefHint("先授权一个来源，再选择时间。")
            OutlinedButton({ picking = true }, enabled = enabled && !busy && state.grants.isNotEmpty()) { Text("选择每日时间") }
            if (state.minute != null) TextButton({ perform { if (briefs.schedule(null)) "已关闭定时晨报。" else "关闭失败。" } }, enabled = !busy) {
                Text("关闭定时晨报")
            }
            NimNotificationOption(access.notify) { on -> service.change { it.copy(notify = on) } }
            if (!access.notify) BriefHint("Nim 通知已关闭，仍可在这里查看结果。")
        }
        if (manage && book != null) {
            HorizontalDivider()
            Text("后台只读来源", style = MaterialTheme.typography.titleSmall)
            BriefHint("可在锁屏时读取所选来源。取消授权会立即清除该来源的建议和检查进度。")
            for (kind in BriefKind.entries) {
                val choices = book.choices.filter { it.source.kind == kind }
                val grants = state.grants.values.filter { it.source.kind == kind }
                Text(kind.label, style = MaterialTheme.typography.titleSmall)
                if (kind in book.unavailable) BriefHint("部分${kind.label}暂不可用，已保留上次进度。")
                else if (kind == BriefKind.CALENDAR && context.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
                    OutlinedButton({ permission.launch(Manifest.permission.READ_CALENDAR) }, enabled = enabled) { Text("允许查看日历列表") }
                } else if (choices.isEmpty() && grants.isEmpty()) BriefHint(if (kind == BriefKind.MAIL) "请先在邮箱连接并验证账号。" else "没有可读的可见日历。")
                for (grant in grants) {
                    val key = grant.source.key
                    Text(book.label(grant.source))
                    val point = state.progress[key]
                    BriefHint(buildString {
                        append("上次成功 · ${morningTime(point?.success)}")
                        if (key in state.missing) append(if (point?.incomplete == true) " · 尚有来信未查完" else " · 待补查")
                        if (point != null && point.skipped > 0) append(" · 跳过 ${point.skipped} 封无法安全提取的邮件")
                    })
                    TextButton({ perform {
                        if (briefs.revoke(key)) "已撤销并清除该来源的晨报数据。" else "撤销失败。"
                    } }, enabled = !busy) { Text("撤销授权") }
                }
                for (choice in choices.filter { it.source.key !in state.grants }) {
                    OutlinedButton({ proposed = ProposedSource(choice, state.affectedRules(kind, box.routines)) }, enabled = enabled && !busy) {
                        Text("授权 · ${choice.displayLabel}")
                    }
                }
            }
            if (state.needsReview(now)) OutlinedButton({ perform {
                if (briefs.reviewed(state.grants)) "已检查当前范围。" else "请重新核对来源。"
            } }, enabled = enabled && !busy) { Text("已检查全部来源") }
            OutlinedButton({ reload++ }) { Text("刷新来源列表") }
        }
        if (enabled && book != null && foreground) {
            val hasCalendarGrant = state.grants.values.any { it.source.kind == BriefKind.CALENDAR }
            for (item in waiting.take(page * 12)) key(item.key) {
                val grant = state.grants[item.source]
                if (grant != null) {
                    Surface(Modifier.fillMaxWidth(), shape = SunaroRadius.Lg, color = MaterialTheme.colorScheme.surfaceVariant) {
                        Column(Modifier.padding(SunaroSpace.md), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            BriefHint(book.label(grant.source) + if (item.source in state.missing) " · 上次结果" else "")
                            MorningDetails(item, state.slots(item, now), now = now, hasCalendarGrant = hasCalendarGrant)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton({
                                    val startedSession = sessionGen
                                    perform {
                                        val opened = briefs.openReview(item)
                                        if (foreground && sessionGen == startedSession) review = opened
                                        if (opened == null) "无法核对原件，请刷新来源后重试。" else ""
                                    }
                                }, enabled = !busy) { Text("核对原件") }
                                TextButton({ perform { if (briefs.done(item)) "已标为处理过。" else "事项已变化。" } }, enabled = !busy) { Text("已处理") }
                            }
                        }
                    }
                }
            }
            if (waiting.size > page * 12) TextButton({ page++ }) { Text("显示更多事项") }
        }
    }
}
