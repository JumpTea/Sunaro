// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.panels

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.saveable.rememberSaveable
import io.sunaro.app.ui.onboarding.ModelDisclosure
import io.sunaro.app.ui.onboarding.ModelButton
import io.sunaro.app.ui.theme.SunaroIcons
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.clearVisionApiKey
import io.sunaro.app.ui.shell.hasSavedVisionApiKey
import io.sunaro.app.ui.shell.saveVisionBrain
import io.sunaro.app.ui.shell.testBrainConnection
import io.sunaro.app.ui.theme.LocalSunaroVisuals

@Composable
fun VisionBrainSettingsSection(vm: SunaroViewModel, standalone: Boolean = false) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val visuals = LocalSunaroVisuals.current
    val context = LocalContext.current

    var endpoint by remember(settings.visionBrain.endpoint) { mutableStateOf(settings.visionBrain.endpoint) }
    var model by remember(settings.visionBrain.model) { mutableStateOf(settings.visionBrain.model) }
    var apiKey by remember { mutableStateOf("") }
    var hasKey by remember { mutableStateOf(vm.hasSavedVisionApiKey()) }
    var testing by remember { mutableStateOf(false) }
    var testMessage by remember { mutableStateOf<String?>(null) }
    var testOk by remember { mutableStateOf(false) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        var open by rememberSaveable { mutableStateOf(false) }
        val account = vm.core.deepSeekChat
        run {
            val connected by account.signedIn.collectAsStateWithLifecycle()
            if (standalone && !connected) io.sunaro.app.ui.onboarding.DeepSeekSignIn(vm)
            if (connected || settings.access.accountVision) {
                ToggleRow(stringResource(R.string.ds_vision), settings.access.accountVision, { enabled ->
                    if (enabled && !account.isReady()) return@ToggleRow
                    vm.core.galleryAgent.stop()
                    val saved = vm.core.settings.update { it.copy(access = it.access.copy(accountVision = enabled)) }
                    if (!saved) vm.showBanner(context.getString(R.string.vision_save_failed))
                }, subtitle = stringResource(if (connected) R.string.ds_vision_note else R.string.ds_vision_offline))
                if (settings.access.accountVision) return@Column
            }
        }
        ModelDisclosure(stringResource(R.string.seek_advanced_vision), SunaroIcons.Photo, open, enabled = !testing) {
            open = it
            if (!it) apiKey = ""
        }
        if (!open) return@Column
        ModelButton(stringResource(R.string.vision_use_flash), SunaroIcons.Sparkle, primary = false, enabled = !testing) {
            endpoint = io.sunaro.app.core.brain.VisionTarget.DEEPSEEK
            model = io.sunaro.app.core.brain.VisionTarget.FLASH
            apiKey = ""
            testMessage = null
        }
        Text(
            text = stringResource(R.string.hint_vision_fallback),
            style = MaterialTheme.typography.labelMedium,
            color = visuals.muted
        )

        ModelFields(
            endpoint, { endpoint = it }, model, { model = it }, apiKey, { apiKey = it },
            saved = hasKey, vision = true, enabled = !testing
        )

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PillButton(
                text = stringResource(R.string.action_save_vision_brain),
                emphasized = true,
                haptic = true,
                onClick = {
                    val normalized = normalizeVisionEndpoint(endpoint)
                    endpoint = normalized
                    if (!vm.saveVisionBrain(normalized, model, apiKey)) {
                        testMessage = context.getString(R.string.vision_save_failed)
                        testOk = false
                        return@PillButton
                    }
                    testMessage = null
                    apiKey = ""
                    hasKey = vm.hasSavedVisionApiKey()
                    vm.showBanner(context.getString(R.string.msg_vision_brain_saved))
                },
                enabled = !testing
            )
            PillButton(
                text = if (testing) stringResource(R.string.action_testing_brain) else stringResource(R.string.action_test_brain),
                enabled = !testing,
                haptic = true,
                onClick = {
                    val normalized = normalizeVisionEndpoint(endpoint)
                    endpoint = normalized
                    if (!vm.saveVisionBrain(normalized, model, apiKey)) {
                        testMessage = context.getString(R.string.vision_save_failed)
                        testOk = false
                        return@PillButton
                    }
                    if (apiKey.isNotBlank()) {
                        apiKey = ""
                        hasKey = vm.hasSavedVisionApiKey()
                    }
                    testing = true
                    testMessage = null
                    vm.testBrainConnection(forVision = true) { res ->
                        testing = false
                        testOk = res.ok
                        testMessage = res.message
                    }
                }
            )
            if (hasKey) {
                PillButton(
                    text = stringResource(R.string.action_clear_key),
                    onClick = {
                        vm.clearVisionApiKey()
                        hasKey = false
                    }
                )
            }
        }
        testMessage?.let { msg ->
            Text(
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                text = msg,
                style = MaterialTheme.typography.labelMedium,
                color = if (testOk) visuals.telemetry else MaterialTheme.colorScheme.error
            )
        }
    }
}

private fun normalizeVisionEndpoint(raw: String): String {
    val trimmed = raw.trim { it.isWhitespace() || it == '\uFEFF' }
    if (trimmed.isEmpty()) return ""
    if (trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
    ) return trimmed
    if (trimmed.startsWith("//")) return "https:$trimmed"
    if (Regex("^[A-Za-z][A-Za-z0-9+.-]*:").containsMatchIn(trimmed)) return trimmed
    return "https://$trimmed"
}
