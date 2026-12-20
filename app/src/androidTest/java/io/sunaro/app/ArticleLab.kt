// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app

import android.app.Instrumentation
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.sunaro.app.appearance.AppearanceConfig
import io.sunaro.app.appearance.OfficialPresets
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.MainActivity
import io.sunaro.app.ui.letters.ArticlePicker
import io.sunaro.app.ui.theme.SunaroTheme
import kotlinx.coroutines.delay
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val SAMPLE_URL = "https://example.com/"
private const val FIRST = "清晨的阳光照亮了树叶。"
private const val SECOND = "Morning sunlight reaches the leaves."

/** The emulator-only route injects synthetic HTML. No HTTP client, project storage or model. */
internal fun Instrumentation.articleFixture(activity: MainActivity) {
    val stop = CountDownLatch(1)
    var verified = false
    try {
        runOnMainSync {
            activity.setContent {
                SunaroTheme(OfficialPresets.duskDaylight, AppearanceConfig(), { dark ->
                    val bars = androidx.core.view.WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                    bars.isAppearanceLightStatusBars = !dark
                    bars.isAppearanceLightNavigationBars = !dark
                }) {
                    Surface(Modifier.fillMaxSize()) {
                        ArticleLab { success ->
                            verified = success
                            stop.countDown()
                        }
                    }
                }
            }
        }
        check(stop.await(5, TimeUnit.MINUTES) && verified)
    } finally {
        runOnMainSync { activity.finish() }
    }
}

@Composable
private fun ArticleLab(exit: (Boolean) -> Unit) {
    var reads by remember { mutableIntStateOf(0) }
    var evidence by remember { mutableStateOf<List<Evidence>>(emptyList()) }
    val selected = evidence.singleOrNull()
    val verified = reads > 0 && selected != null && selected.article && selected.url == SAMPLE_URL &&
        selected.excerpt in listOf(FIRST, SECOND) && Research.valid(evidence)
    BackHandler { exit(verified) }
    Column(Modifier.systemBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("网页选段 · 离线验收", style = MaterialTheme.typography.titleLarge)
        Text(SAMPLE_URL)
        Text("模拟读取 $reads 次 · 已加入 " + evidence.size + " 份")
        if (evidence.isEmpty()) {
            ArticlePicker(emptyList(), read = { address ->
                if (address.url.toString() != SAMPLE_URL) throw ArticleReadFailure(ArticleFailure.ADDRESS)
                reads++
                delay(750)
                val html = "<html><body><nav>skip</nav><p>$FIRST</p><p>$SECOND</p></body></html>"
                PublicArticle.decode(address, html.encodeToByteArray(), true).also {
                    check(it.text == "$FIRST\n$SECOND" && !it.clipped && !it.incomplete)
                }
            }) { evidence = it }
        } else {
            Text(if (verified) "整段校验通过" else "请重选一个完整段落")
            selected?.let { Text(it.title); Text(it.excerpt) }
            TextButton({ evidence = emptyList() }) { Text("重新选取") }
        }
        OutlinedButton({ exit(verified) }) { Text("退出验收") }
    }
}

/** Exercise the same controls with a fixed offline source. Never dispatch the search intent here. */
internal fun Instrumentation.runPageLab(activity: MainActivity) {
    val intent = requireNotNull(io.sunaro.app.ui.letters.discoveryIntent("solar panel"))
    check(intent.action == android.content.Intent.ACTION_WEB_SEARCH)
    check(intent.getStringExtra(android.app.SearchManager.QUERY) == "solar panel")
    check(intent.extras?.size() == 1 && intent.data == null && intent.clipData == null)
    check(io.sunaro.app.ui.letters.discoveryIntent("user@example.org") == null)
    val letters = (targetContext.applicationContext as io.sunaro.app.core.CoreHost).core.letters
    val stop = CountDownLatch(1)
    runOnMainSync {
        activity.setContent {
            SunaroTheme(OfficialPresets.duskDaylight, AppearanceConfig(), { }) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.systemBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
                        BackHandler { stop.countDown() }
                        io.sunaro.app.ui.letters.PageSearch(letters, "battery", emptyList(), MaterialLimit.FULL,
                            add = { stop.countDown() }, read = { address ->
                                if (address.url.toString() != SAMPLE_URL) throw ArticleReadFailure(ArticleFailure.ADDRESS)
                                ArticlePreview(address, "a".repeat(1200) + "energy outlook", false)
                            }, authorized = { true })
                    }
                }
            }
        }
    }
    stop.await(5, TimeUnit.MINUTES)
    runOnMainSync { activity.finish() }
}
