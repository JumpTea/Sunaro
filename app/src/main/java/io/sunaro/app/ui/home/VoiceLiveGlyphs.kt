// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

@Composable
internal fun SpeakerGlyph(color: Color, label: String, modifier: Modifier) {
    Canvas(modifier.semantics { contentDescription = label }) {
        val u = size.minDimension / 24f
        val line = Stroke(width = 1.8f * u, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round)
        drawPath(Path().apply {
            moveTo(3*u, 9*u)
            lineTo(7*u, 9*u)
            lineTo(12*u, 5*u)
            lineTo(12*u, 19*u)
            lineTo(7*u, 15*u)
            lineTo(3*u, 15*u)
            close()
        }, color, style = line)
        for (radius in listOf(5f, 9f)) {
            val r = radius * u
            drawArc(color, -42f, 84f, false, center - Offset(r, r), Size(2*r, 2*r), style = line)
        }
    }
}

@Composable
internal fun MicGlyph(color: Color, muted: Boolean, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val sw = 1.8.dp.toPx()
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.34f, h * 0.12f),
            size = Size(w * 0.32f, h * 0.48f),
            cornerRadius = CornerRadius(w * 0.16f, w * 0.16f),
            style = Stroke(width = sw)
        )
        drawLine(color, Offset(w * 0.5f, h * 0.72f), Offset(w * 0.5f, h * 0.88f), sw, StrokeCap.Round)
        drawLine(color, Offset(w * 0.34f, h * 0.88f), Offset(w * 0.66f, h * 0.88f), sw, StrokeCap.Round)
        drawArc(
            color = color,
            startAngle = 0f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(w * 0.22f, h * 0.34f),
            size = Size(w * 0.56f, h * 0.38f),
            style = Stroke(width = sw, cap = StrokeCap.Round)
        )
        if (muted) {
            drawLine(color, Offset(w * 0.16f, h * 0.16f), Offset(w * 0.84f, h * 0.84f), sw, StrokeCap.Round)
        }
    }
}

@Composable
internal fun PauseGlyph(color: Color, paused: Boolean, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val sw = 2.2.dp.toPx()
        if (paused) {
            val path = Path().apply {
                moveTo(w * 0.30f, h * 0.20f)
                lineTo(w * 0.82f, h * 0.50f)
                lineTo(w * 0.30f, h * 0.80f)
                close()
            }
            drawPath(path, color = color)
        } else {
            drawLine(color, Offset(w * 0.34f, h * 0.22f), Offset(w * 0.34f, h * 0.78f), sw, StrokeCap.Round)
            drawLine(color, Offset(w * 0.66f, h * 0.22f), Offset(w * 0.66f, h * 0.78f), sw, StrokeCap.Round)
        }
    }
}
