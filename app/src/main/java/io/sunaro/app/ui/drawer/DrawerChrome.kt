// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.drawer

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.ui.components.ChromeIconButton
import io.sunaro.app.ui.fx.pressScale
import io.sunaro.app.ui.panels.DshGoAppIcon
import io.sunaro.app.ui.theme.*

/** Keep the shortcut grid readable on narrow screens and at larger font scales. */
internal fun shortcutColumns(widthDp: Float, fontScale: Float): Int {
    val effectiveWidth = widthDp / fontScale.coerceAtLeast(1f)
    // Four columns leave too little room for Chinese labels on a phone-sized drawer.
    // Reserve that layout for wide windows and keep two readable columns on phones.
    // NaN (including from Infinity / Infinity or NaN inputs) also falls back to two columns.
    return if (effectiveWidth.isNaN() || effectiveWidth < 840f) 2 else 4
}

@Composable
internal fun DrawerHeader(brand: String, guide: () -> Unit, close: () -> Unit) {
    val tap = rememberActionHaptic()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(brand.replace("|", "").trim().ifEmpty { stringResource(R.string.app_name) }
            .replaceFirstChar { it.uppercaseChar() },
            Modifier.weight(1f).semantics { heading() },
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.headlineLarge, color = MaterialTheme.colorScheme.onBackground)
        ChromeIconButton(SunaroIcons.Help, stringResource(R.string.drawer_guide),
            { tap(); guide() }, size = 48.dp, iconSize = 22.dp, container = Color.Transparent)
        ChromeIconButton(SunaroIcons.Close, stringResource(R.string.cd_dismiss),
            { tap(); close() }, modifier = Modifier.lensSurface(CircleShape),
            size = 48.dp, iconSize = 24.dp, container = Color.Transparent)
    }
}

/** One search affordance at the top of both browsing and results. */
@Composable
internal fun DrawerSearch(value: String, active: Boolean, start: () -> Unit, change: (String) -> Unit, back: () -> Unit) {
    val requester = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val tap = rememberActionHaptic()
    val colors = MaterialTheme.colorScheme
    val hint = stringResource(R.string.drawer_search_hint)
    val muted = lensSecondary()
    val searchSurface = Modifier.heightIn(min = 50.dp).clip(CircleShape)
        .background(LocalSunaroVisuals.current.materials.chrome)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (active) {
            LaunchedEffect(Unit) { requester.requestFocus() }
            BasicTextField(
                value = value, onValueChange = change, singleLine = true,
                modifier = Modifier.weight(1f).then(searchSurface).focusRequester(requester)
                    .semantics { contentDescription = hint },
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                cursorBrush = SolidColor(lensAccent()),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                decorationBox = { input ->
                    Row(Modifier.fillMaxWidth().padding(start = SunaroSpace.lg),
                        horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm),
                        verticalAlignment = Alignment.CenterVertically) {
                        SunaroIcon(SunaroIcons.Search, null, tint = muted, size = 22.dp)
                        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                            if (value.isEmpty()) Text(hint, Modifier.clearAndSetSemantics { },
                                style = MaterialTheme.typography.bodyLarge, color = muted,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            input()
                        }
                        if (value.isNotEmpty()) ChromeIconButton(SunaroIcons.Close, stringResource(R.string.drawer_clear), {
                            tap()
                            change("")
                            requester.requestFocus()
                            keyboard?.show()
                        }, size = 48.dp, iconSize = 18.dp, tint = muted, container = Color.Transparent)
                    }
                }
            )
            val cancelLabel = stringResource(R.string.drawer_back)
            TextButton({ tap(); back() }, Modifier.heightIn(min = 48.dp)
                .semantics { onClick(label = cancelLabel, action = null) },
                colors = ButtonDefaults.textButtonColors(contentColor = colors.onSurface)) {
                Text(stringResource(R.string.action_cancel), style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold)
            }
        } else {
            Row(searchSurface.fillMaxWidth().clickable(role = Role.Button) { tap(); start() }
                .padding(horizontal = SunaroSpace.lg, vertical = SunaroSpace.sm),
                horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm),
                verticalAlignment = Alignment.CenterVertically) {
                SunaroIcon(SunaroIcons.Search, null, tint = muted, size = 22.dp)
                Text(hint, style = MaterialTheme.typography.bodyLarge, color = muted,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun DrawerShortcuts(open: (DrawerTool) -> Unit) {
    val tools = listOf(DrawerTool.HOME, DrawerTool.MARKET, DrawerTool.NOTES, DrawerTool.GALLERY)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = shortcutColumns(maxWidth.value, LocalDensity.current.fontScale)
        val compact = maxWidth < 320.dp
        Column(verticalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
            tools.chunked(columns).forEach { line ->
                Row(Modifier.height(IntrinsicSize.Min).fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(SunaroSpace.sm)) {
                    line.forEach { tool ->
                        DrawerShortcut(tool, { open(tool) }, Modifier.weight(1f).fillMaxHeight(), compact = compact)
                    }
                }
            }
        }
    }
}

@Composable
internal fun DrawerShortcut(
    tool: DrawerTool, open: () -> Unit, modifier: Modifier, compact: Boolean = false, result: Boolean = false
) {
    val (icon, title, detail) = when (tool) {
        DrawerTool.HOME -> Triple(SunaroIcons.Home, R.string.drawer_home, R.string.drawer_home_detail)
        DrawerTool.MARKET -> Triple(SunaroIcons.Sparkle, R.string.drawer_market, R.string.drawer_market_detail)
        DrawerTool.NOTES -> Triple(SunaroIcons.Note, R.string.hub_feature_notebook, R.string.home_tools_notes_info)
        DrawerTool.GALLERY -> Triple(SunaroIcons.Photo, R.string.hub_feature_gallery, R.string.home_tools_gallery_info)
        DrawerTool.GUIDE -> Triple(SunaroIcons.Help, R.string.drawer_guide, R.string.drawer_guide_detail)
    }
    val visuals = LocalSunaroVisuals.current
    val tap = rememberActionHaptic()
    val interaction = remember { MutableInteractionSource() }
    val surface = modifier.heightIn(min = if (result) 78.dp else 66.dp).pressScale(interaction, .98f)
        .clip(visuals.shapes.card).background(visuals.materials.card)
        .clickable(interactionSource = interaction, indication = null, role = Role.Button) { tap(); open() }
        .padding(horizontal = if (compact) SunaroSpace.sm else SunaroSpace.lg, vertical = SunaroSpace.md)
    if (!result && LocalDensity.current.fontScale > 1.5f) {
        Column(surface, verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
            SunaroIcon(icon, null, tint = lensAccent(), size = 22.dp)
            Text(stringResource(title), style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
        }
        return
    }
    Row(
        surface,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (result) SunaroSpace.md else SunaroSpace.sm)
    ) {
        SunaroIcon(icon, null, tint = lensAccent(), size = 22.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
            Text(stringResource(title), style = if (compact) MaterialTheme.typography.titleSmall
                else MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface,
                fontWeight = if (result) FontWeight.Medium else FontWeight.SemiBold)
            if (result) Text(stringResource(detail), style = MaterialTheme.typography.bodySmall, color = lensSecondary())
        }
        if (result) SunaroIcon(SunaroIcons.ChevronRight, null, tint = lensSecondary(), size = 16.dp)
    }
}

@Composable
internal fun DrawerPartner(installed: Boolean, showDetails: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val visuals = LocalSunaroVisuals.current
    val interaction = remember { MutableInteractionSource() }
    val fontScale = LocalDensity.current.fontScale
    val gap = if (fontScale > 1.15f) SunaroSpace.sm else SunaroSpace.md
    Row(Modifier.fillMaxWidth().heightIn(min = 78.dp).pressScale(interaction, .98f)
        .clip(visuals.shapes.card).background(visuals.materials.card)
        .clickable(interactionSource = interaction, indication = null, role = Role.Button,
            onClickLabel = stringResource(R.string.home_partner_details), onClick = showDetails)
        .padding(SunaroSpace.md),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(gap)) {
        DshGoAppIcon(28.dp, SunaroRadius.xs, Modifier.clearAndSetSemantics { })
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(SunaroSpace.xs)) {
            val title = stringResource(R.string.hub_feature_dshgo_title)
            val titleRes = if (fontScale > 1.5f) R.string.drawer_partner_stack else R.string.drawer_partner_installed
            Text(if (installed) stringResource(titleRes, title) else title,
                style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = colors.onSurface)
            val byline = if (fontScale > 1.5f) R.string.drawer_author_stack else R.string.drawer_partner_byline
            Text(stringResource(byline, stringResource(R.string.dshgo_author_name)),
                style = if (fontScale > 1.15f) MaterialTheme.typography.labelMedium else MaterialTheme.typography.bodySmall,
                color = lensSecondary())
        }
        SunaroIcon(SunaroIcons.ChevronRight, null, tint = lensSecondary(), size = 16.dp)
    }
}

@Composable
internal fun DrawerDock(settings: () -> Unit, newSession: (() -> Unit)?) {
    val material = LocalSunaroVisuals.current.materials
    val tap = rememberActionHaptic()
    val settingsPress = remember { MutableInteractionSource() }
    val newPress = remember { MutableInteractionSource() }
    Row(Modifier.fillMaxWidth().lensSurface(CircleShape).padding(SunaroSpace.xs + SunaroSpace.xxs),
        horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs),
        verticalAlignment = Alignment.CenterVertically) {
        val button = Modifier.weight(1f).heightIn(min = 50.dp)
        val inset = PaddingValues(SunaroSpace.sm)
        TextButton({ tap(); settings() }, button.pressScale(settingsPress, .97f),
            interactionSource = settingsPress, shape = CircleShape, contentPadding = inset,
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)) {
            SunaroIcon(SunaroIcons.Settings, null, size = 20.dp)
            Spacer(Modifier.width(SunaroSpace.sm))
            Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold)
        }
        if (newSession != null) Button({ tap(); newSession() }, button.pressScale(newPress, .97f),
            interactionSource = newPress, shape = CircleShape, contentPadding = inset,
            colors = ButtonDefaults.buttonColors(containerColor = material.ink, contentColor = material.onInk)) {
            SunaroIcon(SunaroIcons.Plus, null, size = 20.dp)
            Spacer(Modifier.width(SunaroSpace.sm))
            Text(stringResource(R.string.action_new_session), style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold)
        }
    }
}
