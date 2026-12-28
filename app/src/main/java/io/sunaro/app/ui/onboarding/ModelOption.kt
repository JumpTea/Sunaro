// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.onboarding

import io.sunaro.app.uiString
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.letters.LetterAccess
import io.sunaro.app.core.letters.LetterTarget
import io.sunaro.app.ui.shell.SunaroViewModel

@Composable
internal fun ModelOption(vm: SunaroViewModel, access: LetterAccess) {
    val level = access.initiativeLevel ?: return
    val box = vm.core.letters
    val mode by vm.brainMode.collectAsStateWithLifecycle()
    val signedIn by vm.core.deepSeekChat.signedIn.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val target = remember(mode, signedIn, settings.brain) { box.target() }
    if (level == 0 && access.destination.isEmpty()) {
        val colors = MaterialTheme.colorScheme
        Surface(
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            shape = MaterialTheme.shapes.large,
            color = colors.surfaceVariant.copy(alpha = .55f)
        ) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.initiative_model) + uiString(R.string.ui_model_option_off),
                    style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
                Text(
                    if (target == null) uiString(R.string.ui_model_option_connect_model_return_confirm)
                    else uiString(R.string.ui_model_option_nim_won_t_chat_through),
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant
                )
                if (target != null) {
                    var restore by remember(target, access) { mutableStateOf(false) }
                    FilledTonalButton({ restore = true }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text(stringResource(R.string.ui_model_option_resume_model_chat))
                    }
                    if (restore) ModelGrantDialog(vm, access, target, joint = false) { restore = false }
                }
            }
        }
        return
    }
    if (target == null) {
        Text(stringResource(R.string.initiative_pending), style = MaterialTheme.typography.bodySmall)
        return
    }
    val joint = level == 2
    val title = stringResource(if (joint || access.reflects) R.string.initiative_combined else R.string.initiative_model)
    if (access.destination == target.id && (!joint || access.reflects)) {
        Text(stringResource(R.string.initiative_granted, title), style = MaterialTheme.typography.labelMedium)
        Text(stringResource(R.string.initiative_manage), style = MaterialTheme.typography.bodySmall)
        return
    }
    if (level == 0 || access.destination.isNotEmpty() && target.id != access.destination) return
    var review by remember(target, access) { mutableStateOf(false) }
    TextButton({ review = true }) { Text(title) }
    if (review) ModelGrantDialog(vm, access, target, joint) { review = false }
}

@Composable
private fun ModelGrantDialog(
    vm: SunaroViewModel,
    access: LetterAccess,
    target: LetterTarget,
    joint: Boolean,
    dismiss: () -> Unit
) {
    val box = vm.core.letters
    val title = stringResource(if (joint || access.reflects) R.string.initiative_combined else R.string.initiative_model)
    AlertDialog(onDismissRequest = dismiss, title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.mail_target, target.label))
                if (joint) Text(stringResource(R.string.nim_scope))
                Text(stringResource(R.string.initiative_manage))
            }
        }, confirmButton = {
            TextButton({
                dismiss()
                box.change { current ->
                    if (current != access || box.target() != target) current
                    else {
                        val now = System.currentTimeMillis()
                        val granted = if (current.destination == target.id && current.independentChat)
                            current else current.allowModel(target.id, now)
                        if (joint) granted.copy(reflectSince = now) else granted
                    }
                }
            }) { Text(stringResource(R.string.initiative_allow)) }
        }, dismissButton = {
            TextButton(dismiss) { Text(stringResource(R.string.initiative_keep)) }
        })
}
