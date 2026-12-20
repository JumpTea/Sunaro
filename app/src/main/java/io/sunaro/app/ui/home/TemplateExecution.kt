// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import io.sunaro.app.R
import io.sunaro.app.core.world.*
import io.sunaro.app.ui.theme.*

@Composable
internal fun TemplateExecution(
    template: HomeTemplate?,
    nodes: List<PhysicalNode>,
    refreshing: Boolean,
    connect: () -> Unit,
    run: (PhysicalNode, String) -> Unit
) {
    if (template == null) {
        Text(stringResource(R.string.template_bad_title), color = MaterialTheme.colorScheme.error)
        return
    }
    Text(stringResource(R.string.template_execution, template.operation.label),
        style = MaterialTheme.typography.titleMedium)
    if (refreshing) {
        Text(stringResource(R.string.house_check))
        return
    }
    val lamps = remember(nodes) { nodes.filter { it.isAvailableLamp() && it.id.isNotBlank() } }
    if (lamps.isEmpty()) {
        ToolRow(SunaroIcons.Home, stringResource(R.string.template_connect),
            stringResource(R.string.template_no_lights), connect)
        return
    }
    val tap = rememberActionHaptic()
    var limit by remember(lamps) { mutableIntStateOf(12) }
    var selected by remember(template, lamps) { mutableStateOf<LampSelection?>(null) }
    val choice = selected
    DisposableEffect(choice) { onDispose { choice?.cancel() } }
    Text(stringResource(R.string.template_guide), style = MaterialTheme.typography.bodyMedium)
    Column(Modifier.selectableGroup()) {
        lamps.take(limit).forEach { lamp ->
            val checked = choice?.lamp == lamp
            Row(Modifier.fillMaxWidth().selectable(checked, role = Role.RadioButton) {
                tap()
                selected?.cancel()
                selected = LampSelection(template, lamp)
            }.padding(vertical = SunaroSpace.md), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
                RadioButton(checked, onClick = null)
                Column(Modifier.weight(1f)) {
                    Text(lamp.name, style = MaterialTheme.typography.titleSmall)
                    Text(lamp.id, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    if (lamps.size > limit) TextButton({ limit += 12 }) { Text(stringResource(R.string.house_more_lights)) }
    if (choice == null) return
    val action = stringResource(if (template.operation == LampOperation.ON) R.string.house_on else R.string.house_off)
    Surface(Modifier.fillMaxWidth(), shape = SunaroRadius.Lg, color = LocalSunaroVisuals.current.materials.chrome,
        contentColor = MaterialTheme.colorScheme.onSurface) {
        Column(Modifier.padding(SunaroSpace.lg), verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            Text(choice.lamp.id, style = MaterialTheme.typography.bodyMedium)
            Button(onClick = {
                if (selected !== choice) return@Button
                selected = null
                val command = choice.consume(template, nodes, refreshing) ?: return@Button
                tap()
                run(command.first, command.second)
            }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.template_confirm, action, choice.lamp.name))
            }
            TextButton({ tap(); choice.cancel(); selected = null }, Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.template_reselect))
            }
        }
    }
}
