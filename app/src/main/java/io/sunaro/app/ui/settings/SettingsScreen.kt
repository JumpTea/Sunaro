// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import androidx.activity.compose.BackHandler
import io.sunaro.app.ui.letters.swipeHome
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.sunaro.app.R
import io.sunaro.app.ui.components.ChromeIconButton
import io.sunaro.app.ui.panels.SettingsGroupCard
import io.sunaro.app.ui.shell.SunaroViewModel
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroMotion
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.lensSurface
import io.sunaro.app.ui.theme.rememberActionHaptic
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(vm: SunaroViewModel, onBack: () -> Unit, onOpenThemeGallery: () -> Unit, openWorld: Boolean = false) {
    var page by rememberSaveable { mutableStateOf<SettingsDestination?>(if (openWorld) SettingsDestination.WORLD else null) }
    var query by rememberSaveable { mutableStateOf("") }
    val indexScroll = rememberScrollState()
    val searchScroll = rememberScrollState()
    val focus = LocalFocusManager.current
    val tap = rememberActionHaptic()
    val back: () -> Unit = {
        focus.clearFocus()
        when {
            openWorld -> onBack()
            page != null -> page = null
            query.isNotEmpty() -> query = ""
            else -> onBack()
        }
    }
    BackHandler(onBack = back)
    val scope = rememberCoroutineScope()
    BoxWithConstraints(Modifier.fillMaxSize().swipeHome(page == null && query.isEmpty(), back)
        .background(MaterialTheme.colorScheme.background)
        .safeDrawingPadding().imePadding(), contentAlignment = Alignment.TopCenter) {
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val compact = maxHeight < 400.dp * fontScale
        val gutter = if (maxWidth < 360.dp * fontScale) SunaroSpace.md else SunaroSpace.gutter
        val headerPadding = if (compact) SunaroSpace.xxs else SunaroSpace.sm
        Column(
            Modifier.widthIn(max = 680.dp).fillMaxSize()
        ) {
            val backLabel = when {
                query.isNotEmpty() && page == null -> R.string.settings_search_reset
                query.isNotEmpty() -> R.string.settings_return_results
                else -> R.string.settings_back
            }
            val currentPage = page
            if (currentPage == null) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = gutter, vertical = headerPadding),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(SunaroSpace.md)
                ) {
                    ChromeIconButton(
                        SunaroIcons.Back, stringResource(backLabel), { tap(); back() },
                        modifier = Modifier.lensSurface(CircleShape),
                        size = 48.dp, iconSize = SunaroSpace.xxl, container = Color.Transparent
                    )
                    if (compact) Text(
                        stringResource(R.string.settings_title),
                        Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge
                    )
                }
            } else {
                Row(
                    Modifier.fillMaxWidth().padding(start = SunaroSpace.xs, end = gutter, top = SunaroSpace.xs,
                        bottom = headerPadding),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(SunaroSpace.xs)
                ) {
                    IconButton(onClick = { tap(); back() }) {
                        SunaroIcon(SunaroIcons.Back, stringResource(backLabel), size = SunaroSpace.xxl)
                    }
                    Text(
                        stringResource(currentPage.title),
                        modifier = Modifier.weight(1f).semantics { heading() },
                        style = if (compact) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge,
                        maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                }
            }
            AnimatedContent(
                targetState = page,
                modifier = Modifier.weight(1f),
                transitionSpec = {
                    val direction = if (targetState == null) -1 else 1
                    (fadeIn(SunaroMotion.enter()) + slideInHorizontally(SunaroMotion.enter()) {
                        direction * it / 12
                    }) togetherWith (fadeOut(SunaroMotion.fast()) + slideOutHorizontally(SunaroMotion.exit()) {
                        -direction * it / 18
                    })
                },
                label = "settings_page"
            ) { destination ->
                if (destination == null) {
                    SettingsIndex(
                        vm, gutter, compact, query, { next ->
                            if (query != next && next.isNotBlank()) scope.launch { searchScroll.scrollTo(0) }
                            query = next
                        },
                        if (query.isBlank()) indexScroll else searchScroll,
                        onSelect = {
                            tap()
                            focus.clearFocus()
                            page = it
                        }
                    )
                } else {
                    val mail = destination == SettingsDestination.MAIL
                    val content = if (mail) Modifier.fillMaxSize() else Modifier.fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(start = gutter, end = gutter, top = SunaroSpace.xs,
                            bottom = if (compact) SunaroSpace.md else SunaroSpace.xxl)
                    Column(
                        content,
                        verticalArrangement = Arrangement.spacedBy(if (compact) SunaroSpace.sm else SunaroSpace.md)
                    ) {
                        if (destination != SettingsDestination.AVATAR && !mail) AppearanceSaveNotice(vm)
                        when (destination) {
                            SettingsDestination.AVATAR -> AvatarPicker(vm)
                            SettingsDestination.THEME -> ThemeSettings(vm, onOpenThemeGallery)
                            SettingsDestination.EFFECTS -> EffectSettings(vm)
                            SettingsDestination.WALLPAPER -> WallpaperSettings(vm)
                            SettingsDestination.SPLASH -> {
                                val config by vm.appearance.collectAsStateWithLifecycle()
                                SplashCeremonySection(config, vm)
                            }
                            SettingsDestination.MODEL -> ModelSettings(vm)
                            SettingsDestination.VOICE -> SettingsGroupCard { VoiceSettingsSection(vm) }
                            SettingsDestination.MEMORY -> MemorySettings(vm)
                            SettingsDestination.MAIL -> io.sunaro.app.ui.mail.MailAccountScreen(
                                vm.core.mailAccounts, vm.core.letters, showTitle = false
                            )
                            SettingsDestination.DIGEST -> DigestAndSourcesSection(vm)
                            SettingsDestination.COMFORT -> ComfortSettings(vm)
                            SettingsDestination.SYSTEM -> SettingsGroupCard { SystemControlSection(vm) }
                            SettingsDestination.WORLD -> WorldSettingsSection(vm)
                            SettingsDestination.STATUS -> DeviceStatusSettings(vm)
                            SettingsDestination.ADVANCED -> PartnerAndAdvancedSection(vm)
                        }
                    }
                }
            }
        }
    }
}
