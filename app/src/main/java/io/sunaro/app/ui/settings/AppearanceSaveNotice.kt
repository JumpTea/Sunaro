// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.appearance.AppearanceSaveState
import io.sunaro.app.ui.panels.SettingsGroupCard
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.rememberActionHaptic
import kotlinx.coroutines.launch

@Composable
internal fun AppearanceSaveNotice(vm: SunaroViewModel, modifier: Modifier = Modifier) {
    val state by vm.appearanceSaveState.collectAsStateWithLifecycle()
    if (state != AppearanceSaveState.FAILED && state != AppearanceSaveState.UNREADABLE) return
    val scope = rememberCoroutineScope()
    val tap = rememberActionHaptic()
    var saving by remember { mutableStateOf(false) }
    val readable = state == AppearanceSaveState.FAILED
    SettingsGroupCard(modifier) {
        Text(stringResource(if (readable) R.string.appearance_write_failed else R.string.appearance_read_failed),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
        if (readable) {
            TextButton(enabled = !saving, onClick = {
                if (!saving) {
                    tap()
                    saving = true
                    scope.launch {
                        try {
                            vm.flushAppearance()
                        } finally {
                            saving = false
                        }
                    }
                }
            }) { Text(stringResource(R.string.appearance_retry)) }
        }
    }
}
