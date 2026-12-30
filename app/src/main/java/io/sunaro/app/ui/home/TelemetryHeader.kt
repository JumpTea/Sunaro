// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.sunaro.app.ui.shell.ChatHeader
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.ui.components.ChromeIconButton
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.lensSurface

@Composable
fun TelemetryHeader(
    infoCount: Int,
    onOpenDigest: () -> Unit,
    vm: io.sunaro.app.ui.shell.SunaroViewModel,
    modifier: Modifier = Modifier,
    onOpenPlans: (() -> Unit)? = null,
    voiceControls: (@Composable () -> Unit)? = null,
    onOpenDrawer: () -> Unit = {}
) {
    val header = ChatHeader.current()
    val compact = header == ChatHeader.COMPACT
    val pad = modifier.fillMaxWidth().padding(horizontal = header.homeGutter, vertical = SunaroSpace.sm)

    if (!compact && voiceControls == null) {
        Box(pad) {
            Row(Modifier.align(Alignment.CenterStart), horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs),
                verticalAlignment = Alignment.CenterVertically) {
                ChromeIconButton(
                    modifier = Modifier.lensSurface(CircleShape),
                    size = ChatHeader.action,
                    iconSize = 22.dp,
                    container = Color.Transparent,
                    icon = SunaroIcons.Menu,
                    contentDescription = stringResource(R.string.cd_open_drawer),
                    onClick = onOpenDrawer
                )
                if (onOpenPlans != null) PlanButton(onOpenPlans, Modifier.lensSurface(CircleShape))
            }
            Box(Modifier.align(Alignment.Center).padding(horizontal = 108.dp)) {
                HomeModelPill(vm, compact = false)
            }
            ChromeIconButton(
                modifier = Modifier.align(Alignment.CenterEnd).lensSurface(CircleShape),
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
        return
    }

    Row(pad, verticalAlignment = Alignment.CenterVertically) {
        ChromeIconButton(
            modifier = Modifier.lensSurface(CircleShape),
            size = ChatHeader.action,
            iconSize = 22.dp,
            container = Color.Transparent,
            icon = SunaroIcons.Menu,
            contentDescription = stringResource(R.string.cd_open_drawer),
            onClick = onOpenDrawer
        )

        if (onOpenPlans != null) PlanButton(onOpenPlans, Modifier.padding(start = SunaroSpace.xs).lensSurface(CircleShape))
        Box(Modifier.weight(1f).padding(horizontal = if (compact) SunaroSpace.xs else SunaroSpace.sm), contentAlignment = Alignment.Center) {
            HomeModelPill(vm, compact)
        }
        if (voiceControls != null) voiceControls() else {
            ChromeIconButton(
                modifier = Modifier.lensSurface(CircleShape),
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
