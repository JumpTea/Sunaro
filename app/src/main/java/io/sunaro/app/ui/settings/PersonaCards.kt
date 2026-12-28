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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import io.sunaro.app.core.brain.NativeProfile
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.ui.home.PersonalPortrait
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.shell.selectPersona
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal val profilePillPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PersonaCards(vm: SunaroViewModel, current: HomePersona) {
    val tap = rememberActionHaptic()
    val v = LocalSunaroVisuals.current
    val choices = listOf(HomePersona.DEFAULT to R.string.persona_native, HomePersona.WHALE to R.string.persona_whale)
    val large = LocalDensity.current.fontScale > 1.35f
    FlowRow(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm),
        verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm), maxItemsInEachRow = if (large) 1 else 3) {
        for ((who, labelRes) in choices) {
            val chosen = who == current
            val label = if (who == HomePersona.DEFAULT && v.defaultAi.label != "AI") v.defaultAi.label
                else stringResource(labelRes)
            val button = Modifier.weight(1f).clip(SunaroRadius.Lg)
                .background(if (chosen) MaterialTheme.colorScheme.primaryContainer else v.materials.chrome)
                .selectable(chosen, role = Role.RadioButton) {
                    if (!chosen) {
                        tap()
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
                    Text(label, textAlign = TextAlign.Center, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
internal fun PortraitOptions(vm: SunaroViewModel, current: HomePersona, profile: NativeProfile? = null) {
    val context = LocalContext.current
    val v = LocalSunaroVisuals.current
    val scope = rememberCoroutineScope()
    val settings by vm.settings.collectAsStateWithLifecycle()
    var targetId by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var target by rememberSaveable { mutableStateOf<HomePersona?>(null) }
    fun save(who: HomePersona, id: String, source: Uri?) {
        busy = true
        failed = false
        scope.launch {
            try {
                failed = if (who == HomePersona.CARD || who == HomePersona.NATIVE) {
                    !kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        val photo = source?.let { io.sunaro.app.core.brain.Portraits.cardImage(context.contentResolver, it) }.orEmpty()
                        if (who == HomePersona.CARD) {
                            val card = vm.core.cards.find(id) ?: return@withContext false
                            vm.core.cards.change(card, thumbnail = photo)
                        } else {
                            val book = vm.core.nativeProfiles.book.value ?: return@withContext false
                            vm.core.nativeProfiles.update(book) { it.portrait(id, photo) }
                        }
                    }
                } else !vm.portraits.choose(who, context.contentResolver, source)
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
        if (uri != null && who != null) save(who, targetId, uri)
    }
    val id = profile?.id ?: settings.cardId
    OutlinedButton(onClick = {
        targetId = id
        target = current
        runCatching {
            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }.onFailure { target = null; failed = true }
    }, enabled = !busy, contentPadding = profilePillPadding) { Text(stringResource(R.string.portrait_select)) }
    if (profile?.thumbnail?.isNotEmpty() ?: (current in v.portraits)) {
        OutlinedButton(onClick = { save(current, id, null) }, enabled = !busy, contentPadding = profilePillPadding) {
            Text(stringResource(R.string.portrait_reset))
        }
    }
    if (busy || failed) Text(stringResource(if (failed) R.string.portrait_failed else R.string.portrait_loading),
        style = MaterialTheme.typography.bodySmall, color = if (failed) MaterialTheme.colorScheme.error else lensSecondary())
}
