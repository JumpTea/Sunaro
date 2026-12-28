// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.animation.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.dp
import io.sunaro.app.core.voice.VoiceLiveState
import io.sunaro.app.core.voice.VoicePhase
import io.sunaro.app.core.voice.liveCaption
import io.sunaro.app.ui.theme.*

/** Follow the newest two lines. The scrollable transcript above keeps the full history. */
@Composable
internal fun HomeLiveCaption(state: VoiceLiveState, enabled: Boolean, reduced: Boolean) {
    val caption = state.liveCaption.takeIf { enabled && it.isNotBlank() }
        ?.let { it to (state.phase == VoicePhase.SPEAKING) }
    AnimatedContent(
        targetState = caption, contentKey = { it != null },
        transitionSpec = {
            if (reduced) (EnterTransition.None togetherWith ExitTransition.None).using(null)
            else fadeIn(SunaroMotion.enter()) togetherWith fadeOut(SunaroMotion.exit())
        }, label = "liveCaption"
    ) { line ->
        if (line != null) {
            val (text, assistant) = line
            val m = LocalSunaroVisuals.current.materials
            val style = MaterialTheme.typography.bodyMedium
            val limit = with(LocalDensity.current) { style.lineHeight.toDp() * 2 + 2.dp }
            Box(Modifier.padding(horizontal = 10.dp).padding(bottom = 8.dp)
                .widthIn(max = 540.dp).clip(SunaroRadius.Md)
                .background(horizonPaper().copy(alpha = .91f))
                .border(.5.dp, m.hairline, SunaroRadius.Md).padding(horizontal = 16.dp, vertical = 9.dp)) {
                Text(text, Modifier.heightIn(max = limit)
                    .verticalScroll(rememberScrollState(), enabled = false, reverseScrolling = true),
                    style = style, fontStyle = if (assistant) FontStyle.Normal else FontStyle.Italic,
                    color = m.ink.copy(alpha = if (assistant) .96f else .76f))
            }
        }
    }
}
