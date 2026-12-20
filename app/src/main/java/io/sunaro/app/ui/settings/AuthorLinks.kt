// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.settings

import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.sunaro.app.BuildConfig
import io.sunaro.app.R
import io.sunaro.app.ui.components.cardSurface
import io.sunaro.app.ui.fx.pressScale
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import io.sunaro.app.ui.theme.SunaroIcon
import io.sunaro.app.ui.theme.SunaroIcons
import io.sunaro.app.ui.theme.SunaroRadius
import io.sunaro.app.ui.theme.SunaroSpace
import io.sunaro.app.ui.theme.lensAccent
import io.sunaro.app.ui.theme.lensSecondary
import io.sunaro.app.ui.theme.rememberActionHaptic

private data class AuthorProfileLink(
    val icon: ImageVector,
    val labelRes: Int,
    val valueRes: Int,
    val url: String
)

private val authorProfiles = listOf(
    AuthorProfileLink(
        icon = SunaroIcons.Link,
        labelRes = R.string.author_github,
        valueRes = R.string.author_github_handle,
        url = "https://github.com/JumpTea"
    ),
    AuthorProfileLink(
        icon = SunaroIcons.Play,
        labelRes = R.string.author_bilibili,
        valueRes = R.string.author_bilibili_handle,
        url = "https://space.bilibili.com/3707052255873980"
    ),
    AuthorProfileLink(
        icon = SunaroIcons.Share,
        labelRes = R.string.author_x,
        valueRes = R.string.author_x_hint,
        url = "https://x.com/shane_tian13"
    )
)

@Composable
internal fun AuthorLinks(
    modifier: Modifier = Modifier,
    narrow: Boolean = false,
    extraRows: (@Composable ColumnScope.() -> Unit)? = null
) {
    val visuals = LocalSunaroVisuals.current
    val colors = MaterialTheme.colorScheme
    val primary = colors.primary
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current
    val tap = rememberActionHaptic()
    val horizontalPad = if (narrow) SunaroSpace.md else SunaroSpace.lg
    val wash = primary.copy(alpha = if (visuals.isDark) 0.14f else 0.10f)
    var aboutVisible by remember { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.author_section_title),
            modifier = Modifier
                .padding(start = SunaroSpace.xs, top = SunaroSpace.xl, bottom = SunaroSpace.sm)
                .semantics { heading() },
            style = MaterialTheme.typography.labelLarge,
            color = lensSecondary()
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(SunaroRadius.Lg)
                .background(visuals.materials.card)
                .padding(bottom = SunaroSpace.xs)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Brush.linearGradient(0f to wash, 0.78f to Color.Transparent))
                    .padding(horizontal = horizontalPad, vertical = SunaroSpace.md),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(if (narrow) SunaroSpace.sm else SunaroSpace.md)
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(primary.copy(alpha = if (visuals.isDark) 0.16f else 0.11f))
                        .border(0.6.dp, primary.copy(alpha = 0.30f), CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_sunaro_author_avatar),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().clip(CircleShape)
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = stringResource(R.string.author_name),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = stringResource(R.string.author_credit),
                        style = MaterialTheme.typography.bodySmall,
                        color = lensSecondary(),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(primary.copy(alpha = if (visuals.isDark) 0.16f else 0.10f))
                        .border(0.6.dp, primary.copy(alpha = if (visuals.isDark) 0.38f else 0.26f), CircleShape)
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.author_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = primary
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = horizontalPad)
                    .height(0.5.dp)
                    .background(colors.outlineVariant.copy(alpha = 0.28f))
            )

            AuthorCardRow(
                icon = SunaroIcons.Help,
                title = stringResource(R.string.author_about_title),
                value = BuildConfig.VERSION_NAME,
                narrow = narrow,
                onClick = {
                    tap()
                    aboutVisible = true
                }
            )

            authorProfiles.forEach { profile ->
                AuthorCardRow(
                    icon = profile.icon,
                    title = stringResource(profile.labelRes),
                    value = stringResource(profile.valueRes),
                    narrow = narrow,
                    onClick = {
                        tap()
                        try {
                            uriHandler.openUri(profile.url)
                        } catch (_: IllegalArgumentException) {
                            Toast.makeText(context, R.string.author_open_error, Toast.LENGTH_SHORT).show()
                        } catch (_: SecurityException) {
                            Toast.makeText(context, R.string.author_open_error, Toast.LENGTH_SHORT).show()
                        }
                    }
                )
            }

            extraRows?.invoke(this)
        }
    }

    if (aboutVisible) {
        AboutSunaroDialog(onDismiss = { aboutVisible = false })
    }
}

@Composable
private fun AboutSunaroDialog(onDismiss: () -> Unit) {
    val visuals = LocalSunaroVisuals.current
    val colors = MaterialTheme.colorScheme
    val primary = colors.primary
    val closeInteraction = remember { MutableInteractionSource() }
    val channelDesc = stringResource(
        if (BuildConfig.PREVIEW) R.string.author_about_build_channel_official
        else R.string.author_about_build_channel_dev
    )

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 360.dp)
                    .fillMaxWidth()
                    .cardSurface(SunaroRadius.Xl)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                primary.copy(alpha = if (visuals.isDark) 0.12f else 0.07f),
                                Color.Transparent
                            )
                        ),
                        SunaroRadius.Xl
                    )
                    .border(
                        width = 0.75.dp,
                        color = primary.copy(alpha = if (visuals.isDark) 0.30f else 0.20f),
                        shape = SunaroRadius.Xl
                    )
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                verticalArrangement = Arrangement.spacedBy(SunaroSpace.md)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = colors.onSurface
                        )
                        Text(
                            text = stringResource(R.string.author_about_version_fmt, BuildConfig.VERSION_NAME),
                            style = MaterialTheme.typography.labelMedium,
                            color = primary
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .pressScale(closeInteraction, pressedScale = 0.92f)
                            .clip(CircleShape)
                            .background(visuals.materials.chrome)
                            .clickable(interactionSource = closeInteraction, indication = null, onClick = onDismiss),
                        contentAlignment = Alignment.Center
                    ) {
                        SunaroIcon(
                            icon = SunaroIcons.Close,
                            contentDescription = stringResource(R.string.cd_dismiss),
                            tint = visuals.muted,
                            size = 15.dp
                        )
                    }
                }

                Text(
                    text = stringResource(R.string.author_about_tagline),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurface
                )

                Text(
                    text = channelDesc,
                    style = MaterialTheme.typography.bodySmall,
                    color = lensSecondary()
                )

                AboutInfoBlock(
                    title = stringResource(R.string.author_about_founder_title),
                    body = stringResource(R.string.author_about_founder_body)
                )

                AboutInfoBlock(
                    title = stringResource(R.string.author_about_contributors_title),
                    body = stringResource(R.string.author_about_contributors_body)
                )

                AboutInfoBlock(
                    title = stringResource(R.string.author_about_thanks_title),
                    body = stringResource(R.string.author_about_thanks_body)
                )

                Text(
                    text = stringResource(R.string.author_about_distinction),
                    style = MaterialTheme.typography.labelSmall,
                    color = lensSecondary()
                )

                Spacer(modifier = Modifier.height(2.dp))
            }
        }
    }
}

@Composable
private fun AboutInfoBlock(title: String, body: String) {
    val visuals = LocalSunaroVisuals.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(SunaroRadius.Md)
            .background(visuals.materials.chrome.copy(alpha = if (visuals.isDark) 0.55f else 0.7f))
            .padding(horizontal = SunaroSpace.md, vertical = SunaroSpace.sm),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall,
            color = lensSecondary()
        )
    }
}

@Composable
internal fun AuthorCardRow(
    icon: ImageVector,
    title: String,
    value: String? = null,
    narrow: Boolean = false,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val muted = lensSecondary()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .pressScale(interaction, 0.98f)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(
                horizontal = if (narrow) SunaroSpace.md else SunaroSpace.lg,
                vertical = SunaroSpace.md
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (narrow) SunaroSpace.sm else SunaroSpace.md)
    ) {
        SunaroIcon(icon, null, tint = lensAccent(), size = SunaroSpace.xl)
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (!value.isNullOrBlank()) {
            Text(
                text = value,
                modifier = Modifier.widthIn(max = 140.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End
            )
        }
        SunaroIcon(SunaroIcons.ChevronRight, null, tint = muted, size = SunaroSpace.lg)
    }
}
