// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import io.sunaro.app.ui.fx.pressScale
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.ui.theme.*

/** A stable control position lets a user switch views mid-sentence without hunting for the mic. */
@Composable
internal fun LiveDock(
    camera: Boolean, muted: Boolean, paused: Boolean,
    onCamera: () -> Unit, onMic: () -> Unit, onPause: () -> Unit, onEnd: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = MaterialTheme.colorScheme
    val materials = LocalSunaroVisuals.current.materials
    val accent = palette.primary
    val tap = rememberActionHaptic()
    val base = if (camera) palette.surface.copy(alpha = .94f) else materials.glass
    Surface(
        modifier = modifier.widthIn(max = 332.dp).fillMaxWidth().border(.5.dp, materials.hairline, CircleShape),
        color = base, shape = CircleShape
    ) {
        Row(
            Modifier.padding(9.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            DockAction(
                if (camera) R.string.live_camera_close else R.string.live_camera,
                if (camera) accent else materials.chrome, onCamera
            ) {
                SunaroIcon(
                    SunaroIcons.Camera, null, size = 24.dp,
                    tint = if (camera) palette.onPrimary else palette.onSurface
                )
            }
            DockAction(
                if (muted) R.string.voice_unmute else R.string.voice_mute,
                if (muted) materials.ink else materials.chrome, onMic
            ) {
                MicGlyph(
                    if (muted) materials.onInk else palette.onSurface, muted, Modifier.size(25.dp)
                )
            }
            DockAction(
                if (paused) R.string.voice_resume else R.string.voice_pause,
                if (paused) materials.ink else materials.chrome, onPause
            ) {
                PauseGlyph(if (paused) materials.onInk else palette.onSurface, paused, Modifier.size(22.dp))
            }
            DockAction(R.string.voice_end, palette.error, {
                onEnd()
                if (paused || muted) tap()
            }) {
                SunaroIcon(SunaroIcons.Close, null, size = 25.dp, tint = palette.onError)
            }
        }
    }
}

@Composable
private fun DockAction(label: Int, color: Color, onClick: () -> Unit, content: @Composable () -> Unit) {
    val name = stringResource(label)
    val fill by animateColorAsState(color, SunaroMotion.fast(), label = "liveControl")
    val interaction = remember { MutableInteractionSource() }
    IconButton(
        onClick = onClick, interactionSource = interaction,
        modifier = Modifier.size(54.dp).pressScale(interaction, pressedScale = .91f)
            .background(fill, CircleShape).semantics { contentDescription = name; role = Role.Button }
    ) { content() }
}
