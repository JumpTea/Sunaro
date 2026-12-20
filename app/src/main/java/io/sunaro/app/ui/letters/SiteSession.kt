// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.letters

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.letters.*
import io.sunaro.app.ui.panels.SunaroSheet
import io.sunaro.app.ui.shell.SunaroViewModel
import kotlinx.coroutines.*
import android.annotation.SuppressLint
import android.webkit.*
import androidx.core.net.toUri
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** No native bridge, password access, arbitrary script input or programmatic submit. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun SiteSession(vm: SunaroViewModel, draft: String, close: () -> Unit) {
    val box by vm.core.letters.state.collectAsStateWithLifecycle()
    val granted = box.permits(NimTool.BROWSER)
    var single by remember { mutableStateOf(false) }
    var input by remember { mutableStateOf("") }
    var generation by remember { mutableIntStateOf(0) }
    var site by remember { mutableStateOf<ArticleAddress?>(null) }
    var web by remember { mutableStateOf<WebView?>(null) }
    var status by remember { mutableIntStateOf(0) }
    var ready by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    SunaroSheet(stringResource(R.string.nt_browser), close) {
        if (box.paused) { Text(stringResource(R.string.task_pause_hint)); return@SunaroSheet }
        val current = site
        if (current == null) {
            DraftField(input, stringResource(R.string.article_address), 640) { input = it }
            Text(stringResource(R.string.nt_site_info))
            val address = ArticleAddress.parse(input.trim())
            Button({
                val now = vm.core.letters.state.value
                if (now.paused || granted && !now.permits(NimTool.BROWSER)) return@Button
                single = !granted
                site = address
            }, enabled = address != null && !box.paused) {
                Text(stringResource(if (granted) R.string.nt_visit else R.string.nt_visit_once))
            }
        } else {
            fun authorized(): Boolean {
                val state = vm.core.letters.state.value
                return !state.paused && (single || state.permits(NimTool.BROWSER)) && site == current
            }
            if (!authorized()) {
                LaunchedEffect(current) { site = null }
                return@SunaroSheet
            }
            if (!single) {
                val expiry = box.grantEnds[NimTool.BROWSER.name]
                LaunchedEffect(current, expiry) {
                    if (expiry != null) {
                        delay((expiry - System.currentTimeMillis()).coerceAtLeast(0))
                        if (!authorized()) site = null
                    }
                }
            }
            val host = current.url.host
            val origin = "https://$host"
            Text(origin, style = MaterialTheme.typography.titleMedium)
            AndroidView(factory = { context ->
                WebView(context).apply {
                    settings.apply {
                        allowFileAccess = false
                        allowContentAccess = false
                        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        cacheMode = WebSettings.LOAD_NO_CACHE
                        javaScriptEnabled = true
                        javaScriptCanOpenWindowsAutomatically = false
                        setSupportMultipleWindows(true)
                    }
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
                    webViewClient = object : WebViewClient() {
                        private fun allowed(url: android.net.Uri) = url.scheme == "https" &&
                            url.host == host && url.userInfo == null && url.port in listOf(-1, 443)
                        override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest) = !allowed(req.url)
                        override fun shouldInterceptRequest(view: WebView, req: WebResourceRequest): WebResourceResponse? {
                            return if (allowed(req.url)) null else WebResourceResponse("text/plain", "utf-8", null)
                        }
                        override fun onPageStarted(view: WebView, url: String, image: android.graphics.Bitmap?) {
                            generation++
                            ready = false
                            if (!allowed(url.toUri())) { view.stopLoading(); status = R.string.nt_blocked }
                        }
                        override fun onPageFinished(view: WebView, url: String) {
                            ready = view === web && url == view.url && allowed(url.toUri())
                        }
                    }
                    web = this
                    val browser = this
                    CookieManager.getInstance().removeAllCookies {
                        if (web === browser && authorized()) browser.loadUrl(current.url.toString())
                    }
                }
            }, modifier = Modifier.fillMaxWidth().height(360.dp))
            DisposableEffect(lifecycle) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_STOP) site = null
                }
                lifecycle.addObserver(observer)
                onDispose {
                    lifecycle.removeObserver(observer)
                    val browser = web
                    web = null
                    ready = false
                    browser?.stopLoading()
                    browser?.clearHistory()
                    browser?.clearCache(true)
                    browser?.destroy()
                    CookieManager.getInstance().removeAllCookies(null)
                }
            }
            val browser = web
            if (ready && browser != null) key(generation, browser) {
                val token = generation
                SiteActions(browser, origin, draft) {
                    web === browser && ready && generation == token && authorized() &&
                        lifecycle.currentState == Lifecycle.State.RESUMED
                }
            }
        }
        if (status != 0) Text(stringResource(status))
        TextButton(close) { Text(stringResource(R.string.setup_cancel)) }
    }
}
