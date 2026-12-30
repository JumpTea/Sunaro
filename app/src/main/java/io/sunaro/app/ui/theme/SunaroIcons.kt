// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.theme

import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Sunaro's own unified line icon set: 24dp grid, 1.75 stroke, round caps & joins.
 * One visual voice everywhere (SF Symbols / Material Symbols Rounded spirit) without
 * pulling in the multi-megabyte material-icons-extended artifact.
 */
object SunaroIcons {
    val Plans = stroke("plans", "M3.5 7.5h14a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2h-12a2 2 0 0 1-2-2z",
        "M6.5 4h12a2 2 0 0 1 2 2", "M8 14l2.3 2.3L15 11.6")
    val Pin = stroke("pin", "M9 4h10M11 4l-2 7-3 3h14l-3-3-1-7M13 14v6")
    private const val ARCH = "M3 11C3 8.8 4.8 7.4 7.3 5.4C11.1 2.2 12.9 2.2 16.7 5.4" +
        "C19.2 7.4 21 8.8 21 11Q21.5 20.8 17.2 20.8H16Q14.7 20.8 14.7 19.5V16" +
        "C14.7 12.4 9.3 12.4 9.3 16V19.5Q9.3 20.8 8 20.8H6.8Q2.5 20.8 3 11Z"
    private const val PEBBLE = "M12.8 3C18 3 21.2 7.6 21.2 12.8C21.2 18.6 17.3 21 11.2 21" +
        "C5.7 21 2.6 18.6 2.9 13.3C3.2 7.8 7.6 3 12.8 3Z"
    private const val EYES = "M8 11.6C8 14.8 10.4 14.8 10.4 11.6C10.4 8.4 8 8.4 8 11.6Z" +
        "M13.6 11C13.6 14.2 16 14.2 16 11C16 7.8 13.6 7.8 13.6 11Z"
    private val dots = listOf(7, 17).joinToString("") { x ->
        listOf(7, 17).joinToString("") { y -> "M$x ${y - 3.5f}a3.5 3.5 0 1 1 0 7a3.5 3.5 0 1 1 0-7Z" }
    }
    val NavHome = stroke("nav_home", ARCH)
    val NavHomeFilled = fill("nav_home_filled", ARCH)
    val NavNim = stroke("nav_nim", PEBBLE, "M9.2 10.6v2M14.8 10v2", width = 1.9f)
    val NavNimFilled = fill("nav_nim_filled", PEBBLE + EYES)
    val NavTools = stroke("nav_tools", dots)
    val NavToolsFilled = fill("nav_tools_filled", dots)
    val Tiles = NavTools
    val Pause = stroke("pause", "M9 6v12M15 6v12", width = 3f)
    val Play = fill("play", "M7 5L19 12L7 19Z")
    val History = stroke("history", "M3 5v5h5", "M3.5 10A8.6 8.6 0 1 1 5 17", "M12 7.5V12l3 2")
    val Incognito = stroke("temporary", "M5 17a8.4 8.4 0 0 1 1-11", "M9 4a8.4 8.4 0 0 1 10.5 4", "M20.5 12a8.5 8.5 0 0 1-8 8.5L7 19l-3 1.5L5 17", "M9 12h.1M12 12h.1M15 12h.1")

    val Camera = stroke("camera", "M3 8a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z", "M16 10l5-3v10l-5-3")
    val FlipLens = stroke("flip_lens", "M3 11a9 9 0 0 1 15-5l2 2M20 3v5h-5", "M21 13a9 9 0 0 1-15 5l-2-2M4 21v-5h5")
    val Keyboard = stroke("keyboard", "M4 5h16a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2", "M6 9h.1M10 9h.1M14 9h.1M18 9h.1M6 12h.1M10 12h.1M14 12h.1M18 12h.1M9 15h6")
    val Captions = stroke("captions", "M5 5h14a2 2 0 0 1 2 2v10a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V7a2 2 0 0 1 2-2", "M6.5 11h4M14 11h3.5M6.5 15h11")
    val Menu = stroke("menu", "M4 7h16M4 12h10M4 17h16")
    val Bell = stroke("bell", "M6 9a6 6 0 1 1 12 0c0 6 2.5 7.5 2.5 7.5h-17S6 15 6 9z", "M10 20a2 2 0 0 0 4 0")
    val Plus = stroke("plus", "M12 5v14M5 12h14")
    val ArrowUp = stroke("arrow_up", "M12 19V5M6 11l6-6 6 6", width = 2f)
    val Waveform = stroke("waveform", "M4 10v4M8 7v10M12 4v16M16 7v10M20 10v4", width = 1.9f)
    val Handset = stroke("handset", "M5 3h3l2 5-2.5 2a16 16 0 0 0 6.5 6.5l2-2.5 5 2v3a2 2 0 0 1-2 2A18 18 0 0 1 3 5a2 2 0 0 1 2-2z")
    val Envelope = stroke("envelope", "M3 5h18v14H3z", "M3 6l9 7 9-7")
    val Mic = stroke("mic", "M12 3a3 3 0 0 0-3 3v5a3 3 0 0 0 6 0V6a3 3 0 0 0-3-3z", "M5 11a7 7 0 0 0 14 0M12 18v3")
    val Stop = fill("stop", "M8.5 6.5h7a2 2 0 0 1 2 2v7a2 2 0 0 1-2 2h-7a2 2 0 0 1-2-2v-7a2 2 0 0 1 2-2z")
    val Close = stroke("close", "M6.5 6.5l11 11M17.5 6.5l-11 11")
    val ChevronRight = stroke("chevron_right", "M9.5 5.5l6.5 6.5-6.5 6.5")
    val ChevronDown = stroke("chevron_down", "M5.5 9.5l6.5 6.5 6.5-6.5")
    val Back = stroke("back", "M14.5 5.5L8 12l6.5 6.5")
    val Settings = stroke(
        "settings",
        "M4 7h9M19 7h1M4 17h3M13 17h7",
        "M14 7a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0",
        "M7 17a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0"
    )
    val Check = stroke("check", "M5 12.5l4.5 4.5L19 7.5", width = 2f)
    val Sparkle = stroke("sparkle", "M12 3.5c.6 4.4 2.6 6.4 7 7-4.4.6-6.4 2.6-7 7-.6-4.4-2.6-6.4-7-7 4.4-.6 6.4-2.6 7-7z")
    val Help = stroke("help", "M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0-20", "M9 9a3 3 0 1 1 4.5 2.6C12.3 12.3 12 13 12 14M12 17h.01")
    val Search = stroke("search", "M11 4.5a6.5 6.5 0 1 1 0 13 6.5 6.5 0 0 1 0-13z", "M20 20l-4.2-4.2")
    val More = stroke("more", "M6 12h.01M12 12h.01M18 12h.01", width = 2.6f)
    val Share = stroke("share", "M12 15V4M8 8l4-4 4 4", "M5 12v6a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2v-6")
    val Trash = stroke("trash", "M4.5 7h15M10 4h4", "M6.5 7l.8 11.2A2 2 0 0 0 9.3 20h5.4a2 2 0 0 0 2-1.8L17.5 7")
    val Copy = stroke("copy", "M9 9h9a1.5 1.5 0 0 1 1.5 1.5v8A1.5 1.5 0 0 1 18 20H9a1.5 1.5 0 0 1-1.5-1.5v-8A1.5 1.5 0 0 1 9 9z", "M15 9V6a1.5 1.5 0 0 0-1.5-1.5H6A1.5 1.5 0 0 0 4.5 6v7.5A1.5 1.5 0 0 0 6 15h1.5")
    val Home = stroke("home", "M4 10.5L12 4l8 6.5V19a1 1 0 0 1-1 1h-4.5v-5.5h-5V20H5a1 1 0 0 1-1-1z")
    val Photo = stroke("photo", "M5.5 4.5h13a1 1 0 0 1 1 1v13a1 1 0 0 1-1 1h-13a1 1 0 0 1-1-1v-13a1 1 0 0 1 1-1z", "M4.5 16l4.5-4.5 4 4 2.5-2.5 4 4", "M15 8.5h.01")
    val Note = stroke("note", "M6.5 4h8l4 4v11a1 1 0 0 1-1 1h-11a1 1 0 0 1-1-1V5a1 1 0 0 1 1-1z", "M9 12h6M9 16h4")
    val Chat = stroke("chat", "M20 11.5a7.5 7.5 0 0 1-11 6.6L4.5 19.5l1.3-4A7.5 7.5 0 1 1 20 11.5z")
    val Palette = stroke("palette", "M12 3a9 9 0 1 0 0 18c2 0 2-1.7 1.1-3-1.1-1.7-.2-3.2 1.8-3.2H17c2.5 0 4-1.2 4-3.7C21 6.6 17 3 12 3Z", "M7 12h.1M9 8h.1M13 7h.1M17 10h.1")
    val Sun = stroke("sun", "M12 7a5 5 0 1 0 0 10 5 5 0 1 0 0-10Z", "M12 2v2M12 20v2M2 12h2M20 12h2M5 5l1.4 1.4M17.6 17.6L19 19M5 19l1.4-1.4M17.6 6.4L19 5")
    val Meet = stroke("meet", "M10 3a7 7 0 1 0 0 14 7 7 0 1 0 0-14Z", "M14 7a7 7 0 1 0 0 14 7 7 0 1 0 0-14Z")
    val Memory = stroke("memory", "M4 5c3-1 5-1 8 1 3-2 5-2 8-1v14c-3-1-5-1-8 1-3-2-5-2-8-1Z", "M12 6v14")
    val Folder = stroke("folder", "M3.5 7a2 2 0 0 1 2-2h4.2l2 2.2H18.5a2 2 0 0 1 2 2v8.3a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2z")
    val Device = stroke("device", "M8 3h8a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2Z", "M10.5 17.5h3")
    val Link = stroke("link", "M10 6l1-1a5.65 5.65 0 0 1 8 8l-1 1M14 18l-1 1a5.65 5.65 0 0 1-8-8l1-1M8.5 15.5l7-7")
    val Undo = stroke("undo", "M9 14L4 9l5-5", "M4 9h10.5a5.5 5.5 0 0 1 0 11H11")
    val Redo = stroke("redo", "M15 14l5-5-5-5", "M20 9H9.5a5.5 5.5 0 0 0 0 11H13")

    private fun stroke(name: String, vararg paths: String, width: Float = 1.75f): ImageVector {
        val b = ImageVector.Builder(
            name = "sunaro.$name",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        )
        paths.forEach { d ->
            b.addPath(
                pathData = addPathNodes(d),
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = width,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            )
        }
        return b.build()
    }

    private fun fill(name: String, vararg paths: String): ImageVector {
        val b = ImageVector.Builder(
            name = "sunaro.$name",
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f
        )
        paths.forEach { d ->
            b.addPath(pathData = addPathNodes(d), fill = SolidColor(Color.Black))
        }
        return b.build()
    }
}

@Composable
fun SunaroIcon(
    icon: ImageVector,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    tint: Color = LocalContentColor.current,
    size: Dp = 20.dp
) {
    Icon(
        imageVector = icon,
        contentDescription = contentDescription,
        tint = tint,
        modifier = modifier.then(Modifier.size(size))
    )
}
