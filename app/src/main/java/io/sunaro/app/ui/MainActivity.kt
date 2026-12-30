// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui

import android.content.Intent
import android.graphics.Color as AndroidColor
import android.nfc.NdefMessage
import android.nfc.NfcAdapter
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.ViewModelProvider
import io.sunaro.app.appearance.AppearanceHost
import io.sunaro.app.R
import io.sunaro.app.SunaroShortcuts
import io.sunaro.app.core.connectors.oauth.OAuthCompletion
import io.sunaro.app.core.desk.DeskLaunchContract
import io.sunaro.app.core.emanator
import io.sunaro.app.ui.shell.SunaroRoot
import io.sunaro.app.ui.letters.IncomingNimShare
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

private const val PENDING_OPENING_HINT = "sunaro.pendingOpeningHint"

class MainActivity : ComponentActivity() {

    private var launchTarget by mutableStateOf<String?>(null)
    private var openingHintPending by mutableStateOf(false)

    private fun Intent.isLauncherEntry() = action == Intent.ACTION_MAIN && hasCategory(Intent.CATEGORY_LAUNCHER) &&
        flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0 &&
        getStringExtra(DeskLaunchContract.EXTRA_OPEN_TARGET).isNullOrBlank()

    private fun recordLauncherEntry() {
        val offer = (application as AppearanceHost).appearance.beginLauncherVisit()
        openingHintPending = offer && android.animation.ValueAnimator.areAnimatorsEnabled()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(PENDING_OPENING_HINT, openingHintPending)
        super.onSaveInstanceState(outState)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applySystemBars(isDark = true)
        val launcherEntry = savedInstanceState == null && intent?.isLauncherEntry() == true
        if (launcherEntry) recordLauncherEntry()
        else openingHintPending = savedInstanceState?.getBoolean(PENDING_OPENING_HINT) == true
        val launcherStart = launcherEntry && android.animation.ValueAnimator.areAnimatorsEnabled()
        if (savedInstanceState == null) handleIncomingIntent(intent)
        else if (intent?.action == Intent.ACTION_SEND || intent?.action == Intent.ACTION_SEND_MULTIPLE) setIntent(Intent())

        val core = applicationContext.emanator()
        lifecycleScope.launch {
            core.comfort.state
                .map { it.dim }
                .distinctUntilChanged()
                .collect { dim ->
                    val attrs = window.attributes
                    attrs.screenBrightness = if (dim > 0.01f) {
                        (0.75f - dim).coerceIn(0.18f, 0.85f)
                    } else {
                        WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    }
                    window.attributes = attrs
                }
        }

        setContent {
            SunaroRoot(
                onSystemBars = ::applySystemBars,
                launchTarget = launchTarget,
                launcherStart = launcherStart,
                openingHintPending = openingHintPending,
                onOpeningHintShown = { openingHintPending = false },
                onLaunchTargetConsumed = { launchTarget = null }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.isLauncherEntry()) recordLauncherEntry() else openingHintPending = false
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == Intent.ACTION_VIEW && intent.data?.scheme == "sunaro" &&
            intent.data?.host == "oauth") {
            val callback = intent.dataString
            setIntent(Intent())
            if (callback != null && intent.data?.query != null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
                completeConnectorLogin(callback)
            }
            return
        }
        if (intent.action == Intent.ACTION_VIEW && intent.data?.scheme == packageName &&
            intent.data?.host == "login") {
            // The application-scoped PKCE listener is the only authority. Ignore all external extras.
            setIntent(Intent())
            return
        }
        if (intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE) {
            // Never treat a share's extras as a desk destination or a device request.
            setIntent(Intent())
            if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
                ViewModelProvider(this)[IncomingNimShare::class.java].receive(intent)
            }
            return
        }
        intent.getStringExtra(DeskLaunchContract.EXTRA_OPEN_TARGET)?.takeIf { it.isNotBlank() }?.let { target ->
            launchTarget = target
            SunaroShortcuts.reportUsed(this, target)
            intent.removeExtra(DeskLaunchContract.EXTRA_OPEN_TARGET)
        }
        val action = intent.action ?: return
        if (action != NfcAdapter.ACTION_NDEF_DISCOVERED &&
            action != NfcAdapter.ACTION_TAG_DISCOVERED &&
            action != NfcAdapter.ACTION_TECH_DISCOVERED
        ) {
            return
        }

        val idBytes = intent.getByteArrayExtra(NfcAdapter.EXTRA_ID)
        val hexId = idBytes?.joinToString("") { "%02X".format(it) }.orEmpty()
        val uriTag = intent.data?.lastPathSegment.orEmpty()
        val ndefText = extractFirstNdefText(intent)
        val resolvedTagId = uriTag.ifBlank { hexId }.ifBlank { ndefText.orEmpty().take(24) }
        if (resolvedTagId.isNotBlank()) {
            applicationContext.emanator().onNfcTagScanned(resolvedTagId, ndefText)
        }
    }

    private fun completeConnectorLogin(callback: String) {
        val app = applicationContext
        val core = app.emanator()
        // No callback, provider response or error details enter activity state or messages.
        core.scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val hub = core.connectorHub
            val success = try {
                hub.completeOAuthCallback(callback) is OAuthCompletion.Connected
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (_: Exception) {
                false
            } finally {
                hub.refresh()
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                android.widget.Toast.makeText(app, if (success) R.string.ui_cap_oauth_ok else R.string.ui_cap_oauth_fail,
                    android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun extractFirstNdefText(intent: Intent): String? {
        val rawMsgs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayExtra(NfcAdapter.EXTRA_NDEF_MESSAGES, NdefMessage::class.java)
        } else {
            intent.getParcelableArrayExtra(NfcAdapter.EXTRA_NDEF_MESSAGES)
                ?.filterIsInstance<NdefMessage>()
                ?.toTypedArray()
        } ?: return null

        val record = rawMsgs.firstOrNull()?.records?.firstOrNull() ?: return null
        return runCatching {
            record.toUri()?.toString() ?: String(record.payload, Charsets.UTF_8).trim()
        }.getOrNull()
    }

    private fun applySystemBars(isDark: Boolean) {
        val style = if (isDark) {
            SystemBarStyle.dark(AndroidColor.TRANSPARENT)
        } else {
            SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        }
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    }
}
