// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.ui.home.PersonalPortrait
import io.sunaro.app.ui.onboarding.ModelButton
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.selectPersona
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PersonaCards(vm: SunaroViewModel, current: HomePersona) {
    val context = LocalContext.current
    val tap = rememberActionHaptic()
    val v = LocalSunaroVisuals.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var target by rememberSaveable { mutableStateOf<HomePersona?>(null) }
    fun save(who: HomePersona, source: Uri?) {
        busy = true
        failed = false
        scope.launch {
            try {
                failed = !vm.portraits.choose(who, context.contentResolver, source)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                busy = false
            }
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val who = target
        target = null
        if (uri != null && who != null) save(who, uri)
    }
    val labels = listOf(R.string.persona_solano, R.string.persona_native, R.string.persona_whale)
    val large = LocalDensity.current.fontScale > 1.35f
    FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm),
        verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm), maxItemsInEachRow = if (large) 1 else 3) {
        for (who in HomePersona.entries) {
            val chosen = who == current
            val label = stringResource(labels[who.ordinal])
            val button = Modifier.weight(1f).clip(SunaroRadius.Lg)
                .background(if (chosen) MaterialTheme.colorScheme.primaryContainer else v.materials.chrome)
                .selectable(chosen, enabled = !busy, role = Role.RadioButton) {
                    if (!chosen) {
                        tap()
                        failed = false
                        vm.selectPersona(who)
                    }
                }.padding(SunaroSpace.sm)
            if (large) {
                Row(button, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
                    PersonalPortrait(who, Modifier.size(42.dp))
                    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    if (chosen) SunaroIcon(SunaroIcons.Check, null)
                }
            } else {
                Column(button, horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        PersonalPortrait(who, Modifier.size(48.dp))
                        if (chosen) SunaroIcon(SunaroIcons.Check, null, Modifier.align(Alignment.TopEnd),
                            tint = lensAccent(), size = 15.dp)
                    }
                    Text(label, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
        ModelButton(stringResource(R.string.portrait_select), SunaroIcons.Photo, primary = false, enabled = !busy) {
            target = current
            runCatching {
                picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }.onFailure { target = null; failed = true }
        }
        if (current in v.portraits) {
            ModelButton(stringResource(R.string.portrait_reset), SunaroIcons.Undo, primary = false, enabled = !busy) {
                save(current, null)
            }
        }
    }
    Text(stringResource(when {
        busy -> R.string.portrait_loading
        failed -> R.string.portrait_failed
        else -> R.string.portrait_local
    }), style = MaterialTheme.typography.bodySmall, color = if (failed) MaterialTheme.colorScheme.error else lensSecondary())
}
