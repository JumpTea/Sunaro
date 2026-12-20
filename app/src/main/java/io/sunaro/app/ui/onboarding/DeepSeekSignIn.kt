// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.onboarding

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.core.text.htmlEncode
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.sunaro.app.R
import io.sunaro.app.core.brain.ConnectionFailure
import io.sunaro.app.core.brain.LoginState
import io.sunaro.app.core.brain.wallets
import io.sunaro.app.ui.panels.ToggleRow
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroSpace
import kotlinx.coroutines.*

@Composable
internal fun DeepSeekSignIn(vm: SunaroViewModel, compact: Boolean = false) {
    val session = vm.core.deepSeekChat.session
    val signedIn by session.signedIn.collectAsStateWithLifecycle()
    val state by session.state.collectAsStateWithLifecycle()
    val context = LocalContext.current.applicationContext
    val focus = LocalFocusManager.current
    var confirm by remember(signedIn) { mutableStateOf(false) }
    var extra by rememberSaveable(signedIn) { mutableStateOf(false) }
    var pending by rememberSaveable { mutableStateOf(false) }
    val interrupted = pending && !signedIn && state == LoginState.IDLE
    BackHandler(enabled = state.cancellable) { pending = false; session.cancel() }
    LaunchedEffect(state, signedIn) {
        if (signedIn || (!state.working && state != LoginState.IDLE)) pending = false
    }

    fun open() {
        focus.clearFocus()
        // The static return page never receives credentials, state or the authorization code.
        val page = context.resources.openRawResource(R.raw.seek_browser).bufferedReader().use { it.readText() }
            .replace("__APP__", context.packageName)
            .replace("__NOTE__", context.getString(R.string.seek_browser_note).htmlEncode())
            .replace("__BUTTON__", context.getString(R.string.seek_browser_title).htmlEncode())
        pending = session.connect(vm.viewModelScope, page) { url ->
            withContext(Dispatchers.Main) {
                ensureActive()
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, url.toString().toUri())
                        .addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } catch (_: ActivityNotFoundException) { throw ConnectionFailure(LoginState.NO_BROWSER) }
                catch (_: SecurityException) { throw ConnectionFailure(LoginState.NO_BROWSER) }
            }
        }
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        when {
            signedIn -> {
                ModelHeading(stringResource(R.string.seek_connected), SunaroIcons.Check,
                    stringResource(R.string.ds_account_active))
                if (!compact && !state.working) {
                    AccountWallet(vm)
                    ModelDisclosure(stringResource(R.string.seek_extra), SunaroIcons.Waveform, extra) { extra = it }
                    if (extra) {
                        AccountVoiceOption(vm)
                        AccountDreamOption(vm)
                    }
                    ModelButton(stringResource(R.string.ds_account_leave), SunaroIcons.Back, primary = false) {
                        confirm = true
                    }
                }
            }
            state.working -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                if (state.cancellable) {
                    ModelButton(stringResource(R.string.ds_account_cancel), SunaroIcons.Close, primary = false) {
                        pending = false
                        session.cancel()
                    }
                }
            }
            state == LoginState.REMOVAL_FAILED -> {
                ModelButton(stringResource(R.string.seek_retry_remove), SunaroIcons.Trash) {
                    session.disconnect(vm.core.scope)
                }
            }
            else -> {
                if (!compact) {
                    ModelHeading(stringResource(R.string.seek_title), SunaroIcons.Sparkle, stringResource(R.string.seek_no_key))
                    Text(stringResource(R.string.seek_sign_in_note), style = MaterialTheme.typography.bodyMedium)
                    Text(stringResource(R.string.seek_disclosure), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                ModelButton(stringResource(if (compact) R.string.seek_compact else R.string.seek_sign_in),
                    SunaroIcons.Link, primary = !compact) {
                    if (compact) confirm = true else open()
                }
                if (!compact) {
                    ModelDisclosure(stringResource(R.string.seek_login_details), SunaroIcons.Help, extra) { extra = it }
                    if (extra) Text(stringResource(R.string.seek_details), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        val message = if (interrupted) R.string.seek_interrupted else state.message()
        if (message != 0) Text(stringResource(message), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            color = if (state.working || state == LoginState.SIGNED_OUT) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(stringResource(if (signedIn) R.string.ds_account_leave else R.string.seek_sign_in)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                if (signedIn) Text(stringResource(R.string.ds_account_exit_note))
                else {
                    Text(stringResource(R.string.seek_sign_in_note))
                    Text(stringResource(R.string.seek_disclosure), style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.seek_details), style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Column(verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                ModelButton(stringResource(if (signedIn) R.string.ds_account_leave else R.string.ds_account_open),
                    if (signedIn) SunaroIcons.Back else SunaroIcons.Link) {
                    confirm = false
                    if (signedIn) {
                        if (vm.settings.value.voice.accountVoice) vm.core.voiceLive.stopSession()
                        session.disconnect(vm.core.scope)
                    } else open()
                }
                ModelButton(stringResource(R.string.setup_cancel), SunaroIcons.Close, primary = false) { confirm = false }
            }
        }
    )
}

private fun LoginState.message() = when (this) {
    LoginState.IDLE -> 0
    LoginState.CONNECTING -> R.string.seek_start
    LoginState.IN_BROWSER -> R.string.ds_account_wait
    LoginState.VERIFYING -> R.string.seek_verify
    LoginState.SAVING -> R.string.seek_saving
    LoginState.SIGNING_OUT -> R.string.seek_signing_out
    LoginState.SIGNED_OUT -> R.string.ds_account_removed
    LoginState.NO_BROWSER -> R.string.seek_browser_missing
    LoginState.DENIED -> R.string.seek_platform_denied
    LoginState.TIMED_OUT -> R.string.ds_account_timeout
    LoginState.NETWORK_ERROR -> R.string.seek_offline
    LoginState.BUSY -> R.string.seek_busy
    LoginState.PLATFORM_ERROR -> R.string.ds_account_error
    LoginState.MODEL_UNAVAILABLE -> R.string.ds_account_model_missing
    LoginState.STORAGE_ERROR -> R.string.ds_account_storage
    LoginState.REMOVAL_FAILED -> R.string.seek_clear_failed
    LoginState.REMOTE_UNCONFIRMED -> R.string.ds_account_revoke_failed
    LoginState.EXPIRED -> R.string.seek_expired
}

@Composable
internal fun AccountVoiceOption(vm: SunaroViewModel) {
    val account = vm.core.deepSeekChat
    val signedIn by account.signedIn.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    if (!signedIn && !settings.voice.accountVoice) return
    ToggleRow(stringResource(R.string.ds_voice), settings.voice.routed(signedIn).accountVoice, { enabled ->
        if (enabled && !account.isReady()) return@ToggleRow
        vm.core.voiceLive.stopSession()
        vm.core.settings.update { it.copy(voice = it.voice.copy(accountVoice = enabled, preferAccount = enabled)) }
    }, subtitle = stringResource(R.string.ds_voice_note))
}

@Composable
internal fun AccountDreamOption(vm: SunaroViewModel) {
    val account = vm.core.deepSeekChat
    val signedIn by account.signedIn.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    if (!signedIn && !settings.access.accountDream) return
    io.sunaro.app.ui.panels.PreferenceGroup(stringResource(R.string.preference_account)) {
        io.sunaro.app.ui.panels.PreferenceToggle(SunaroIcons.Sparkle,
            stringResource(R.string.ds_dream), settings.access.accountDream, { enabled ->
                if (enabled && !account.isReady()) return@PreferenceToggle
                vm.core.settings.update { it.copy(access = it.access.withAccountDream(enabled)) }
            }, subtitle = stringResource(R.string.ds_dream_note))
    }
}

@Composable
private fun AccountWallet(vm: SunaroViewModel) {
    val account = vm.core.deepSeekChat
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var balance by remember { mutableStateOf("") }
    val normal = stringResource(R.string.ds_wallet_regular)
    val bonus = stringResource(R.string.ds_wallet_bonus)
    val failed = stringResource(R.string.ds_wallet_failed)
    val empty = stringResource(R.string.ds_wallet_empty)
    ModelButton(stringResource(if (busy) R.string.ds_wallet_loading else R.string.ds_wallet),
        SunaroIcons.Search, primary = false, enabled = !busy) {
        if (busy) return@ModelButton
        busy = true
        balance = ""
        scope.launch {
            try {
                balance = account.wallets().joinToString("\n") {
                    "${if (it.bonus) bonus else normal} · ${it.currency} ${it.amount}"
                }.ifEmpty { empty }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { balance = failed }
            finally { busy = false }
        }
    }
    if (balance.isNotEmpty()) Text(balance)
}
