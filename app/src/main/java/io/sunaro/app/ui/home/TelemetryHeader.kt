// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.graphicsLayer
import io.sunaro.app.ui.theme.SunaroIcon
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.height
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.brain.Mood
import io.sunaro.app.ui.components.ChromeIconButton
import io.sunaro.app.ui.fx.pressScale
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroMotion
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.lensSecondary
import io.sunaro.app.ui.theme.lensSurface

@Composable
fun TelemetryHeader(
    reading: Boolean,
    suggestSwitch: Boolean,
    mood: Mood,
    infoCount: Int,
    mail: @Composable () -> Unit,
    onOpenDigest: () -> Unit,
    onOpenSpirits: () -> Unit,
    chatting: Boolean,
    busy: Boolean,
    modifier: Modifier = Modifier,
    onOpenDrawer: () -> Unit = {}
) {
    val visuals = LocalSunaroVisuals.current
    val moodTint by animateColorAsState(
        targetValue = visuals.moodColor(mood),
        animationSpec = SunaroMotion.slow(),
        label = "header_mood"
    )
    val switchLabel = stringResource(R.string.switch_spirit, visuals.formName)
    val brandInteraction = remember { MutableInteractionSource() }
    val largeType = LocalDensity.current.fontScale >= 1.25f
    val gutter = if (largeType) SunaroSpace.sm else SunaroSpace.gutter

    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = gutter, vertical = SunaroSpace.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ChromeIconButton(
            modifier = Modifier.lensSurface(CircleShape),
            size = 48.dp,
            iconSize = 22.dp,
            container = Color.Transparent,
            icon = SunaroIcons.Menu,
            contentDescription = stringResource(R.string.cd_open_drawer),
            onClick = onOpenDrawer
        )

        val nudge = remember { Animatable(0f) }
        LaunchedEffect(suggestSwitch, visuals.microFx.breathingGlow) {
            nudge.snapTo(0f)
            if (suggestSwitch && visuals.microFx.breathingGlow) {
                kotlinx.coroutines.delay(1350)
                nudge.animateTo(4f)
                nudge.animateTo(0f, spring(dampingRatio = 0.38f, stiffness = 240f))
            }
        }
        val hover = !visuals.nativeMode && chatting && visuals.spiritMotion == io.sunaro.app.appearance.SpiritMotion.HOVER
        Box(Modifier.weight(1f).padding(horizontal = SunaroSpace.sm), contentAlignment = Alignment.Center) {
            Row(
                Modifier
                    .pressScale(brandInteraction, pressedScale = 0.94f)
                    .lensSurface(SunaroRadius.Pill)
                    .clickable(interactionSource = brandInteraction, indication = null,
                        role = androidx.compose.ui.semantics.Role.Button,
                        onClickLabel = switchLabel, onClick = onOpenSpirits)
                    .semantics { contentDescription = "${visuals.formName} · ${mood.label}" }
                    .padding(horizontal = if (largeType) 8.dp else 14.dp)
                    .height(48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (largeType) SunaroSpace.xs else 6.dp)
            ) {
                if (visuals.personalized) {
                    PersonalPortrait(visuals.persona, Modifier.size(32.dp))
                    if (!largeType) {
                        Text(visuals.companionName, style = MaterialTheme.typography.titleSmall, maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f, false))
                    }
                } else if (hover && visuals.ring != null) {
                    SunaroHalo(Modifier.size(48.dp), visuals.ring)
                } else if (hover) {
                    ParticleSpirit(Modifier.size(76.dp, 48.dp), visuals.spirit, mood,
                        active = busy && !reading, miniature = true, roaming = !reading)
                } else {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(moodTint))
                    Text(visuals.companionName,
                        style = if (largeType) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false))
                }
                SunaroIcon(SunaroIcons.ChevronDown, null, tint = lensSecondary(), size = 16.dp,
                    modifier = Modifier.graphicsLayer { translationY = nudge.value.dp.toPx() })
            }
        }
        Row(
            Modifier.lensSurface(SunaroRadius.Pill).padding(horizontal = SunaroSpace.xxs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            mail()
            ChromeIconButton(
                size = 48.dp,
                iconSize = 22.dp,
                container = Color.Transparent,
                icon = SunaroIcons.Bell,
                contentDescription = if (infoCount > 0) stringResource(R.string.home_pending, infoCount)
                    else stringResource(R.string.cd_open_digest),
                onClick = onOpenDigest,
                badge = infoCount > 0
            )
        }
    }
}
