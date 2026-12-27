// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.appearance.OfficialPresets
import io.sunaro.app.appearance.ThemeMode
import io.sunaro.app.appearance.ThemePreset
import io.sunaro.app.ui.components.ChromeIconButton
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.launch
import kotlin.math.absoluteValue

internal fun initialThemeIndex(presets: List<ThemePreset>, saved: String): Int {
    val active = presets.indexOfFirst { it.id == saved }
    if (active >= 0) return active
    return presets.indexOfFirst { it.id == OfficialPresets.ID_INK }.coerceAtLeast(0)
}

/** Only the preview card may force a light or dark variant. The host always receives the original. */
internal data class ThemeChoice(val original: ThemePreset, val systemDark: Boolean, val previewDark: Boolean?) {
    val paired = original.id in setOf(OfficialPresets.ID_DUSK_DAYLIGHT, OfficialPresets.ID_INK) && original.mode == ThemeMode.SYSTEM &&
        original.light != null
    val dark = if (paired) previewDark ?: systemDark else
        original.mode == ThemeMode.DARK || (original.mode == ThemeMode.SYSTEM && systemDark)
    val sample = if (paired) original.copy(mode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT) else original
    val systemLabel = if (original.id == OfficialPresets.ID_INK) R.string.ink_system else if (systemDark) R.string.apply_system_dusk else R.string.apply_system_day
}

@Composable
fun ThemeOnboardingScreen(
    presets: List<ThemePreset>,
    initialPresetId: String,
    isRevisit: Boolean,
    onPreviewPreset: (ThemePreset) -> Unit,
    onConfirm: (ThemePreset) -> Unit,
    onCancel: (() -> Unit)? = null
) {
    BackHandler(enabled = isRevisit && onCancel != null) { onCancel?.invoke() }
    val tap = rememberActionHaptic()
    val scope = rememberCoroutineScope()
    val items = presets.ifEmpty { OfficialPresets.all }
    val pager = rememberPagerState(initialPage = initialThemeIndex(items, initialPresetId), pageCount = { items.size })
    val index = pager.currentPage.coerceIn(items.indices)
    val systemDark = isSystemInDarkTheme()
    var previewDark by rememberSaveable { mutableStateOf<Boolean?>(null) }
    val selected = ThemeChoice(items[index], systemDark, previewDark)
    val visuals = LocalSunaroVisuals.current
    val motion = visuals.microFx.breathingGlow && visuals.microFx.intensity > 0f
    val materials = visuals.materials
    val type = MaterialTheme.typography
    val colors = MaterialTheme.colorScheme

    LaunchedEffect(selected.original) { onPreviewPreset(selected.original) }

    fun move(destination: Int) {
        if (destination !in items.indices || pager.isScrollInProgress) return
        tap()
        scope.launch {
            if (motion) pager.animateScrollToPage(destination) else pager.scrollToPage(destination)
        }
    }

    BoxWithConstraints(
        Modifier.fillMaxSize().background(colors.background).safeDrawingPadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        val large = LocalDensity.current.fontScale > 1.15f
        val compact = maxHeight < 680.dp || maxWidth < 350.dp || large
        val edge = if (maxWidth < 350.dp) SunaroSpace.lg else SunaroSpace.gutter
        val gap = if (compact) SunaroSpace.md else SunaroSpace.xl
        val cardHeight = (maxHeight - 378.dp).coerceIn(256.dp, 430.dp)
        // One vertical scroll range for the entire page, including the action at large text sizes.
        Column(
            Modifier.widthIn(max = 540.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight).padding(vertical = SunaroSpace.md),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Column {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = edge),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (onCancel != null) {
                        GalleryIcon(SunaroIcons.Back, R.string.theme_gallery_back) { tap(); onCancel() }
                    }
                    Text(
                        stringResource(R.string.app_name), Modifier.weight(1f),
                        textAlign = TextAlign.Center, style = type.titleMedium, fontWeight = FontWeight.Bold
                    )
                    if (onCancel != null) {
                        GalleryIcon(SunaroIcons.Close, R.string.action_close) { tap(); onCancel() }
                    }
                }
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = edge, vertical = gap),
                    verticalArrangement = Arrangement.spacedBy(if (compact) SunaroSpace.sm else SunaroSpace.md)
                ) {
                    Text(
                        stringResource(R.string.onboarding_theme_title), Modifier.semantics { heading() },
                        style = if (compact) type.headlineLarge else type.displaySmall, fontWeight = FontWeight.Bold
                    )
                    Text(stringResource(R.string.onboarding_theme_subtitle), style = type.bodyLarge, color = lensSecondary())
                }
                HorizontalPager(
                    state = pager,
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top
                ) { page ->
                    val choice = ThemeChoice(items[page], systemDark, previewDark)
                    ThemePreviewCard(
                        choice, compact,
                        Modifier.fillMaxWidth().padding(horizontal = edge).heightIn(min = cardHeight)
                            .graphicsLayer {
                                val distance = ((pager.currentPage - page) + pager.currentPageOffsetFraction)
                                    .absoluteValue.coerceIn(0f, 1f)
                                scaleX = if (motion) 1f - .045f * distance else 1f
                                scaleY = scaleX
                                alpha = 1f - .22f * distance
                            }
                    ) { previewDark = it }
                }
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = edge, vertical = SunaroSpace.md),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GalleryIcon(SunaroIcons.Back, R.string.setup_prev_theme, index > 0) { move(index - 1) }
                    Text(
                        stringResource(R.string.setup_theme_count, index + 1, items.size),
                        Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                        textAlign = TextAlign.Center, style = type.labelLarge
                    )
                    GalleryIcon(SunaroIcons.ChevronRight, R.string.setup_next_theme, index < items.lastIndex) {
                        move(index + 1)
                    }
                }
                Text(
                    stringResource(selected.description()),
                    Modifier.fillMaxWidth().padding(horizontal = edge).semantics { liveRegion = LiveRegionMode.Polite },
                    textAlign = TextAlign.Center, style = type.bodySmall, color = lensSecondary()
                )
            }
            Button(
                onClick = { tap(); onConfirm(selected.original) },
                modifier = Modifier.fillMaxWidth().padding(start = edge, end = edge, top = gap).heightIn(min = 54.dp),
                enabled = !pager.isScrollInProgress,
                shape = SunaroRadius.Pill,
                contentPadding = PaddingValues(horizontal = SunaroSpace.lg, vertical = SunaroSpace.md),
                colors = ButtonDefaults.buttonColors(containerColor = materials.ink, contentColor = materials.onInk)
            ) {
                val text = if (selected.paired) stringResource(selected.systemLabel)
                    else stringResource(R.string.theme_gallery_apply, selected.original.name)
                Text(text, textAlign = TextAlign.Center, style = type.titleMedium, fontWeight = FontWeight.Bold)
            }
        }
    }
}

private fun ThemeChoice.description(): Int = when {
    original.id == OfficialPresets.ID_INK -> R.string.ink_description
    paired && dark != systemDark -> if (dark) R.string.theme_gallery_dusk_preview else R.string.theme_gallery_day_preview
    paired -> R.string.theme_system_pair
    original.id == OfficialPresets.ID_DUSK -> R.string.theme_tagline_dusk
    original.id == OfficialPresets.ID_HOLO_RAIN -> R.string.theme_tagline_holo_rain
    original.id == OfficialPresets.ID_MIDNIGHT_AMBER -> R.string.theme_tagline_midnight_amber
    original.id == OfficialPresets.ID_MATERIAL_YOU -> R.string.theme_tagline_material_you
    original.id == OfficialPresets.ID_MINIMAL_LIGHT -> R.string.theme_tagline_minimal_light
    else -> R.string.theme_tagline_custom
}

@Composable
private fun GalleryIcon(icon: ImageVector, label: Int, enabled: Boolean = true, action: () -> Unit) {
    ChromeIconButton(
        icon, stringResource(label), action,
        modifier = Modifier.lensSurface(CircleShape),
        size = 48.dp, iconSize = SunaroSpace.xxl, container = Color.Transparent, enabled = enabled
    )
}
