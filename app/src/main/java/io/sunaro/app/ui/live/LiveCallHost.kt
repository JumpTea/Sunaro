// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.live

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import io.sunaro.app.R
import io.sunaro.app.core.live.*
import io.sunaro.app.ui.letters.LiveCallCardOverlay
import io.sunaro.app.ui.settings.LiveAccountDialog
import io.sunaro.app.ui.shell.SunaroViewModel

/** Mounted once above navigation. Ownership stays with the service when the Activity disappears. */
@Composable internal fun LiveCallHost(vm: SunaroViewModel, atHome: Boolean) {
    val calls = vm.core.liveCalls
    val current by calls.state.collectAsStateWithLifecycle()
    val starting by calls.launch.collectAsStateWithLifecycle()
    val offer by calls.offer.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val pending = starting
    if (pending != null) key(pending) {
        val permission = rememberLauncherForActivityResult(RequestMultiplePermissions()) { result ->
            if (calls.consume(pending)) {
                when {
                    result[Manifest.permission.RECORD_AUDIO] == false ->
                        vm.showBanner(context.getString(R.string.live_call_permission))
                    pending.video && result[Manifest.permission.CAMERA] == false ->
                        vm.showBanner(context.getString(R.string.live_call_camera_permission))
                    else -> calls.request(pending)
                }
            }
        }
        var launched by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(pending) {
            val need = buildList {
                add(Manifest.permission.RECORD_AUDIO)
                if (pending.video) add(Manifest.permission.CAMERA)
            }.filter { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (need.isEmpty()) {
                if (calls.consume(pending)) calls.request(pending)
            } else if (!launched) {
                launched = true
                permission.launch(need.toTypedArray())
            }
        }
    }
    offer?.let { ServiceChoice(vm, it) }
    val call = current ?: return
    // Do not leave microphone captions, the camera preview, or private tool
    // results in the task switcher. Explicit screenshot sharing still works.
    val activity = LocalActivity.current
    if (Build.VERSION.SDK_INT >= 33) {
        DisposableEffect(activity) {
            activity?.setRecentsScreenshotEnabled(false)
            onDispose { activity?.setRecentsScreenshotEnabled(true) }
        }
    }
    key(call.id) {
        if (call.role == CallRole.NIM || call.video) {
            FullCall(vm, call)
        } else if (!atHome) {
            Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.BottomCenter) {
                FilledTonalButton(onClick = { calls.returnToCall() }, modifier = Modifier.padding(12.dp)) {
                    Text(stringResource(R.string.live_call_open))
                }
            }
        }
        call.card?.takeIf { !call.locked }?.let { item ->
            fun dismiss() = calls.change(call.id) { it.copy(card = null) }
            BackHandler { dismiss() }
            Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp, vertical = 68.dp),
                contentAlignment = Alignment.Center) {
                LiveCallCardOverlay(vm, item, vm.core.mailAccounts, calls.cache,
                    onDismiss = ::dismiss, onTrigger = { dismiss(); calls.typed(it) },
                    onEditInText = { text ->
                        dismiss()
                        calls.change(call.id) { it.copy(editSuggestion = text) }
                    },
                    onSpokenFeedback = { calls.change(call.id) { s -> s.copy(hint = it) } })
            }
        }
    }
    CallPrivacyCover()
}

/** Launchers can show a live surface before swapping it for the stored task
 * snapshot. Keep that surface free of the transcript while the caller is away. */
@Composable private fun CallPrivacyCover() {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val overlay by LiveOverlay.state.collectAsStateWithLifecycle()
    if (lifecycle.isAtLeast(Lifecycle.State.RESUMED) && overlay.visible ||
        LocalActivity.current?.isInMultiWindowMode == true) return
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.live_call_title), style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable private fun ServiceChoice(vm: SunaroViewModel, offer: CallOffer) = key(offer) {
    val calls = vm.core.liveCalls
    var configuring by remember { mutableStateOf(false) }
    if (configuring) {
        LiveAccountDialog(vm) { enabled ->
            configuring = false
            if (enabled) {
                calls.dismissOffer()
                calls.enqueue(offer.request)
            }
        }
    } else {
        val problem = when (offer.problem) {
            CallProblem.SERVICE -> R.string.live_service_missing
            CallProblem.AUTH -> R.string.live_service_error_auth
            CallProblem.AUDIO -> R.string.live_service_error_mic
            CallProblem.NETWORK -> R.string.live_service_error_net
            CallProblem.CAMERA -> R.string.live_call_camera_permission
            CallProblem.FOCUS -> R.string.live_call_no_focus
            CallProblem.CAPACITY -> R.string.live_service_error_quota
            CallProblem.PROTOCOL -> R.string.live_service_error_protocol
            CallProblem.VISION -> R.string.live_call_no_vision
        }
        AlertDialog(onDismissRequest = calls::dismissOffer,
            title = { Text(stringResource(R.string.live_call_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(problem))
                    if (offer.retry) {
                        OutlinedButton(onClick = { calls.dismissOffer(); calls.enqueue(offer.request) },
                            modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.live_call_retry)) }
                    }
                    Button(onClick = { configuring = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.live_service_pick))
                    }
                    if (offer.problem != CallProblem.VISION) {
                        HorizontalDivider()
                        TextButton(onClick = { calls.request(offer.request, ordinary = true) },
                            modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(stringResource(R.string.live_standard), style = MaterialTheme.typography.titleSmall)
                                Text(stringResource(R.string.live_standard_desc),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = calls::dismissOffer) { Text(stringResource(R.string.live_account_cancel)) }
            }
        )
    }
}
