// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import io.sunaro.app.uiString
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import io.sunaro.app.core.voice.VoiceChannel
import io.sunaro.app.core.voice.VoiceEndpoints
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.voice.VoiceConfig
import io.sunaro.app.core.voice.VoiceVendor
import io.sunaro.app.ui.panels.HairlineDivider
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.panels.SectionTitle
import io.sunaro.app.ui.panels.ToggleRow
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.hasVoiceKey
import io.sunaro.app.ui.shell.saveVoiceSettings
import io.sunaro.app.ui.shell.updateVoiceConfig

@Composable
internal fun VoiceSettingsSection(vm: SunaroViewModel) {
    val context = LocalContext.current
    val settings by vm.settings.collectAsStateWithLifecycle()
    val saved = settings.voice
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var asrVendor by remember(saved.asrVendor) { mutableStateOf(saved.asrVendor) }
    var ttsVendor by remember(saved.ttsVendor) { mutableStateOf(saved.ttsVendor) }
    val voice = saved.copy(asrVendor = asrVendor, ttsVendor = ttsVendor)

    var asrEndpoint by remember(voice.asrEndpoint) { mutableStateOf(voice.asrEndpoint) }
    var asrModel by remember(voice.asrModel) { mutableStateOf(voice.asrModel) }
    var asrKey by remember { mutableStateOf("") }
    var showAsrKey by remember { mutableStateOf(false) }


    var ttsEndpoint by remember(voice.ttsEndpoint) { mutableStateOf(voice.ttsEndpoint) }
    var ttsVoice by remember(voice.ttsVoice) { mutableStateOf(voice.ttsVoice) }
    var ttsModel by remember(voice.ttsModel) { mutableStateOf(voice.ttsModel) }
    var ttsRealtimeModel by remember(voice.ttsRealtimeModel) { mutableStateOf(voice.ttsRealtimeModel) }
    var ttsKey by remember { mutableStateOf("") }
    var showTtsKey by remember { mutableStateOf(false) }
    val draft = voice.copy(asrEndpoint = normalizeEndpoint(asrEndpoint), ttsEndpoint = normalizeEndpoint(ttsEndpoint))
    val asrOfficial = draft.asrVendor == VoiceVendor.OPENAI_COMPAT &&
        VoiceEndpoints.isOfficialOpenAiBase(draft.asrEndpoint.ifBlank { VoiceEndpoints.OPENAI_V1 })
    val ttsOfficial = draft.ttsVendor == VoiceVendor.OPENAI_COMPAT &&
        VoiceEndpoints.isOfficialOpenAiBase(draft.ttsEndpoint.ifBlank { VoiceEndpoints.OPENAI_V1 })
    fun hasKey(channel: VoiceChannel): Boolean = if (saved.boundVoiceKeys) {
        vm.hasVoiceKey(channel, draft)
    } else {
        channel.origin(saved) == channel.origin(draft) && vm.hasVoiceKey(channel, saved)
    }
    val hasAsrKey = hasKey(VoiceChannel.LISTEN)
    val hasTtsKey = hasKey(VoiceChannel.SPEAK)

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionTitle(stringResource(R.string.section_voice_live))
        LiveAccountSettings(vm)
        io.sunaro.app.ui.onboarding.AccountVoiceOption(vm)

        // 1. ASR Vendor & Config
        Text(
            text = stringResource(R.string.label_voice_asr_vendor),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        VendorSegmentRow(
            selected = voice.asrVendor,
            onSelect = { vendor ->
                val defaultUrl = when (vendor) {
                    VoiceVendor.DEEPSEEK -> VoiceConfig.DEFAULT_DEEPSEEK_ASR
                    VoiceVendor.OPENAI_COMPAT -> VoiceEndpoints.OPENAI_V1
                    VoiceVendor.SYSTEM_NATIVE -> voice.asrEndpoint
                }
                asrEndpoint = defaultUrl
                asrModel = if (vendor == VoiceVendor.OPENAI_COMPAT) {
                    VoiceEndpoints.DEFAULT_OPENAI_ASR_MODEL
                } else {
                    "whisper-1"
                }
                asrVendor = vendor
                asrKey = ""
            }
        )
        if (voice.asrVendor != VoiceVendor.SYSTEM_NATIVE) {
            OutlinedTextField(
                value = asrEndpoint,
                onValueChange = {
                    asrEndpoint = it
                    asrKey = ""
                },
                label = { Text(stringResource(R.string.ui_voice_settings_section_asr_endpoint)) },
                supportingText = if (asrEndpoint.isBlank()) {
                    { Text(stringResource(R.string.hint_voice_asr_endpoint)) }
                } else null,
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (voice.asrVendor == VoiceVendor.OPENAI_COMPAT) {
                OutlinedTextField(
                    value = asrModel,
                    onValueChange = { asrModel = it },
                    label = { Text(stringResource(R.string.ui_voice_settings_section_asr_model)) },
                    placeholder = { Text(stringResource(R.string.hint_voice_asr_model)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            OutlinedTextField(
                value = asrKey,
                onValueChange = { asrKey = it },
                label = { Text(stringResource(R.string.ui_voice_settings_section_separate_asr_key)) },
                supportingText = {
                    Text(
                        if (hasAsrKey) stringResource(R.string.hint_voice_asr_key_saved)
                        else stringResource(R.string.hint_voice_asr_key)
                    )
                },
                visualTransformation = if (showAsrKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    TextButton(onClick = { showAsrKey = !showAsrKey }) {
                        Text(if (showAsrKey) uiString(R.string.ui_voice_settings_section_hide) else uiString(R.string.ui_voice_settings_section_show), style = MaterialTheme.typography.labelSmall)
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        HairlineDivider()

        // 2. TTS Vendor & Config
        Text(
            text = stringResource(R.string.label_voice_tts_vendor),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
        VendorSegmentRow(
            selected = voice.ttsVendor,
            onSelect = { vendor ->
                val defaultUrl = when (vendor) {
                    VoiceVendor.DEEPSEEK -> VoiceConfig.DEFAULT_DEEPSEEK_TTS
                    VoiceVendor.OPENAI_COMPAT -> VoiceEndpoints.OPENAI_V1
                    VoiceVendor.SYSTEM_NATIVE -> voice.ttsEndpoint
                }
                val defaultVoice = when (vendor) {
                    VoiceVendor.DEEPSEEK -> "stella"
                    VoiceVendor.OPENAI_COMPAT -> VoiceEndpoints.DEFAULT_OPENAI_VOICE
                    VoiceVendor.SYSTEM_NATIVE -> voice.ttsVoice
                }
                ttsEndpoint = defaultUrl
                ttsVoice = defaultVoice
                if (vendor == VoiceVendor.OPENAI_COMPAT) {
                    ttsRealtimeModel = VoiceEndpoints.DEFAULT_OPENAI_REALTIME_MODEL
                }
                ttsModel = if (vendor == VoiceVendor.OPENAI_COMPAT) "gpt-4o-mini-tts" else "tts-1"
                ttsVendor = vendor
                ttsKey = ""
            }
        )
        if (voice.ttsVendor != VoiceVendor.SYSTEM_NATIVE) {
            val presetVoices = if (voice.ttsVendor == VoiceVendor.DEEPSEEK) {
                listOf("stella", "tide")
            } else {
                listOf("nova", "alloy", "shimmer")
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(R.string.label_voice_preset_chips),
                    modifier = Modifier.align(Alignment.CenterVertically),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                presetVoices.forEach { presetId ->
                    val chosen = ttsVoice.equals(presetId, ignoreCase = true)
                    val chipShape = RoundedCornerShape(10.dp)
                    Box(
                        modifier = Modifier
                            .heightIn(min = 44.dp)
                            .clip(chipShape)
                            .background(
                                if (chosen) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                                else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                            )
                            .border(
                                width = 0.75.dp,
                                color = if (chosen) MaterialTheme.colorScheme.primary else Color.Transparent,
                                shape = chipShape
                            )
                            .clickable {
                                ttsVoice = presetId
                            }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = presetId,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            OutlinedTextField(
                value = ttsEndpoint,
                onValueChange = {
                    ttsEndpoint = it
                    ttsKey = ""
                },
                label = { Text(stringResource(R.string.ui_voice_settings_section_tts_endpoint)) },
                supportingText = if (ttsEndpoint.isBlank()) {
                    { Text(stringResource(R.string.hint_voice_tts_endpoint)) }
                } else null,
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = ttsVoice,
                onValueChange = { ttsVoice = it },
                label = { Text(stringResource(R.string.ui_voice_settings_section_voice_id)) },
                placeholder = { Text(stringResource(R.string.hint_voice_tts_voice)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            if (voice.ttsVendor == VoiceVendor.OPENAI_COMPAT) {
                if (ttsOfficial) {
                    OutlinedTextField(
                        value = ttsRealtimeModel,
                        onValueChange = { ttsRealtimeModel = it },
                        label = { Text(stringResource(R.string.ui_voice_settings_section_realtime_model)) },
                        placeholder = { Text(VoiceEndpoints.DEFAULT_OPENAI_REALTIME_MODEL) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = uiString(R.string.ui_voice_settings_section_official_openai_speech_synthesis_uses),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    OutlinedTextField(
                        value = ttsModel,
                        onValueChange = { ttsModel = it },
                        label = { Text(stringResource(R.string.ui_voice_settings_section_tts_model)) },
                        placeholder = { Text(stringResource(R.string.hint_voice_tts_model)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            OutlinedTextField(
                value = ttsKey,
                onValueChange = { ttsKey = it },
                label = { Text(stringResource(R.string.ui_voice_settings_section_separate_tts_key)) },
                supportingText = {
                    Text(
                        if (hasTtsKey) stringResource(R.string.hint_voice_tts_key_saved)
                        else stringResource(R.string.hint_voice_tts_key)
                    )
                },
                visualTransformation = if (showTtsKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    TextButton(onClick = { showTtsKey = !showTtsKey }) {
                        Text(if (showTtsKey) uiString(R.string.ui_voice_settings_section_hide) else uiString(R.string.ui_voice_settings_section_show), style = MaterialTheme.typography.labelSmall)
                    }
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        HairlineDivider()

        if (voice.accountVoice || voice.asrVendor != VoiceVendor.SYSTEM_NATIVE) ToggleRow(
            label = stringResource(R.string.voice_quick_reply),
            subtitle = stringResource(R.string.voice_quick_reply_detail),
            checked = voice.quickReply,
            onCheckedChange = { enabled -> vm.updateVoiceConfig { it.copy(quickReply = enabled) } }
        )
        ToggleRow(
            label = stringResource(R.string.setup_smart),
            subtitle = stringResource(R.string.setup_smart_desc),
            checked = voice.smartDuplex,
            onCheckedChange = { v -> vm.updateVoiceConfig { it.copy(smartDuplex = v) } }
        )
        if (!voice.smartDuplex) ToggleRow(
            label = stringResource(R.string.toggle_voice_duplex),
            subtitle = stringResource(R.string.toggle_voice_duplex_sub),
            checked = voice.fullDuplex,
            onCheckedChange = { enabled ->
                vm.updateVoiceConfig { it.copy(fullDuplex = enabled) }
            }
        )
        ToggleRow(
            label = stringResource(R.string.toggle_voice_fallback),
            subtitle = stringResource(R.string.toggle_voice_fallback_sub),
            checked = voice.autoFallbackSystem,
            onCheckedChange = { enabled ->
                vm.updateVoiceConfig { it.copy(autoFallbackSystem = enabled) }
            }
        )

        PillButton(
            text = stringResource(R.string.action_save_voice_settings),
            emphasized = true,
            onClick = {
                if (saving) return@PillButton
                val next = draft.copy(
                    asrModel = asrModel.trim().ifBlank {
                        if (draft.asrVendor == VoiceVendor.OPENAI_COMPAT) {
                            if (asrOfficial) VoiceEndpoints.DEFAULT_OPENAI_ASR_MODEL else "whisper-1"
                        } else {
                            "whisper-1"
                        }
                    },
                    ttsVoice = ttsVoice.trim().ifBlank {
                        when (draft.ttsVendor) {
                            VoiceVendor.DEEPSEEK -> "stella"
                            VoiceVendor.OPENAI_COMPAT ->
                                if (ttsOfficial) VoiceEndpoints.DEFAULT_OPENAI_VOICE else "nova"
                            VoiceVendor.SYSTEM_NATIVE -> voice.ttsVoice
                        }
                    },
                    ttsModel = ttsModel.trim().ifBlank {
                        if (draft.ttsVendor == VoiceVendor.OPENAI_COMPAT && ttsOfficial) {
                            "gpt-4o-mini-tts"
                        } else {
                            "tts-1"
                        }
                    },
                    ttsRealtimeModel = ttsRealtimeModel.trim().ifBlank {
                        VoiceEndpoints.DEFAULT_OPENAI_REALTIME_MODEL
                    }
                )
                if (!VoiceChannel.LISTEN.valid(next, asrKey) || !VoiceChannel.SPEAK.valid(next, ttsKey)) {
                    vm.showBanner(context.getString(R.string.voice_connection_invalid))
                    return@PillButton
                }
                val listen = asrKey
                val speak = ttsKey
                saving = true
                scope.launch {
                    try {
                        val ok = vm.saveVoiceSettings(saved, next, listen, speak)
                        if (ok) {
                            if (asrKey == listen) asrKey = ""
                            if (ttsKey == speak) ttsKey = ""
                        }
                        vm.showBanner(context.getString(if (ok) R.string.msg_voice_settings_saved
                            else R.string.voice_connection_not_saved))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        vm.showBanner(context.getString(R.string.voice_connection_not_saved))
                    } finally {
                        saving = false
                    }
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
    }
}

private fun normalizeEndpoint(raw: String): String {
    val trimmed = raw.trim { it.isWhitespace() || it == '\uFEFF' }
    if (trimmed.isEmpty()) return ""
    if (trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
    ) return trimmed
    if (trimmed.startsWith("//")) return "https:$trimmed"
    if (Regex("^[A-Za-z][A-Za-z0-9+.-]*:").containsMatchIn(trimmed)) return trimmed
    return "https://$trimmed"
}

@Composable
private fun VendorSegmentRow(
    selected: VoiceVendor,
    onSelect: (VoiceVendor) -> Unit
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.50f))
            .padding(3.dp)
    ) {
        val stack = maxWidth < 282.dp * LocalDensity.current.fontScale
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            maxItemsInEachRow = if (stack) 1 else 3,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            SegmentTabButton(
                label = stringResource(R.string.voice_vendor_deepseek),
                selected = selected == VoiceVendor.DEEPSEEK,
                onClick = { onSelect(VoiceVendor.DEEPSEEK) },
                modifier = Modifier.weight(1f)
            )
            SegmentTabButton(
                label = stringResource(R.string.voice_vendor_openai),
                selected = selected == VoiceVendor.OPENAI_COMPAT,
                onClick = { onSelect(VoiceVendor.OPENAI_COMPAT) },
                modifier = Modifier.weight(1f)
            )
            SegmentTabButton(
                label = stringResource(R.string.voice_vendor_system),
                selected = selected == VoiceVendor.SYSTEM_NATIVE,
                onClick = { onSelect(VoiceVendor.SYSTEM_NATIVE) },
                modifier = Modifier.weight(1f)
            )
        }
    }
}
