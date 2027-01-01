// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import android.annotation.SuppressLint
import android.content.res.Configuration
import androidx.annotation.StringRes
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.sunaro.app.R
import io.sunaro.app.core.store.JsonStore
import io.sunaro.app.ui.shell.MainPage
import io.sunaro.app.ui.shell.MainTab
import io.sunaro.app.ui.shell.ConversationScope
import io.sunaro.app.ui.shell.LocalPageActive
import io.sunaro.app.ui.theme.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import java.util.Locale

internal enum class Feature(@param:StringRes val title: Int, @param:StringRes val detail: Int) {
    HOME(R.string.item_world, R.string.house_discover),
    ACTIVITY(R.string.fusion_activity, R.string.fusion_activity_detail),
    PROJECTS(R.string.fusion_projects, R.string.fusion_projects_detail),
    INFO(R.string.fusion_summary, R.string.ui_features_info),
    PLANS(R.string.ui_home_tools_plan_cards, R.string.ui_home_tools_browse_plans_quote_them_home),
    GUIDE(R.string.fusion_guide, R.string.fusion_guide_detail),
    VIDEO_CALL(R.string.fusion_video, R.string.fusion_video_detail),
    BRIEF(R.string.brief_title, R.string.brief_manual),
    MAIL(R.string.brief_mails, R.string.brief_mail_hint),
    NOTES(R.string.home_tools_notes, R.string.home_tools_notes_info),
    GALLERY(R.string.home_tools_gallery, R.string.home_tools_gallery_info),
    VAULT(R.string.ui_vault_title, R.string.ui_vault_tile_summary),
    HISTORY(R.string.history_open, R.string.history_tool_note),
    TEMPORARY(R.string.history_temporary, R.string.history_temporary_hint),
    MARKET(R.string.drawer_market, R.string.home_tools_market_info),
    SETTINGS(R.string.settings_title, R.string.ui_features_settings);

    val icon: ImageVector get() = when (this) {
        VIDEO_CALL -> SunaroIcons.Camera
        BRIEF -> SunaroIcons.Note
        MAIL -> SunaroIcons.Envelope
        HOME -> SunaroIcons.Home
        ACTIVITY -> SunaroIcons.Check
        PROJECTS -> SunaroIcons.NavNim
        GUIDE -> SunaroIcons.Waveform
        PLANS -> SunaroIcons.Plans
        NOTES -> SunaroIcons.Memory
        GALLERY -> SunaroIcons.Photo
        VAULT -> SunaroIcons.Folder
        HISTORY -> SunaroIcons.History
        TEMPORARY -> SunaroIcons.Incognito
        MARKET -> SunaroIcons.Sparkle
        INFO -> SunaroIcons.Bell
        SETTINGS -> SunaroIcons.Settings
    }
}

internal data class FeatureText(val feature: Feature, val title: String, val detail: String, val alternate: String)

// Preserve the two-column layout on wider devices. Give large text a full row when necessary.
internal object FeatureGrid : GridCells {
    private val pair = GridCells.Fixed(2)

    override fun Density.calculateCrossAxisCellSizes(availableSize: Int, spacing: Int): List<Int> {
        val minimum = (132.dp * fontScale.coerceAtLeast(1f)).roundToPx()
        if (availableSize - spacing < minimum * 2) return listOf(availableSize)
        return with(pair) { calculateCrossAxisCellSizes(availableSize, spacing) }
    }
}

internal fun List<FeatureText>.matching(query: String, pins: Set<String>): List<FeatureText> {
    val term = query.trim()
    return filter { it.title.contains(term, true) || it.detail.contains(term, true) || it.alternate.contains(term, true) }
        .sortedByDescending { it.feature.name in pins }
}

/** Only stable feature names are stored. Never persist queries, localized labels or device data. */
internal class FeaturePins(private val store: JsonStore) {
    private val file = "feature-pins"
    private val codec = ListSerializer(String.serializer())

    fun load(): Set<String> = store.read(file, codec).orEmpty().toSet()

    fun toggle(feature: Feature): Set<String>? = synchronized(store) {
        val saved = store.read(file, codec) ?: if (store.exists(file)) return null else emptyList()
        val next = if (feature.name in saved) saved.filterNot { it == feature.name } else saved + feature.name
        if (store.write(file, codec, next)) next.toSet() else null
    }
}

// This isolated configuration indexes both languages for search. The app locale never changes.
@SuppressLint("AppBundleLocaleChanges")
@Composable
private fun featureCatalog(temporary: Boolean, deviceCount: Int): List<FeatureText> {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(context, configuration, temporary, deviceCount) {
        val other = if (configuration.locales[0].language == "en") Locale.SIMPLIFIED_CHINESE else Locale.ENGLISH
        val alt = context.createConfigurationContext(Configuration(configuration).apply { setLocale(other) })
        Feature.entries.filterNot { temporary && it == Feature.HISTORY }.map { feature ->
            val end = temporary && feature == Feature.TEMPORARY
            val title = if (end) R.string.history_temporary_end else feature.title
            val detail = when {
                end -> R.string.history_temporary_exit
                feature == Feature.HOME && deviceCount > 0 -> R.string.house_devices
                else -> feature.detail
            }
            val previous = when (feature) {
                Feature.VIDEO_CALL -> R.string.feature_video_call_title
                Feature.INFO -> R.string.info_center_title
                else -> null
            }
            val aliases = previous?.let { "\n" + context.getString(it) + "\n" + alt.getString(it) }.orEmpty()
            FeatureText(feature, context.getString(title), context.getString(detail, deviceCount),
                alt.getString(title) + "\n" + alt.getString(detail, deviceCount) + aliases)
        }
    }
}

@Composable
internal fun AllFeatures(
    store: JsonStore, deviceCount: Int, temporary: Boolean, owner: ConversationScope, origin: MainTab,
    busy: Boolean, canClose: Boolean, back: () -> Unit, open: (Feature) -> Unit
) {
    val catalog = featureCatalog(temporary, deviceCount).filter { owner.allows(it.feature, origin) }
    val active = LocalPageActive.current
    val favorites = remember(store) { FeaturePins(store) }
    var pins by remember(favorites) { mutableStateOf(emptySet<String>()) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(favorites) { pins = withContext(Dispatchers.IO) { favorites.load() } }
    val scope = rememberCoroutineScope()
    val tap = rememberActionHaptic()
    val focus = LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    var query by rememberSaveable { mutableStateOf("") }
    val matches = remember(query, pins, catalog) { catalog.matching(query, pins) }
    val state = rememberLazyGridState()
    val materials = LocalSunaroVisuals.current.materials
    MainPage {
        val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
        Column(Modifier.fillMaxSize().padding(horizontal = if (typing) SunaroSpace.md else SunaroSpace.gutter)) {
            if (!typing) Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.ui_home_screen_all_tools), style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f).semantics { heading() })
                IconButton(back, Modifier.size(48.dp), enabled = canClose && active) {
                    SunaroIcon(SunaroIcons.Close, stringResource(R.string.fusion_drawer_back))
                }
            }
            if (!typing || failed || matches.isEmpty()) Text(stringResource(when {
                failed -> R.string.ui_features_pin_error
                matches.isEmpty() -> R.string.ui_features_no_results
                else -> R.string.ui_features_pin_hint
            }), Modifier.padding(vertical = SunaroSpace.sm).semantics { liveRegion = LiveRegionMode.Polite },
                color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall)
            val density = LocalDensity.current
            val width = with(density) { androidx.compose.ui.platform.LocalWindowInfo.current.containerSize.width.toDp() }
            val columns = if (width < 600.dp * density.fontScale.coerceAtLeast(1f)) GridCells.Fixed(1) else FeatureGrid
            LazyVerticalGrid(columns, Modifier.weight(1f).align(Alignment.CenterHorizontally).widthIn(max = 720.dp), state = state,
                contentPadding = PaddingValues(top = SunaroSpace.xs, bottom = SunaroSpace.xl),
                verticalArrangement = Arrangement.spacedBy(SunaroSpace.md),
                horizontalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
                items(matches, key = { it.feature.name }) { item ->
                    val feature = item.feature
                    val unavailable = when {
                        feature == Feature.TEMPORARY && busy -> stringResource(R.string.ui_features_wait)
                        else -> null
                    }
                    FeatureCard(item, feature.name in pins, unavailable, open = {
                        tap()
                        focus.clearFocus()
                        if (active && canClose) open(feature)
                    }, pin = {
                        tap()
                        scope.launch {
                            val next = withContext(Dispatchers.IO) { favorites.toggle(feature) }
                            failed = next == null
                            if (next != null) {
                                pins = next
                                state.requestScrollToItem(0)
                            }
                        }
                    })
                }
            }
            OutlinedTextField(query, {
                query = it
                state.requestScrollToItem(0)
            }, Modifier.fillMaxWidth().padding(top = SunaroSpace.sm, bottom = if (typing) SunaroSpace.md else SunaroSpace.sm).heightIn(min = 56.dp),
                singleLine = true, shape = SunaroRadius.Pill,
                leadingIcon = { SunaroIcon(SunaroIcons.Search, null, size = 20.dp) },
                placeholder = { Text(stringResource(R.string.ui_features_search)) },
                trailingIcon = if (query.isEmpty()) null else ({
                    IconButton({ query = ""; focus.clearFocus(); keyboard?.hide(); state.requestScrollToItem(0) }) {
                        SunaroIcon(SunaroIcons.Close, stringResource(R.string.ui_features_clear), size = 18.dp)
                    }
                }),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                colors = OutlinedTextFieldDefaults.colors(unfocusedBorderColor = materials.hairline,
                    focusedBorderColor = materials.ink.copy(alpha = 0.45f), focusedContainerColor = materials.card,
                    unfocusedContainerColor = materials.card))
        }
    }
}

@Composable
private fun FeatureCard(item: FeatureText, pinned: Boolean, unavailable: String?, open: () -> Unit, pin: () -> Unit) {
    val materials = LocalSunaroVisuals.current.materials
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val ink = if (unavailable == null) materials.ink else muted
    Row(Modifier.fillMaxWidth().clip(SunaroRadius.Md)
        .semantics { contentDescription = item.title }
        .combinedClickable(enabled = unavailable == null, role = Role.Button, onClick = open,
            onLongClickLabel = stringResource(if (pinned) R.string.ui_features_unpin else R.string.ui_features_pin),
            onLongClick = pin)
        .heightIn(min = 56.dp).padding(horizontal = SunaroSpace.sm, vertical = SunaroSpace.xs),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(SunaroSpace.md)) {
        SunaroIcon(item.feature.icon, null, tint = ink, size = 22.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(item.title, Modifier.clearAndSetSemantics { }, color = ink, style = MaterialTheme.typography.bodyLarge)
            Text(unavailable ?: item.detail, style = MaterialTheme.typography.bodySmall, color = muted,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (pinned) SunaroIcon(SunaroIcons.Pin, stringResource(R.string.ui_features_pinned), tint = ink, size = 16.dp)
        else SunaroIcon(SunaroIcons.ChevronRight, null, tint = muted, size = 16.dp)
    }
}
