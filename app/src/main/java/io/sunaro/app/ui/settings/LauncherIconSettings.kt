// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.ui.panels.SectionTitle
import io.sunaro.app.ui.panels.SettingsGroupCard
import io.sunaro.app.ui.theme.rememberActionHaptic
import kotlinx.coroutines.launch

@Composable
internal fun LauncherIconSettings() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val tap = rememberActionHaptic()
    var current by remember { mutableStateOf<LauncherIcon?>(null) }
    var busy by remember { mutableStateOf(true) }
    LaunchedEffect(context) {
        current = LauncherIcons.update(context)
        busy = false
    }
    SectionTitle(stringResource(R.string.launcher_title))
    SettingsGroupCard(Modifier.selectableGroup()) {
        for (icon in LauncherIcon.entries) {
            val selected = current == icon
            Row(
                Modifier.fillMaxWidth().selectable(selected, enabled = !busy, role = Role.RadioButton) {
                    if (!busy && !selected) {
                        tap()
                        busy = true
                        scope.launch {
                            current = LauncherIcons.update(context, icon)
                            busy = false
                        }
                    }
                },
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val preview = remember(context, icon) { context.getDrawable(icon.image) }
                Canvas(Modifier.size(48.dp)) {
                    preview?.setBounds(0, 0, size.width.toInt(), size.height.toInt())
                    preview?.draw(drawContext.canvas.nativeCanvas)
                }
                Text(stringResource(icon.label),
                    Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                RadioButton(selected, onClick = null, enabled = !busy)
            }
        }
        if (current == null && !busy) {
            Text(stringResource(R.string.launcher_error), color = MaterialTheme.colorScheme.error)
        }
        Text(stringResource(R.string.launcher_hint), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
