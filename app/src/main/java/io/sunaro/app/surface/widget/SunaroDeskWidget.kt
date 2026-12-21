// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.surface.widget

import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.LocalSize
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontFamily
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import io.sunaro.app.R
import io.sunaro.app.appearance.AppearanceHost
import io.sunaro.app.appearance.ColorMath
import io.sunaro.app.appearance.OfficialPresets
import io.sunaro.app.appearance.ThemeMode
import io.sunaro.app.core.CoreHost
import io.sunaro.app.core.desk.DeskLaunchContract
import io.sunaro.app.core.desk.DeskSnapshot
import kotlinx.coroutines.CancellationException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class RefreshDeskWidgetAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val core = (context.applicationContext as? CoreHost)?.core
        if (core != null) {
            try {
                val freshDigest = core.digest.refresh()
                core.desk.publishCurrent(
                    signals = core.bus.latest.value,
                    mood = core.conversation.mood.value,
                    brainMode = core.brain.mode.value,
                    digest = freshDigest,
                    reflexCount = core.reflex.fireCount.value
                )
                return
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                core.digest.reconcile()
            }
        }
        SunaroDeskWidget().updateAll(context)
    }
}

class SunaroDeskWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val core = (context.applicationContext as? CoreHost)?.core
        core?.digest?.reconcile()
        val appearanceRepo = (context.applicationContext as? AppearanceHost)?.appearance
        val launchIntent = DeskLaunchContract.mainIntent(context).apply {
            action = DeskLaunchContract.ACTION_INFO_CENTER
            putExtra(DeskLaunchContract.EXTRA_OPEN_TARGET, DeskLaunchContract.TARGET_INFO_CENTER)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        provideContent {
            // Glance may keep a live composition between updates. Do not capture a disk snapshot once.
            val digest = core?.digest?.digest?.collectAsState()?.value
            val snapshot = core?.desk?.snapshot?.collectAsState()?.value ?: DeskSnapshot()
            val palette = appearanceRepo?.config?.collectAsState()?.value?.paletteOverride
            DeskContent(context, snapshot.copy(
                digestHeadline = digest?.headline ?: context.getString(R.string.widget_unavailable),
                digestBullets = digest?.bullets.orEmpty()
            ), launchIntent, appearanceRepo?.activePreset() ?: OfficialPresets.duskDaylight, palette)
        }
    }

    @Composable
    private fun DeskContent(
        context: Context, snapshot: DeskSnapshot, launchIntent: Intent?,
        preset: io.sunaro.app.appearance.ThemePreset, paletteOv: io.sunaro.app.appearance.PaletteOverride?
    ) {

        val useDynamic = preset.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val isNight = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val effectiveDark = when (preset.mode) {
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
            ThemeMode.SYSTEM -> isNight
        }
        val activePalette = if (!effectiveDark && preset.light != null) {
            preset.light.palette
        } else {
            preset.palette
        }

        val bgComposeColor = if (effectiveDark) {
            paletteOv?.background?.takeIf { ColorMath.isValidHex(it) }?.let { Color(ColorMath.parseHex(it)) }
        } else {
            null
        } ?: if (useDynamic) {
            Color(
                context.getColor(
                    if (effectiveDark) android.R.color.system_neutral1_900 else android.R.color.system_neutral1_50
                )
            )
        } else {
            Color(ColorMath.parseHex(activePalette.surface))
        }

        val primaryComposeColor = paletteOv?.primary?.takeIf { ColorMath.isValidHex(it) }
            ?.let { Color(ColorMath.parseHex(it)) }
            ?: if (useDynamic) {
                Color(
                    context.getColor(
                        if (effectiveDark) android.R.color.system_accent1_200 else android.R.color.system_accent1_600
                    )
                )
            } else {
                Color(ColorMath.parseHex(activePalette.primary))
            }

        val onSurfaceComposeColor = if (useDynamic) {
            Color(
                context.getColor(
                    if (effectiveDark) android.R.color.system_neutral1_100 else android.R.color.system_neutral1_900
                )
            )
        } else {
            Color(ColorMath.parseHex(activePalette.onSurface))
        }

        val mutedComposeColor = if (useDynamic) {
            Color(
                context.getColor(
                    if (effectiveDark) android.R.color.system_neutral2_300 else android.R.color.system_neutral2_600
                )
            )
        } else {
            Color(ColorMath.parseHex(activePalette.muted))
        }

        val telemetryComposeColor = if (useDynamic) {
            primaryComposeColor
        } else {
            Color(ColorMath.parseHex(activePalette.telemetry))
        }

        val activeMoodTints = if (!effectiveDark && preset.light != null) {
            preset.light.moodTints
        } else {
            preset.moodTints
        }
        val moodComposeColor = if (useDynamic) {
            Color(
                context.getColor(
                    if (effectiveDark) android.R.color.system_accent2_200 else android.R.color.system_accent2_600
                )
            )
        } else {
            val moodHex = activeMoodTints[snapshot.mood] ?: activePalette.accent
            Color(ColorMath.parseHex(moodHex))
        }

        val bgColor = ColorProvider(bgComposeColor)
        val primaryColor = ColorProvider(primaryComposeColor)
        val onSurfaceColor = ColorProvider(onSurfaceComposeColor)
        val mutedColor = ColorProvider(mutedComposeColor)
        val telemetryColor = ColorProvider(telemetryComposeColor)
        val moodDotColor = ColorProvider(moodComposeColor)

        val brandText = context.getString(R.string.widget_brand)
        val batteryText = if (snapshot.batteryPct >= 0) {
            val safePct = snapshot.batteryPct.coerceIn(0, 100)
            val tempText = if (snapshot.tempC.isFinite()) {
                String.format(Locale.US, "%.1f", snapshot.tempC.coerceIn(-50.0, 150.0))
            } else {
                "--"
            }
            context.getString(
                R.string.widget_battery_fmt,
                safePct,
                tempText
            )
        } else {
            context.getString(R.string.widget_battery_pending)
        }
        val safeUpdatedAt = snapshot.updatedAt.coerceIn(0L, 253_402_300_799_000L)
        val timeText = runCatching {
            SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(safeUpdatedAt))
        }.getOrDefault("--:--")
        val updatedLabel = context.getString(R.string.widget_updated_fmt, timeText)
        val cardRadius = preset.shape.cardDp.dp

        val maxBullets = when {
            LocalSize.current.height >= 190.dp -> 3
            LocalSize.current.height >= 165.dp -> 2
            LocalSize.current.height >= 145.dp -> 1
            else -> 0
        }
        val rootModifier = GlanceModifier
            .fillMaxSize()
            .background(bgColor)
            .cornerRadius(cardRadius)
            .padding(if (maxBullets == 0) 8.dp else 12.dp)
            .let { mod ->
                if (launchIntent != null) mod.clickable(actionStartActivity(launchIntent)) else mod
            }

        Column(modifier = rootModifier) {
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = GlanceModifier
                        .size(8.dp)
                        .cornerRadius(4.dp)
                        .background(moodDotColor)
                ) {}
                Spacer(modifier = GlanceModifier.width(6.dp))
                Text(
                    text = brandText,
                    style = TextStyle(
                        color = primaryColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = FontFamily.SansSerif
                    )
                )
                Spacer(modifier = GlanceModifier.defaultWeight())
                Text(
                    text = batteryText,
                    style = TextStyle(
                        color = telemetryColor,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.SansSerif
                    )
                )
            }

            Spacer(modifier = GlanceModifier.height(8.dp))

            Text(
                text = clipSafe(snapshot.digestHeadline, 120),
                maxLines = 2,
                style = TextStyle(
                    color = onSurfaceColor,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
            )

            snapshot.digestBullets.take(maxBullets).forEach { bullet ->
                Spacer(modifier = GlanceModifier.height(4.dp))
                Text(
                    text = "· ${clipSafe(bullet, 80)}",
                    maxLines = 1,
                    style = TextStyle(
                        color = mutedColor,
                        fontSize = 12.sp
                    )
                )
            }

            Spacer(modifier = GlanceModifier.defaultWeight())

            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = context.getString(R.string.widget_open_inbox),
                    style = TextStyle(
                        color = mutedColor,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.SansSerif
                    )
                )
                Spacer(modifier = GlanceModifier.defaultWeight())
                Text(
                    text = updatedLabel,
                    style = TextStyle(
                        color = mutedColor,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.SansSerif
                    )
                )
                Spacer(modifier = GlanceModifier.width(8.dp))
                Text(
                    text = context.getString(R.string.widget_refresh),
                    style = TextStyle(
                        color = primaryColor,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    ),
                    modifier = GlanceModifier
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                        .clickable(actionRunCallback<RefreshDeskWidgetAction>())
                )
            }
        }
    }

    private fun clipSafe(raw: String, maxCodeUnits: Int): String {
        if (maxCodeUnits <= 0) return ""
        if (raw.length <= maxCodeUnits) return raw
        var end = maxCodeUnits
        while (end > 0 && raw[end - 1].isHighSurrogate()) end--
        return raw.substring(0, end)
    }
}
