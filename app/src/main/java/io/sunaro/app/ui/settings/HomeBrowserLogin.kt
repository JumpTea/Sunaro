// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import androidx.core.text.htmlEncode
import io.sunaro.app.R
import io.sunaro.app.core.brain.BrowserSignIn
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.signInHome
import io.sunaro.app.ui.theme.lensSecondary
import kotlinx.coroutines.*

@Composable
internal fun HomeBrowserLogin(
    vm: SunaroViewModel, address: String, done: () -> Unit, advanced: () -> Unit, back: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var problem by remember(address) { mutableIntStateOf(0) }
    var job by remember(address) { mutableStateOf<Job?>(null) }
    Text(stringResource(R.string.ha_login_intro), style = MaterialTheme.typography.bodyMedium, color = lensSecondary())
    if (job != null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(stringResource(R.string.ha_login_wait))
        PillButton(stringResource(R.string.setup_cancel), { job?.cancel() }, haptic = true)
        return
    }
    if (problem != 0) Text(stringResource(problem), color = MaterialTheme.colorScheme.error)
    PillButton(stringResource(R.string.ha_login), {
        if (job != null) return@PillButton
        problem = 0
        job = scope.launch {
            try {
                val page = withContext(Dispatchers.IO) {
                    context.resources.openRawResource(R.raw.seek_browser).bufferedReader().use { it.readText() }
                        .replace("__APP__", context.packageName)
                        .replace("__NOTE__", context.getString(R.string.ha_login_return).htmlEncode())
                        .replace("__BUTTON__", context.getString(R.string.seek_browser_title).htmlEncode())
                }
                val saved = vm.signInHome(address, page) { url ->
                    withContext(Dispatchers.Main) {
                        ensureActive()
                        context.startActivity(Intent(Intent.ACTION_VIEW, url.toString().toUri())
                            .addCategory(Intent.CATEGORY_BROWSABLE))
                    }
                }
                if (saved) done() else problem = R.string.ha_save_failed
            } catch (_: ActivityNotFoundException) {
                problem = R.string.seek_browser_missing
            } catch (_: TimeoutCancellationException) {
                problem = R.string.ha_login_timeout
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: BrowserSignIn.Denied) {
                problem = R.string.ha_login_declined
            } catch (_: Exception) {
                problem = R.string.ha_login_failed
            } finally {
                job = null
            }
        }
    }, Modifier.fillMaxWidth(), emphasized = true, haptic = true)
    PillButton(stringResource(R.string.ha_login_token), advanced, haptic = true)
    PillButton(stringResource(R.string.setup_back), back, haptic = true)
}
