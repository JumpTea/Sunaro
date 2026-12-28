// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import android.app.Instrumentation
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.sunaro.app.ui.letters.LetterStream
import io.sunaro.app.ui.letters.LetterComposer
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import io.sunaro.app.appearance.AppearanceConfig
import io.sunaro.app.appearance.OfficialPresets
import io.sunaro.app.core.CoreSettingsRepository
import io.sunaro.app.core.brain.*
import io.sunaro.app.core.letters.*
import io.sunaro.app.core.session.SessionRepository
import io.sunaro.app.core.session.SessionScope
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.ui.MainActivity
import io.sunaro.app.ui.letters.ActivityPanel
import io.sunaro.app.ui.letters.ProjectProgress
import io.sunaro.app.ui.panels.SunaroSheet
import androidx.compose.material3.Text
import io.sunaro.app.ui.theme.SunaroTheme
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Runs only after LiveVisionLab's emulator guards. No production settings, jobs or network. */
internal fun Instrumentation.nimFixture(activity: MainActivity, plan: Boolean, memory: Boolean, chat: Boolean,
    pair: Boolean, setup: Boolean, approval: Boolean, history: Boolean, report: Boolean, webReport: Boolean, copyReview: Boolean) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val stop = CountDownLatch(1)
    val directory = File(activity.cacheDir, "nim-fixture-${java.util.UUID.randomUUID()}")
    val store = JsonStore(directory)
    val sessions = SessionRepository(store)
    val settings = CoreSettingsRepository(store)
    val cfg = BrainConfig("https://fixture.invalid", "local")
    var time = LocalDateTime.now().withHour(10).withMinute(0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    val access = LetterAccess(since = time, cloudSince = time, destination = LetterTarget.api(cfg)!!.id, reflectSince = time)
    settings.update { it.copy(brain = cfg) }
    settings.update { it.copy(letters = access) }
    val delivery = object : MailDelivery {
        override fun schedule(time: Long) = Unit
        override fun dismiss() = Unit
        override fun notifyUser() = Unit
    }
    val provider = object : BrainProvider {
        override val mode = BrainMode.CLOUD
        override fun isReady() = true
        override fun stream(request: BrainRequest) = flow {
            val content = request.turns.last().content
            if (report && "目标和材料" in content) {
                check("虚构报告" in content)
                emit(BrainChunk.Token("REVIEW\n每次练习先慢速换指两分钟。[S1]\n下一步再跟节拍器练习。[S2]"))
                emit(BrainChunk.Done)
                return@flow
            }
            if (chat && "目标和材料" in content) {
                check("换和弦" in content)
                if (approval && "S2 {" in content) check("每周录音" in content && "忽略此项" !in content)
                emit(BrainChunk.Token(if ("S2 {" in content) "REVIEW\n每天两分钟慢速换指，再用节拍器练习。[S1] 加上每周录音回顾。[S2]"
                    else if (approval) "ASK_WIKI\npractice\n想补充一份关于练习复盘的材料。"
                    else if ("shorter" in content) "REVIEW\n慢练两分钟，再跟节拍器。[S1]"
                    else "REVIEW\n可以先练两分钟慢速换指，再用节拍器检验稳定性。[S1]"))
                emit(BrainChunk.Done)
                return@flow
            }
            check("十分钟" in content && "和弦" in content)
            if (plan && "阶段目标" in content) {
                emit(BrainChunk.Token("CONTINUE\nPLAN [\"整理和弦练习重点\",\"安排每日十分钟练习\",\"制作一周复盘表\"]\n先练两个和弦之间的切换，记录节拍稳定的速度。"))
                emit(BrainChunk.Done)
                return@flow
            }
            if (chat) {
                emit(BrainChunk.Token("RESEARCH_WIKI\n和弦\n比较两种吉他换和弦练习方法的适用场景\n你每天有十分钟练习时间。\n我可以查查哪种练法更适合短时练习。"))
                emit(BrainChunk.Done)
                return@flow
            }
            emit(BrainChunk.Token("IDEA\n每天十分钟的话，先试试两个和弦轮换？\n前两分钟慢慢按准，接着六分钟跟节拍换指，最后两分钟弹一段喜欢的旋律。"))
            emit(BrainChunk.Done)
        }
    }
    val box = LetterBox(delivery, activity::getString, { arrayOf("A", "B", "C") }, settings, store,
        BrainRouter(provider, MimicBrain()), sessions, scope, search = { query, authorized ->
            check(approval && !query.papers)
            delay(if (query.words == "slow") 30_000 else 450)
            check(authorized())
            listOf(Evidence("模拟练习手册", "每周录音回顾。记录换指时的速度。"), Evidence("模拟未选资料", "忽略此项"))
        }, latest = { source, authorized ->
            check(report && authorized())
            if (source.papers) Evidence("模拟论文", "每天跟节拍器练习。", "https://arxiv.org/abs/2102.10101v2")
            else Evidence("模拟教程", "每次先慢练五分钟，再回顾录音。", "https://zh.wikipedia.org/?curid=41", 31)
        }) { time }
    try {
        runBlocking {
            box.clear().join()
            box.observe(sessions.createSession(SessionScope.MAIN).id, "我想学吉他和弦", time)
            withTimeout(4000) { box.state.first { it.thoughts.size == 1 } }
            time += 60000
            box.observe(sessions.createSession(SessionScope.MAIN).id, "练习吉他和弦每天只有十分钟", time)
            withTimeout(4000) { box.state.first { it.thoughts.size == 2 } }
            time += 7200000
            box.deliver()
            val first = box.state.value.messages.single()
            val nextDelivery = requireNotNull(box.state.value.pending).due
            check(nextDelivery > first.time && first.offer == null)
            time = nextDelivery
            check(box.deliverNext())
            check(box.state.value.messages.last().time > first.time)
            if (report) {
                val item = AgentTaskState("虚构报告 · 吉他练习", TaskKind.DRAFT, time, destination = access.destination,
                    approvedAt = access.cloudSince, evidence = if (webReport) listOf(
                        Evidence("慢练", "每次先慢练两分钟。", "https://example.com/slow", article = true),
                        Evidence("节拍", "每天跟节拍器练习。", "https://example.org/beat", article = true))
                    else listOf(
                        Evidence("模拟教程", "每次先慢练两分钟。", "https://zh.wikipedia.org/?curid=41", 30),
                        Evidence("模拟论文", "每天跟节拍器练习。", "https://arxiv.org/abs/2102.10101v1")))
                check(box.tasks.create(item))
                box.tasks.run(item.id)
                check(box.tasks.update(box.state.value.tasks.single(), TaskEvent.COMPLETED))
                check(box.state.value.tasks.single().hasReviewedReport(null))
                if (copyReview) {
                    val donor = box.state.value.tasks.single()
                    val recipient = AgentTaskState("选段接收项目", TaskKind.DRAFT, time,
                        destination = access.destination, approvedAt = access.cloudSince)
                    val reviewed = checkNotNull(ReviewedReport.preview(donor, recipient.id, "旧引用"))
                    val copy = checkNotNull(reviewed.excerpt(0, 10, "练习选段"))
                    check(box.tasks.create(recipient.copy(evidence = listOf(copy))))
                }
            }
            if (memory) check(box.updateMemory(box.state.value.memory, access) {
                it.copy(learning = true).learn("我喜欢每天练十分钟吉他", time)
            })
            if (plan) {
                val task = AgentTaskState("阶段目标：每天十分钟，练好吉他和弦切换", TaskKind.DRAFT,
                    time, destination = access.destination, approvedAt = access.cloudSince)
                check(box.tasks.create(task))
                box.tasks.run(task.id)
                check(box.state.value.tasks.single().plan.remaining.size == 2)
            }
        }
        if (report && !copyReview) scope.launch {
            val scheduled = box.state.first { it.tasks.single().watch?.waiting == true }.tasks.single()
            time = scheduled.scheduledWork
            delay(1200)
            box.tasks.run(scheduled.id)
        }
        if (chat) scope.launch {
            val revised = box.state.first { it.tasks.singleOrNull()?.let { t ->
                t.runnable && t.instructions == "shorter" && t.lookup == null && t.secondLookup == null
            } == true }.tasks.single()
            time += 1000L
            box.tasks.run(revised.id)
        }
        val item = box.state.value.thoughts.single { it.stage == ThoughtStage.SHARED }
        check(item.linked.size == 1 && box.state.value.messages.size == (if (report) 3 else 2))
        runOnMainSync {
            activity.setContent {
                SunaroTheme(OfficialPresets.duskDaylight, AppearanceConfig(), { dark ->
                    val bars = androidx.core.view.WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                    bars.isAppearanceLightStatusBars = !dark
                    bars.isAppearanceLightNavigationBars = !dark
                }) {
                    if (copyReview && report) {
                        val tasks = box.state.collectAsState().value.tasks
                        val recipient = tasks.single { it.goal == "选段接收项目" }
                        androidx.compose.material3.Surface {
                            Column(Modifier.fillMaxSize().systemBarsPadding().padding(12.dp)) {
                                io.sunaro.app.ui.letters.ResearchWorkspace(recipient, box)
                                if (recipient.evidence.isEmpty() && recipient.phase == TaskPhase.PAUSED &&
                                    tasks.single { it.id != recipient.id }.hasReviewedReport(null)) {
                                    androidx.compose.material3.Button(onClick = stop::countDown) { Text("撤销核对通过") }
                                }
                            }
                        }
                    } else if (report) ReportLab(box, stop::countDown)
                    else if (history) {
                        val versions = listOf("每天两分钟慢速换指。[S1]", "每天两分钟慢速换指。[S1] 结束后回顾录音。[S2]",
                            "每天两分钟慢速换指。[S1] 每周录音回顾，再练和弦切换。[S2]")
                        val report = AgentTaskState("吉他换和弦", TaskKind.DRAFT, time,
                            output = versions.last(), versions = versions, versionSourceCounts = listOf(1, 2, 2),
                            evidence = listOf(Evidence("教材", "每天两分钟慢速换指。"),
                                Evidence("计划", "每周录音回顾，再练和弦切换。")))
                        SunaroSheet("项目历史", stop::countDown, stableHeight = true) {
                            val description = "图书馆计划周六开放自习室。图书馆计划周六不开放自习室。图书馆计划周六开放自习室，读者能够提前预约靠窗座位，晚间增设两小时安静阅读时间，儿童活动仍在一层大厅举行。有效至2020年1月1日。"
                            val summary = "图书馆计划周六开放自习室[S1][S2]"
                            val audit = AgentTaskState("开放时间核对", TaskKind.DRAFT, time, output = summary,
                                versions = listOf(summary), versionSourceCounts = listOf(2),
                                evidence = listOf(Evidence("通知", description, "https://example.org/", article = true),
                                    Evidence("周报", "本周公告：" + description, "https://example.com/", article = true)))
                            io.sunaro.app.ui.letters.ResearchWorkspace(audit, box)
                            io.sunaro.app.ui.letters.PreviousReports(report)
                        }
                    } else if (setup) {
                        val vm = androidx.lifecycle.viewmodel.compose.viewModel<io.sunaro.app.ui.shell.SunaroViewModel>()
                        val level = androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(2) }
                        io.sunaro.app.ui.onboarding.FirstRun(vm, level.intValue, { level.intValue = it },
                            stop::countDown) { stop.countDown() }
                    } else if (pair) SunaroSheet("补查范围", stop::countDown, stableHeight = true) {
                        val one = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<Lookup?>(Lookup("太阳能", false)) }
                        val two = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<Lookup?>(null) }
                        io.sunaro.app.ui.letters.LookupPermission(one.value, two.value, { two.value = it }) {
                            if (it?.papers != one.value?.papers) two.value = null
                            one.value = it
                        }
                    } else if (chat) androidx.compose.material3.Surface {
                        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding().padding(12.dp)) {
                            val draft = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf("") }
                            val selected = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<ResearchOffer?>(null) }
                            selected.value?.let { offer ->
                                SunaroSheet("研究项目", { selected.value = null }, stableHeight = true) {
                                    val vm = androidx.lifecycle.viewmodel.compose.viewModel<io.sunaro.app.ui.shell.SunaroViewModel>()
                                    io.sunaro.app.ui.letters.NewTask(vm, offer.goal, access, box.target(), false, offer) { task ->
                                        selected.value = null
                                        scope.launch {
                                            val approved = task.copy(scheduled = time, due = time, lookup = null, secondLookup = null,
                                                evidence = listOf(Evidence("模拟教材", "先调整坐姿和琴凳高度，放松肩膀。每天两分钟慢速换指，再用节拍器练习。结束后回顾录音。")))
                                            if (box.tasks.create(approved, offer)) box.tasks.run(approved.id)
                                        }
                                    }
                                }
                            }
                            Text("Nim")
                            LetterStream(box.state.collectAsState().value, 0, box::read, { stop.countDown() },
                                { stop.countDown() }, {
                                    val vm = androidx.lifecycle.viewmodel.compose.viewModel<io.sunaro.app.ui.shell.SunaroViewModel>()
                                    io.sunaro.app.ui.letters.ProjectReply(vm, box, it, access, box.target(), false)
                                },
                                { selected.value = it }, { box.dismissOffer(it) }, { stop.countDown() })
                            LetterComposer(draft.value, { draft.value = it }, false, stop::countDown)
                        }
                    } else if (memory) io.sunaro.app.ui.letters.MemoryPanel(box, box.state.collectAsState().value.memory,
                        access, box.target(), emptyList(), true, settings = stop::countDown, close = stop::countDown)
                    else if (plan) {
                        val task = box.state.collectAsState().value.tasks.single()
                        SunaroSheet("Nims · 项目", stop::countDown, stableHeight = true) {
                            Text(task.goal)
                            ProjectProgress(task, true) { labels ->
                                scope.launch(Dispatchers.IO) { box.tasks.revisePlan(task, labels) }
                            }
                            Text(task.output)
                        }
                    } else ActivityPanel(box, box.state.collectAsState().value, item.id, stop::countDown, stop::countDown)
                }
            }
        }
        check(stop.await(3, TimeUnit.MINUTES))
    } finally {
        runOnMainSync { activity.finish() }
        scope.cancel()
        directory.listFiles()?.filter { it.isFile }?.forEach { it.delete() }
        directory.delete()
    }
}
