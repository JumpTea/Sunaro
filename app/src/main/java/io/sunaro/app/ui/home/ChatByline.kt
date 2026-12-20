// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import io.sunaro.app.R
import io.sunaro.app.core.brain.ChatLine
import io.sunaro.app.core.brain.ChatLineKind
import io.sunaro.app.core.brain.ChatRole
import io.sunaro.app.core.brain.HomePersona
import io.sunaro.app.core.brain.Ring
import io.sunaro.app.core.brain.WindSpirit
import io.sunaro.app.core.brain.authorName
import io.sunaro.app.core.brain.isRefoloGuest
import io.sunaro.app.ui.theme.*

private val ChatLine.isReply: Boolean
    get() = role == ChatRole.ASSISTANT && kind == ChatLineKind.TEXT && !isRefoloGuest

/** Use the recorded author. A name or an active persona cannot identify an old, untagged reply. */
internal val ChatLine.portraitOwner: HomePersona?
    get() {
        if (!isReply) return null
        tags["persona"]?.let { id -> return HomePersona.entries.firstOrNull { it.name == id } }
        // Prior Solano replies have a form instead of a persona. A standalone REFOLO is a legacy signature.
        val spirit = tags["spirit"]
        if (spirit == WindSpirit.SOLANO.name) return HomePersona.SOLANO
        if (tags["companion"].isNullOrBlank()) return null
        return when {
            spirit == WindSpirit.REFOLO.name -> HomePersona.SOLANO
            Ring.entries.any { it.name == tags["ring"] } -> HomePersona.SOLANO
            else -> null
        }
    }

internal val ChatLine.isOfflineReply: Boolean
    get() = isReply && tags["offlineReply"] == "true"

@Composable
internal fun ChatByline(line: ChatLine) {
    val visuals = LocalSunaroVisuals.current
    val owner = line.portraitOwner
    val offline = line.isOfflineReply
    if (owner == null && !offline && !visuals.isDark &&
        "spirit" !in line.tags && "ring" !in line.tags && "source" !in line.tags) return

    Row(
        Modifier.fillMaxWidth().padding(bottom = SunaroSpace.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)
    ) {
        // Keep the uncustomized Solano mark static instead of starting a new animation on each row.
        if (owner != null && (owner != HomePersona.SOLANO || owner in visuals.portraits)) {
            PersonalPortrait(owner, Modifier.size(SunaroSpace.xxl))
        } else {
            val colors = MaterialTheme.colorScheme
            Box(
                Modifier.size(SunaroSpace.lg).background(
                    androidx.compose.ui.graphics.Brush.sweepGradient(
                        listOf(colors.primary, colors.secondary, colors.primary)
                    ),
                    CircleShape
                )
            )
        }
        Text(
            text = line.authorName,
            modifier = Modifier.weight(1f, fill = false),
            style = MaterialTheme.typography.bodySmall,
            color = lensSecondary()
        )
        if (offline) {
            Text(
                text = stringResource(R.string.chat_offline_reply),
                modifier = Modifier.background(visuals.materials.chrome, SunaroRadius.Pill)
                    .padding(horizontal = SunaroSpace.sm, vertical = SunaroSpace.xxs),
                style = MaterialTheme.typography.labelSmall,
                color = lensSecondary()
            )
        }
    }
}
