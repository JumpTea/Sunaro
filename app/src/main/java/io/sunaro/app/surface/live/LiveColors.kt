// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.surface.live

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import io.sunaro.app.appearance.AppearanceHost
import io.sunaro.app.appearance.ColorMath
import io.sunaro.app.appearance.ThemeMode

internal data class LiveColors(
    val surface: Int,
    val text: Int,
    val accent: Int,
    val error: Int,
    val edgeA: Int,
    val edgeB: Int
) {
    val secondary = ColorUtils.blendARGB(surface, text, .10f)
    val muted = readable(ColorUtils.blendARGB(surface, text, .70f), surface)
    val highlight = readable(accent, surface)
    val onDanger = readable(surface, error)

    companion object {
        fun readable(preferred: Int, background: Int): Int {
            if (ColorUtils.calculateContrast(preferred, background) >= 4.5) return preferred
            return if (ColorUtils.calculateContrast(Color.WHITE, background) >= 4.5) Color.WHITE else Color.BLACK
        }

        fun resolve(context: Context, pill: Boolean = false): LiveColors {
            val appearance = (context.applicationContext as AppearanceHost).appearance
            val preset = appearance.activePreset()
            val overrides = appearance.config.value.paletteOverride
            val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            val dark = when (preset.mode) {
                ThemeMode.DARK -> true
                ThemeMode.LIGHT -> false
                ThemeMode.SYSTEM -> night == Configuration.UI_MODE_NIGHT_YES
            }
            val light = preset.light.takeIf { !dark }
            val palette = light?.palette ?: preset.palette
            val dynamic = if (preset.dynamicColor && Build.VERSION.SDK_INT >= 31) {
                if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            } else null
            fun String.argb() = ColorMath.parseHex(this).toInt() or Color.BLACK
            val background = dynamic?.surface?.toArgb() ?: palette.surface.argb()
            val ink = dynamic?.onSurface?.toArgb() ?: palette.onSurface.argb()
            val surface = if (pill && !dark) ink else background
            return LiveColors(
                surface,
                readable(if (pill && !dark) background else ink, surface),
                overrides.accent?.argb() ?: dynamic?.tertiary?.toArgb() ?: palette.accent.argb(),
                dynamic?.error?.toArgb() ?: palette.error.argb(),
                overrides.primary?.argb() ?: dynamic?.primary?.toArgb() ?: (light?.edgeA ?: preset.edgeA).argb(),
                overrides.accent?.argb() ?: dynamic?.tertiary?.toArgb() ?: (light?.edgeB ?: preset.edgeB).argb()
            )
        }
    }
}
