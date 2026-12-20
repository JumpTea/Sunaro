// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.sunaro.app.ui.theme.*
import io.sunaro.app.R
import io.sunaro.app.core.brain.ApiChange

internal fun ApiChange.message() = when (this) {
    ApiChange.OK -> R.string.msg_brain_saved
    ApiChange.INVALID -> R.string.seek_safe_endpoint
    ApiChange.KEY_CONFLICT -> R.string.seek_key_conflict
    ApiChange.VISION_CONFLICT -> R.string.seek_vision_conflict
    ApiChange.SAVE_FAILED -> R.string.seek_storage_error
}

@Composable
internal fun ModelDisclosure(
    label: String,
    icon: ImageVector,
    open: Boolean,
    enabled: Boolean = true,
    note: String? = null,
    onChange: (Boolean) -> Unit
) {
    val tap = rememberActionHaptic()
    val visual = LocalSunaroVisuals.current
    val description = stringResource(if (open) R.string.seek_expanded else R.string.seek_collapsed)
    Row(Modifier.fillMaxWidth().clip(SunaroRadius.Md)
        .background(visual.materials.chrome)
        .clickable(enabled = enabled, role = Role.Button) { tap(); onChange(!open) }
        .semantics { stateDescription = description }
        .heightIn(min = 52.dp).padding(horizontal = SunaroSpace.md, vertical = SunaroSpace.sm),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        SunaroIcon(icon, null, tint = visual.materials.ink)
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            note?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        SunaroIcon(if (open) SunaroIcons.ChevronDown else SunaroIcons.ChevronRight, null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun ModelButton(
    label: String,
    icon: ImageVector,
    primary: Boolean = true,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    val tap = rememberActionHaptic()
    val materials = LocalSunaroVisuals.current.materials
    Button(
        onClick = { tap(); onClick() },
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        shape = SunaroRadius.Pill,
        contentPadding = PaddingValues(horizontal = SunaroSpace.md, vertical = SunaroSpace.md),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (primary) materials.ink else materials.chrome,
            contentColor = if (primary) materials.onInk else materials.ink
        )
    ) {
        SunaroIcon(icon, null)
        Spacer(Modifier.width(SunaroSpace.sm))
        Text(label, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center,
            fontWeight = FontWeight.SemiBold)
    }
}

@Composable
internal fun ModelHeading(label: String, icon: ImageVector, subtitle: String? = null) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
        Box(Modifier.size(42.dp).background(
            Brush.linearGradient(listOf(colors.primary.copy(.28f), colors.secondary.copy(.23f))), CircleShape
        ), contentAlignment = Alignment.Center) {
            SunaroIcon(icon, null, size = 24.dp, tint = colors.onSurface)
        }
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
        }
    }
}
