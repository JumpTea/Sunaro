// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import io.sunaro.app.ui.theme.SunaroIcon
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.sunaro.app.ui.shell.ChatHeader
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.ui.components.ChromeIconButton
import io.sunaro.app.ui.fx.pressScale
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.lensSecondary
import io.sunaro.app.ui.theme.lensSurface

@Composable
fun TelemetryHeader(
    infoCount: Int,
    mail: @Composable () -> Unit,
    onOpenDigest: () -> Unit,
    onOpenSpirits: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenPlans: (() -> Unit)? = null,
    voiceControls: (@Composable () -> Unit)? = null,
    onOpenDrawer: () -> Unit = {}
) {
    val visuals = LocalSunaroVisuals.current
    val switchLabel = stringResource(R.string.switch_spirit, visuals.chatLabel)
    val brandInteraction = remember { MutableInteractionSource() }
    val largeType = LocalDensity.current.fontScale >= 1.25f
    val header = ChatHeader.current()
    val compact = header == ChatHeader.COMPACT

    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = header.homeGutter, vertical = SunaroSpace.sm),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ChromeIconButton(
            modifier = Modifier.lensSurface(CircleShape),
            size = ChatHeader.action,
            iconSize = 22.dp,
            container = Color.Transparent,
            icon = SunaroIcons.Menu,
            contentDescription = stringResource(R.string.cd_open_drawer),
            onClick = onOpenDrawer
        )

        if (onOpenPlans != null) PlanButton(onOpenPlans)
        Box(Modifier.weight(1f).padding(horizontal = if (compact) SunaroSpace.xs else SunaroSpace.sm), contentAlignment = Alignment.Center) {
            Row(
                Modifier
                    .pressScale(brandInteraction, pressedScale = 0.94f)
                    .lensSurface(SunaroRadius.Pill)
                    .clickable(interactionSource = brandInteraction, indication = null,
                        role = androidx.compose.ui.semantics.Role.Button,
                        onClickLabel = switchLabel, onClick = onOpenSpirits)
                    .semantics { contentDescription = switchLabel }
                    .padding(horizontal = if (compact) 8.dp else 14.dp)
                    .height(48.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (compact) SunaroSpace.xs else 6.dp)
            ) {
                if (visuals.persona.isolated) PersonalPortrait(visuals.persona, Modifier.size(32.dp))
                if (!largeType || !visuals.persona.isolated) Text(visuals.chatLabel,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, false))
                SunaroIcon(SunaroIcons.ChevronDown, null, tint = lensSecondary(), size = 16.dp)
            }
        }
        if (voiceControls != null) voiceControls() else Row(
            Modifier.lensSurface(SunaroRadius.Pill).padding(horizontal = SunaroSpace.xxs),
            verticalAlignment = Alignment.CenterVertically
        ) {
            mail()
            ChromeIconButton(
                size = ChatHeader.action,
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
