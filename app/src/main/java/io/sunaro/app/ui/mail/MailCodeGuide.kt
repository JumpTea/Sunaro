// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.mail

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.core.net.toUri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import io.sunaro.app.R
import io.sunaro.app.core.mail.MailService
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.rememberActionHaptic

internal fun openMailCodePage(service: MailService, launch: (String) -> Unit): Boolean {
    val url = when (service) {
        MailService.QQ -> "https://wx.mail.qq.com/account#/?tab=safety"
        // Public article identifier. The webmail settings URL requires a live session.
        MailService.NETEASE -> "https://help.mail.163.com/faqDetail.do?code=d7a5dc8471cd0c0e8b4b8f4f8e49998b374173cfe9171305fa1ce630d7f67ac2a5feb28b66796d3b"
    }
    return try {
        launch(url)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    } catch (_: Exception) {
        false
    }
}

@Composable
internal fun MailCodeGuide(service: MailService?, enabled: Boolean) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val tap = rememberActionHaptic()
    var choice by remember { mutableStateOf(MailService.QQ) }
    val selected = service ?: choice
    val qq = selected == MailService.QQ
    var failed by remember(selected) { mutableStateOf(false) }
    var openedLogin by remember(selected) { mutableStateOf(false) }

    fun openPage(login: Boolean = false) {
        tap()
        focus.clearFocus()
        failed = !openMailCodePage(selected) { url ->
            context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addCategory(Intent.CATEGORY_BROWSABLE))
        }
        // Both QQ actions target security. Only the browser knows whether a session exists.
        if (login && !failed) openedLogin = true
    }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(SunaroSpace.md), verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
            Text(stringResource(R.string.mail_guide_title), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleSmall)
            if (service == null) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                    MailService.entries.forEach { provider ->
                        FilterChip(selected = selected == provider, onClick = { tap(); choice = provider },
                            label = { Text(stringResource(if (provider == MailService.QQ)
                                R.string.mail_guide_qq else R.string.mail_guide_163)) })
                    }
                }
            }
            if (qq) {
                Text(stringResource(if (openedLogin) R.string.mail_guide_qq_resume else R.string.mail_guide_qq_path),
                    style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { openPage(login = true) }, enabled = enabled,
                    modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.mail_guide_login))
                }
                Button(onClick = { openPage() }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.mail_guide_security))
                }
            } else {
                Text(stringResource(R.string.mail_guide_163_path), style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { openPage() }, enabled = enabled) {
                    Text(stringResource(R.string.mail_guide_steps))
                }
            }
            if (failed) {
                Text(stringResource(R.string.mail_guide_failed),
                    Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            }
            ProvideTextStyle(MaterialTheme.typography.bodySmall) {
                Text(stringResource(if (qq) R.string.mail_guide_qq_code else R.string.mail_guide_163_code))
                Text(stringResource(R.string.mail_guide_return))
                Text(stringResource(R.string.mail_guide_desktop), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
