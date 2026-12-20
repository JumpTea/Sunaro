// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.panels

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.ui.theme.*

/** One accessible switch per row. Descriptions can wrap under the switch on small screens. */
@Composable
internal fun PreferenceGroup(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val visual = LocalSunaroVisuals.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
        Text(title, Modifier.padding(start = SunaroSpace.xs).semantics { heading() },
            style = MaterialTheme.typography.labelLarge, color = visual.telemetry)
        Surface(
            modifier = Modifier.fillMaxWidth(), shape = SunaroRadius.Lg,
            color = if (visual.isDark) visual.materials.card else colors.surface,
            border = BorderStroke(.5.dp, visual.materials.hairline)
        ) {
            Column(Modifier.fillMaxWidth().padding(vertical = SunaroSpace.xs), content = content)
        }
    }
}

@Composable
internal fun PreferenceToggle(
    icon: ImageVector,
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    subtitle: String? = null
) {
    val tap = rememberActionHaptic()
    PreferenceRow(icon, label, subtitle, checked, Modifier.toggleable(checked, role = Role.Switch) {
        tap()
        onCheckedChange(it)
    })
}

@Composable
internal fun PreferenceDetail(icon: ImageVector, label: String, subtitle: String) {
    PreferenceRow(icon, label, subtitle, null, Modifier)
}

@Composable
internal fun preferenceAccent(): Color {
    val colors = MaterialTheme.colorScheme
    return if (LocalSunaroVisuals.current.isDark) colors.primary
    else lerp(colors.primary, colors.onSurface, .30f)
}

@Composable
private fun PreferenceRow(
    icon: ImageVector,
    label: String,
    subtitle: String?,
    checked: Boolean?,
    modifier: Modifier
) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(modifier.fillMaxWidth().heightIn(min = 52.dp)
        .padding(horizontal = SunaroSpace.md, vertical = SunaroSpace.sm)) {
        val stacked = subtitle != null && (maxWidth < 266.dp || LocalDensity.current.fontScale > 1.12f)
        Column(Modifier.fillMaxWidth().align(Alignment.CenterStart)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                SunaroIcon(icon, null, if (stacked || subtitle == null) Modifier else Modifier.align(Alignment.Top),
                    tint = preferenceAccent(), size = SunaroSpace.xl)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
                    Text(label, style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
                    if (!stacked && !subtitle.isNullOrBlank()) PreferenceText(subtitle)
                }
                if (checked != null) PreferenceIndicator(checked)
            }
            if (stacked && !subtitle.isNullOrBlank()) {
                Box(Modifier.padding(start = SunaroSpace.xl + SunaroSpace.sm, top = SunaroSpace.xs)) {
                    PreferenceText(subtitle)
                }
            }
        }
    }
}

@Composable
private fun PreferenceText(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = .73f))
}

@Composable
private fun PreferenceIndicator(checked: Boolean) {
    val colors = MaterialTheme.colorScheme
    val track by animateColorAsState(if (checked) colorResource(R.color.preference_on)
        else colors.surfaceVariant, label = "preference track")
    val offset by animateDpAsState(if (checked) 20.dp else 0.dp, label = "preference thumb")
    Box(Modifier.size(width = 48.dp, height = 28.dp).background(track, CircleShape).padding(3.dp)) {
        Box(Modifier.offset { androidx.compose.ui.unit.IntOffset(offset.roundToPx(), 0) }.size(22.dp).shadow(1.dp, CircleShape)
            .background(Color.White, CircleShape))
    }
}

/** 24 dp, rounded 1.75 dp stroke matching the main icon family. */
internal object PreferenceIcons {
    val Memory = line("mind",
        "M12 5a3 3 0 0 0-6 0 4 4 0 0 0-2 6 4 4 0 0 0 1 7 3.5 3.5 0 0 0 7 0V5Z",
        "M12 5a3 3 0 0 1 6 0 4 4 0 0 1 2 6 4 4 0 0 1-1 7 3.5 3.5 0 0 1-7 0",
        "M6 5l2 2M18 5l-2 2M4 11c2.5-.6 4 .8 4 3M20 11c-2.5-.6-4 .8-4 3")
    val Cloud = line("cloud",
        "M7 18.5a4.5 4.5 0 1 1 0-9 6 6 0 0 1 12 1 4.1 4.1 0 0 1-1 8H7Z")
    val Clock = line("clock", "M21 12a9 9 0 1 1-18 0 9 9 0 1 1 18 0Z", "M12 6.5V12l4 2.5")
    val Moon = line("moon", "M21 14a9.2 9.2 0 1 1-11-11 8.2 8.2 0 0 0 11 11Z")

    private fun line(name: String, vararg paths: String): ImageVector {
        val builder = ImageVector.Builder("sunaro.preference.$name", 24.dp, 24.dp, 24f, 24f)
        paths.forEach {
            builder.addPath(pathData = addPathNodes(it), fill = null, stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.75f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round)
        }
        return builder.build()
    }
}
