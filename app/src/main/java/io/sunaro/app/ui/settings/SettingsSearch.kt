// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.ui.panels.PillButton
import io.sunaro.app.ui.theme.*

@Composable
internal fun SettingsSearch(
    query: String,
    onQuery: (String) -> Unit,
    cancel: () -> Unit,
    search: () -> Unit
) {
    val hint = stringResource(R.string.settings_refined_search)
    val colors = MaterialTheme.colorScheme
    val materials = LocalSunaroVisuals.current.materials
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val tap = rememberActionHaptic()
    var active by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(
            value = query,
            onValueChange = onQuery,
            modifier = Modifier.weight(1f).focusRequester(focus).onFocusChanged { active = it.isFocused }
                .semantics { contentDescription = hint },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onBackground),
            cursorBrush = SolidColor(lensAccent()),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { search() }),
            decorationBox = { field ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 50.dp).clip(SunaroRadius.Pill)
                        .background(if (active) materials.card else materials.chrome)
                        .padding(start = SunaroSpace.lg),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)
                ) {
                    SunaroIcon(SunaroIcons.Search, null,
                        tint = if (active) lensAccent() else lensSecondary(), size = SunaroSpace.xl)
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) Text(
                            stringResource(R.string.settings_search), Modifier.clearAndSetSemantics {},
                            style = MaterialTheme.typography.bodyLarge,
                            color = lensSecondary(), maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        field()
                    }
                    if (query.isNotEmpty()) IconButton(modifier = Modifier.size(48.dp), onClick = {
                        tap()
                        onQuery("")
                        focus.requestFocus()
                        keyboard?.show()
                    }) {
                        SunaroIcon(SunaroIcons.Close, stringResource(R.string.settings_clear), tint = lensSecondary())
                    } else Spacer(Modifier.width(SunaroSpace.xs))
                }
            }
        )
        if (active || query.isNotEmpty()) TextButton(
            onClick = { tap(); cancel() },
            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
            contentPadding = PaddingValues(horizontal = SunaroSpace.sm)
        ) {
            Text(
                stringResource(R.string.action_cancel), color = colors.onBackground,
                style = MaterialTheme.typography.titleSmall
            )
        }
    }
}

@Composable
internal fun SettingsMatchCount(count: Int) {
    Text(
        stringResource(R.string.settings_match_count, count),
        Modifier.padding(start = SunaroSpace.xs, top = SunaroSpace.lg)
            .semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.labelLarge,
        color = lensSecondary()
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsSearchEmpty(onSelect: (SettingsDestination) -> Unit, reset: () -> Unit) {
    val tap = rememberActionHaptic()
    Column(
        Modifier.fillMaxWidth().padding(vertical = SunaroSpace.lg),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)
    ) {
        Text(stringResource(R.string.settings_empty),
            Modifier.semantics { liveRegion = LiveRegionMode.Polite }, textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.settings_try), style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center, color = lensSecondary())
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)
        ) {
            listOf(SettingsDestination.VOICE, SettingsDestination.DIGEST, SettingsDestination.WALLPAPER).forEach { item ->
                PillButton(stringResource(item.title), { onSelect(item) })
            }
        }
        TextButton(onClick = { tap(); reset() }, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.settings_show_all), color = lensAccent())
        }
    }
}
