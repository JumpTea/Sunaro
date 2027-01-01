// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import io.sunaro.app.uiString
import io.sunaro.app.R
import androidx.compose.ui.res.stringResource
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.delay

@Composable
internal fun ToolGuide(modifier: Modifier, dismiss: () -> Unit) {
    val visuals = LocalSunaroVisuals.current
    val focus = LocalFocusManager.current
    val cue = remember { Animatable(0f) }
    LaunchedEffect(visuals.microFx.breathingGlow) {
        focus.clearFocus()
        if (visuals.microFx.breathingGlow) {
            delay(650)
            repeat(2) {
                cue.animateTo(7f)
                cue.animateTo(0f, spring(dampingRatio = 0.55f, stiffness = 180f))
            }
        }
    }
    Column(modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Sunaro", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            TextButton(onClick = dismiss) { Text(stringResource(R.string.ui_tool_guide_skip)) }
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 18.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically)) {
            Text(stringResource(R.string.ui_tool_guide_attach_files_chat), style = MaterialTheme.typography.headlineMedium)
            Text(stringResource(R.string.fusion_tool_guide), color = visuals.muted,
                style = MaterialTheme.typography.bodyLarge)
            GuideItem(SunaroIcons.Photo, uiString(R.string.ui_tool_guide_analyze_attachments), uiString(R.string.ui_tool_guide_preview_enter_question_tap_send))
            GuideItem(SunaroIcons.Waveform, stringResource(R.string.fusion_guide), stringResource(R.string.fusion_voice_guide))
            GuideItem(SunaroIcons.Home, uiString(R.string.ui_tool_guide_smart_home), uiString(R.string.ui_tool_guide_connect_devices_nim_apps_confirm))
            GuideItem(SunaroIcons.Sparkle, uiString(R.string.ui_plugin_market_plugin_market), uiString(R.string.ui_tool_guide_try_lighting_template_make_own))
            GuideItem(SunaroIcons.Chat, uiString(R.string.ui_tool_guide_switch_character), stringResource(R.string.fusion_model_guide))
            GuideItem(SunaroIcons.Note, uiString(R.string.ui_tool_guide_notes_gallery), uiString(R.string.ui_tool_guide_capture_ideas_organize_photos))
        }
        Row(Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            SunaroIcon(SunaroIcons.ArrowUp, null,
                Modifier.width(52.dp).graphicsLayer { rotationZ = 180f; translationY = cue.value.dp.toPx() },
                tint = MaterialTheme.colorScheme.primary, size = 26.dp)
            Text(stringResource(R.string.ui_tool_guide_give_try), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
    }
}

@Composable
internal fun VoiceExamples(dismiss: () -> Unit) {
    io.sunaro.app.ui.panels.SunaroSheet(stringResource(R.string.fusion_guide), dismiss) {
        GuideItem(SunaroIcons.Waveform, stringResource(R.string.fusion_voice), stringResource(R.string.fusion_voice_guide))
        GuideItem(SunaroIcons.Home, stringResource(R.string.ui_tool_guide_smart_home), stringResource(R.string.fusion_home_guide))
        GuideItem(SunaroIcons.Mic, stringResource(R.string.fusion_dictation), stringResource(R.string.fusion_dictate_guide))
    }
}

@Composable
private fun GuideItem(icon: ImageVector, title: String, subtitle: String) {
    val visuals = LocalSunaroVisuals.current
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).background(visuals.materials.chrome, SunaroRadius.Md),
            contentAlignment = Alignment.Center) {
            SunaroIcon(icon, null, tint = MaterialTheme.colorScheme.primary, size = 23.dp)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = visuals.muted)
        }
    }
}
