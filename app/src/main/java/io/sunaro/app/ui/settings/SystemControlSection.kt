// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import android.app.NotificationManager
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.ui.panels.HairlineDivider
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.panels.SectionTitle
import io.sunaro.app.ui.panels.ToggleRow
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.currentDndFilter
import io.sunaro.app.ui.shell.getVolumeFraction
import io.sunaro.app.ui.shell.hasDndAccess
import io.sunaro.app.ui.shell.sendMediaVerb
import io.sunaro.app.ui.shell.setDndMode
import io.sunaro.app.ui.shell.setHapticsEnabled
import io.sunaro.app.ui.shell.setVolumeFraction
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import kotlin.math.roundToInt

@Composable
fun SystemControlSection(vm: SunaroViewModel) {
    val context = LocalContext.current
    val visuals = LocalSunaroVisuals.current
    val settings by vm.settings.collectAsStateWithLifecycle()

    var musicVol by remember { mutableFloatStateOf(safeVolumeFraction(vm.getVolumeFraction("music"))) }
    var ringVol by remember { mutableFloatStateOf(safeVolumeFraction(vm.getVolumeFraction("ring"))) }
    var notifVol by remember { mutableFloatStateOf(safeVolumeFraction(vm.getVolumeFraction("notification"))) }
    var alarmVol by remember { mutableFloatStateOf(safeVolumeFraction(vm.getVolumeFraction("alarm"))) }
    var dndAccess by remember { mutableStateOf(vm.hasDndAccess()) }
    var dndFilter by remember { mutableIntStateOf(vm.currentDndFilter()) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                dndAccess = vm.hasDndAccess()
                dndFilter = vm.currentDndFilter()
                musicVol = safeVolumeFraction(vm.getVolumeFraction("music"))
                ringVol = safeVolumeFraction(vm.getVolumeFraction("ring"))
                notifVol = safeVolumeFraction(vm.getVolumeFraction("notification"))
                alarmVol = safeVolumeFraction(vm.getVolumeFraction("alarm"))
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SectionTitle(stringResource(R.string.section_system_controls))

        LabeledSlider(
            label = stringResource(R.string.vol_channel_music),
            valueText = "${(musicVol * 100f).roundToInt()}%",
            value = musicVol,
            valueRange = 0f..1f,
            onValueChange = { musicVol = safeVolumeFraction(it); vm.setVolumeFraction("music", musicVol) }
        )
        LabeledSlider(
            label = stringResource(R.string.vol_channel_ring),
            valueText = "${(ringVol * 100f).roundToInt()}%",
            value = ringVol,
            valueRange = 0f..1f,
            onValueChange = { ringVol = safeVolumeFraction(it); vm.setVolumeFraction("ring", ringVol) }
        )
        LabeledSlider(
            label = stringResource(R.string.vol_channel_notif),
            valueText = "${(notifVol * 100f).roundToInt()}%",
            value = notifVol,
            valueRange = 0f..1f,
            onValueChange = { notifVol = safeVolumeFraction(it); vm.setVolumeFraction("notification", notifVol) }
        )
        LabeledSlider(
            label = stringResource(R.string.vol_channel_alarm),
            valueText = "${(alarmVol * 100f).roundToInt()}%",
            value = alarmVol,
            valueRange = 0f..1f,
            onValueChange = { alarmVol = safeVolumeFraction(it); vm.setVolumeFraction("alarm", alarmVol) }
        )

        HairlineDivider()

        Text(
            text = stringResource(R.string.label_dnd_modes),
            style = MaterialTheme.typography.labelSmall,
            color = visuals.muted
        )
        if (!dndAccess) {
            PillButton(
                text = stringResource(R.string.action_grant_dnd),
                emphasized = true,
                onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                    dndAccess = vm.hasDndAccess()
                },
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                val modes = listOf(
                    Triple("off", NotificationManager.INTERRUPTION_FILTER_ALL, R.string.dnd_off),
                    Triple("priority", NotificationManager.INTERRUPTION_FILTER_PRIORITY, R.string.dnd_priority),
                    Triple("alarms", NotificationManager.INTERRUPTION_FILTER_ALARMS, R.string.dnd_alarms),
                    Triple("none", NotificationManager.INTERRUPTION_FILTER_NONE, R.string.dnd_none)
                )
                modes.forEach { (verb, filterVal, labelRes) ->
                    PillButton(
                        text = stringResource(labelRes),
                        emphasized = dndFilter == filterVal,
                        onClick = {
                            vm.setDndMode(verb) { dndFilter = vm.currentDndFilter() }
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        HairlineDivider()

        Text(
            text = stringResource(R.string.label_media_controls),
            style = MaterialTheme.typography.labelSmall,
            color = visuals.muted
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PillButton(text = stringResource(R.string.media_prev), onClick = { vm.sendMediaVerb("previous") }, modifier = Modifier.weight(1f))
            PillButton(text = stringResource(R.string.media_play_pause), emphasized = true, onClick = { vm.sendMediaVerb("play_pause") }, modifier = Modifier.weight(1.2f))
            PillButton(text = stringResource(R.string.media_next), onClick = { vm.sendMediaVerb("next") }, modifier = Modifier.weight(1f))
        }

        HairlineDivider()

        ToggleRow(
            label = stringResource(R.string.toggle_haptics_enabled),
            subtitle = stringResource(R.string.toggle_haptics_subtitle),
            checked = settings.hapticsEnabled,
            onCheckedChange = vm::setHapticsEnabled
        )
    }
}

private fun safeVolumeFraction(value: Float): Float =
    value.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f
