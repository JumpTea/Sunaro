// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.panels

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.brain.BrainMode
import io.sunaro.app.core.brain.ReasoningEffort
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.setPrimaryReasoningEffort
import io.sunaro.app.ui.home.titleId
import io.sunaro.app.ui.onboarding.*
import io.sunaro.app.core.brain.ApiChange
import io.sunaro.app.core.brain.VisionTarget
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroSpace
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.material3.AlertDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.rememberActionHaptic

@Composable
fun BrainSettingsSection(vm: SunaroViewModel) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val brainMode by vm.brainMode.collectAsStateWithLifecycle()
    val signedIn by vm.core.deepSeekChat.signedIn.collectAsStateWithLifecycle()
    val visuals = LocalSunaroVisuals.current
    val context = LocalContext.current
    val tap = rememberActionHaptic()
    val scope = rememberCoroutineScope()

    var endpoint by remember(settings.brain.endpoint) { mutableStateOf(settings.brain.endpoint) }
    var model by remember(settings.brain.model) { mutableStateOf(settings.brain.model) }
    var apiKey by remember { mutableStateOf("") }
    var hasKey by remember(brainMode) { mutableStateOf(vm.hasSavedApiKey()) }
    var testing by remember { mutableStateOf(false) }
    var testMessage by remember { mutableStateOf<String?>(null) }
    var testOk by remember { mutableStateOf(false) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var resourcesOpen by rememberSaveable { mutableStateOf(false) }
    var clear by remember { mutableStateOf(false) }

    fun save(test: Boolean) {
        testing = true
        val address = normalizeHttpEndpoint(endpoint)
        testMessage = null
        scope.launch {
            try {
                val saved = vm.saveBrain(address, model, apiKey)
                testOk = saved == ApiChange.OK
                if (testOk) {
                    apiKey = ""
                    hasKey = vm.hasSavedApiKey()
                    if (test) {
                        val result = vm.core.brain.testCloudConnection()
                        testOk = result.ok
                        testMessage = result.message
                    } else testMessage = context.getString(saved.message())
                } else testMessage = context.getString(saved.message())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                testOk = false
                testMessage = context.getString(R.string.seek_storage_error)
            } finally { testing = false }
        }
    }

    if (clear) AlertDialog(
        onDismissRequest = { clear = false },
        title = { Text(stringResource(R.string.action_clear_key)) },
        text = { Text(stringResource(R.string.seek_clear_confirm)) },
        confirmButton = {
            Column(verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                ModelButton(stringResource(R.string.action_clear_key), SunaroIcons.Trash) {
                    clear = false
                    testing = true
                    scope.launch {
                        try {
                            val removed = vm.clearApiKey()
                            hasKey = vm.hasSavedApiKey()
                            apiKey = ""
                            testOk = removed
                            testMessage = if (removed) null else context.getString(R.string.seek_storage_error)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            testOk = false
                            testMessage = context.getString(R.string.seek_storage_error)
                        } finally { testing = false }
                    }
                }
                ModelButton(stringResource(R.string.setup_cancel), SunaroIcons.Close, primary = false) { clear = false }
            }
        }
    )
    Column(verticalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
        Text(stringResource(R.string.ui_brain_settings_section_switching_models_here_keeps_default),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        DeepSeekSignIn(vm)
        HairlineDivider()
        ModelDisclosure(stringResource(R.string.seek_more), SunaroIcons.Settings, advanced, enabled = !testing,
            note = if (brainMode == BrainMode.CLOUD)
                stringResource(if (signedIn) R.string.seek_key_ready_else else R.string.seek_key_ready) else null
        ) {
            advanced = it
            if (!it) apiKey = ""
        }
        if (!advanced) return@Column
        ModelButton(stringResource(R.string.seek_flash), SunaroIcons.Sparkle, primary = false, enabled = !testing) {
            endpoint = VisionTarget.DEEPSEEK
            model = VisionTarget.FLASH
            apiKey = ""
            testMessage = null
        }
        ModelFields(endpoint, { endpoint = it }, model, { model = it }, apiKey, { apiKey = it },
            saved = hasKey, vision = false, enabled = !testing)

        Text(
            text = stringResource(R.string.label_reasoning_effort),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        Row(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            ReasoningEffort.entries.forEach { effort ->
                val selected = settings.brain.reasoningEffort == effort
                val chipShape = RoundedCornerShape(10.dp)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(chipShape)
                        .background(
                            if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                        )
                        .border(
                            width = 0.75.dp,
                            color = if (selected) MaterialTheme.colorScheme.primary else Color.Transparent,
                            shape = chipShape
                        )
                        .selectable(selected, role = Role.RadioButton) {
                            if (!selected) {
                                tap()
                                vm.setPrimaryReasoningEffort(effort)
                            }
                        }
                        .heightIn(min = 48.dp)
                        .padding(vertical = 7.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(effort.titleId),
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                        ),
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }

        Text(stringResource(R.string.seek_test_note), style = MaterialTheme.typography.bodySmall)
        FlowRow(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm),
            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            PillButton(text = stringResource(R.string.action_save_brain), emphasized = true, haptic = true,
                enabled = !testing, onClick = { save(false) })
            PillButton(text = stringResource(if (testing) R.string.action_testing_brain else R.string.action_test_brain),
                enabled = !testing && (hasKey || apiKey.isNotBlank()), haptic = true, onClick = { save(true) })
            if (hasKey) PillButton(text = stringResource(R.string.action_clear_key), enabled = !testing,
                onClick = { clear = true })
        }
        ModelDisclosure(stringResource(R.string.seek_link_tools), SunaroIcons.Link, resourcesOpen) { resourcesOpen = it }
        if (resourcesOpen) DeepSeekLinks(vm)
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

private fun normalizeHttpEndpoint(raw: String): String {
    val trimmed = raw.trim { it.isWhitespace() || it == '\uFEFF' }
    if (trimmed.isEmpty()) return ""
    if (trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
    ) return trimmed
    if (trimmed.startsWith("//")) return "https:$trimmed"
    if (Regex("^[A-Za-z][A-Za-z0-9+.-]*:").containsMatchIn(trimmed)) return trimmed
    return "https://$trimmed"
}
