// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import io.sunaro.app.R
import io.sunaro.app.core.brain.Mood
import io.sunaro.app.core.brain.RefoloVisits
import io.sunaro.app.ui.fx.pressScale
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.delay
import java.util.Calendar

@Composable
private fun timeGreeting(): String {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val hour by produceState(Calendar.getInstance().get(Calendar.HOUR_OF_DAY), lifecycle) {
        while (lifecycle.isAtLeast(Lifecycle.State.RESUMED)) {
            value = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
            delay(60_000L - System.currentTimeMillis() % 60_000L)
        }
    }
    return stringResource(when (hour) {
        in 5..10 -> R.string.greeting_morning
        in 11..12 -> R.string.greeting_noon
        in 13..17 -> R.string.greeting_afternoon
        in 18..22 -> R.string.greeting_evening
        else -> R.string.greeting_night
    })
}

@Composable
internal fun EmptyGreeting(
    onHome: () -> Unit,
    connected: Boolean,
    infoCount: Int,
    onOpenInfo: () -> Unit,
    agendaCount: Int,
    onAgenda: () -> Unit,
    mood: Mood,
    onOpenSpirits: () -> Unit,
    visits: RefoloVisits,
    idle: Boolean,
    temporary: Boolean,
    keyboard: Boolean
) {
    val visuals = LocalSunaroVisuals.current
    val scroll = rememberScrollState()
    val avatarInteraction = remember { MutableInteractionSource() }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        if (maxHeight < 48.dp) return@BoxWithConstraints
        val font = LocalDensity.current.fontScale
        val layout = GreetingLayout.forSpace(maxWidth.value, maxHeight.value, font)
        val compact = layout != GreetingLayout.EXPANDED
        val paired = GreetingLayout.sideBySide(maxWidth.value, font)
        val halo = GreetingLayout.haloDp(maxHeight.value, keyboard, compact).dp
            .coerceAtMost(if (paired || temporary) maxHeight else 84.dp)
        val showAvatar = layout.avatar || keyboard && maxHeight >= 170.dp
        val viewport = maxWidth
        val actions = !temporary && !keyboard
        val gutter = if (maxWidth < 350.dp) SunaroSpace.lg else SunaroSpace.gutter
        // Center the companion in the space above the shortcuts. Overflow scrolls independently
        // of the composer so long nicknames and large type cannot push it behind the keyboard.
        Column(
            Modifier.fillMaxWidth().verticalScroll(scroll).heightIn(min = maxHeight)
                .padding(horizontal = gutter, vertical = SunaroSpace.sm),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Spacer(Modifier.height(SunaroSpace.xs))
            Column(
                Modifier.widthIn(max = 400.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)
            ) {
                if (showAvatar) {
                    Box(contentAlignment = Alignment.Center) {
                        CompanionAvatar(
                            Modifier.size(halo).pressScale(avatarInteraction, .95f).clickable(
                                interactionSource = avatarInteraction, indication = null, role = Role.Button,
                                onClickLabel = stringResource(R.string.switch_spirit, visuals.formName),
                                onClick = onOpenSpirits
                            ), mood
                        )
                        RefoloFlyby(
                            Modifier.matchParentSize(), visits, viewport,
                            idle && !scroll.isScrollInProgress && scroll.value == 0
                        )
                    }
                }
                if (temporary || layout.fullHint || keyboard) {
                    val title = if (temporary) stringResource(R.string.history_temporary) else timeGreeting()
                    val sub = when {
                        temporary -> stringResource(R.string.history_temporary_help)
                        infoCount > 0 -> stringResource(R.string.life_quiet, infoCount)
                        else -> stringResource(R.string.life_talk)
                    }
                    Text(
                        title, Modifier.semantics { heading() }, fontWeight = FontWeight.Bold,
                        style = if (compact) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.displaySmall,
                        color = MaterialTheme.colorScheme.onBackground, textAlign = TextAlign.Center
                    )
                    if (agendaCount > 0 && actions) {
                        val tap = rememberActionHaptic()
                        Row(
                            Modifier.lensSurface(SunaroRadius.Pill)
                                .clickable(role = Role.Button) { tap(); onAgenda() }
                                .heightIn(min = 48.dp).padding(horizontal = SunaroSpace.lg),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)
                        ) {
                            SunaroIcon(SunaroIcons.Note, null, tint = lensAccent(), size = 18.dp)
                            Text(stringResource(R.string.life_agenda, agendaCount), style = MaterialTheme.typography.labelLarge)
                            SunaroIcon(SunaroIcons.ChevronRight, null, tint = lensSecondary(), size = 16.dp)
                        }
                    } else {
                        Text(
                            sub, textAlign = TextAlign.Center, color = lensSecondary(),
                            style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge
                        )
                    }
                }
            }
            Column(Modifier.widthIn(max = 520.dp).fillMaxWidth()) {
                if (actions) {
                    if (layout.fullHint) Spacer(Modifier.height(SunaroSpace.lg))
                    GreetingActions(paired, compact, connected, infoCount, onHome, onOpenInfo)
                }
            }
        }
    }
}

@Composable
private fun GreetingActions(
    paired: Boolean,
    compact: Boolean,
    connected: Boolean,
    infoCount: Int,
    onHome: () -> Unit,
    onOpenInfo: () -> Unit
) {
    val summary: @Composable (Modifier) -> Unit = { modifier ->
        GreetingAction(
            modifier, SunaroIcons.Note, stringResource(R.string.life_digest),
            if (infoCount > 0) stringResource(R.string.home_pending_detail, infoCount)
            else stringResource(R.string.life_digest_hint), paired, compact, onOpenInfo
        )
    }
    val lights: @Composable (Modifier) -> Unit = { modifier ->
        GreetingAction(
            modifier, SunaroIcons.Home, stringResource(R.string.item_world),
            stringResource(if (connected) R.string.home_devices_compact else R.string.life_home_hint),
            paired, compact, onHome
        )
    }
    if (paired) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
            summary(Modifier.weight(1f).fillMaxHeight())
            lights(Modifier.weight(1f).fillMaxHeight())
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            summary(Modifier.fillMaxWidth())
            lights(Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun GreetingAction(
    modifier: Modifier,
    icon: ImageVector,
    label: String,
    detail: String,
    paired: Boolean,
    compact: Boolean,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val secondary = lensSecondary()
    val button = modifier.pressScale(interaction, .975f).lensSurface(SunaroRadius.Xl)
        .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
        .padding(if (compact) SunaroSpace.md else SunaroSpace.lg)
    val caption: @Composable (Modifier) -> Unit = { base ->
        Column(base, verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
            Text(label, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = secondary)
        }
    }
    if (paired) {
        Column(button, verticalArrangement = Arrangement.spacedBy(if (compact) SunaroSpace.sm else SunaroSpace.md)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                LifeGlyph(icon)
                SunaroIcon(SunaroIcons.ChevronRight, null, tint = secondary, size = SunaroSpace.lg)
            }
            caption(Modifier)
        }
    } else {
        Row(button, verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
            LifeGlyph(icon)
            caption(Modifier.weight(1f))
            SunaroIcon(SunaroIcons.ChevronRight, null, tint = secondary, size = SunaroSpace.lg)
        }
    }
}
