// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.sunaro.app.appearance.IntroLabels
import io.sunaro.app.ui.theme.LocalSunaroVisuals
import kotlinx.coroutines.delay
import java.util.Locale

/**
 * Borderless Blade Runner 2049 inspired optical-glass holographic projection.
 * Melts directly into the ambient background via feathered radial optical dispersion
 * and transparent-fading hairlines — zero hard card box, zero pasted edges.
 */
@Composable
fun HoloCalibrationPanel(
    labels: IntroLabels,
    modifier: Modifier = Modifier
) {
    val visuals = LocalSunaroVisuals.current
    var tick by remember { mutableIntStateOf(0) }

    LaunchedEffect(Unit) {
        while (true) {
            delay(130L)
            tick++
        }
    }

    val infinite = rememberInfiniteTransition(label = "holo_glass")
    val sheenProgress by infinite.animateFloat(
        initialValue = -0.35f,
        targetValue = 1.35f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "glass_sheen"
    )
    val pulse by infinite.animateFloat(
        initialValue = 0.62f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1500, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "hud_pulse"
    )

    val glassInk = if (visuals.isDark) Color(0xFFEBF4FF) else Color(0xFF1A2033)
    val amberAccent = visuals.comfortTint
    val telemetry = visuals.telemetry

    Box(
        modifier = modifier
            .fillMaxWidth()
            // Pure ethereal optical bloom + feathered sweeping glass sheen (NO rectangular frame!)
            .drawBehind {
                val w = size.width
                val h = size.height

                // Soft feathered optical haze behind projection, fading 100% into background
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            telemetry.copy(alpha = if (visuals.isDark) 0.08f else 0.05f),
                            amberAccent.copy(alpha = if (visuals.isDark) 0.04f else 0.025f),
                            Color.Transparent
                        ),
                        center = Offset(w * 0.48f, h * 0.5f),
                        radius = w * 0.56f
                    ),
                    radius = w * 0.56f,
                    center = Offset(w * 0.48f, h * 0.5f)
                )

                // Ultra-delicate horizontal optical refraction filaments fading cleanly to zero at both ends
                val sheenCenter = w * sheenProgress
                drawLine(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            Color.Transparent,
                            glassInk.copy(alpha = 0.14f),
                            amberAccent.copy(alpha = 0.24f),
                            glassInk.copy(alpha = 0.12f),
                            Color.Transparent
                        ),
                        startX = (sheenCenter - w * 0.45f).coerceAtLeast(0f),
                        endX = (sheenCenter + w * 0.45f).coerceAtMost(w)
                    ),
                    start = Offset(w * 0.06f, 0f),
                    end = Offset(w * 0.94f, 0f),
                    strokeWidth = 0.75.dp.toPx()
                )
                drawLine(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            Color.Transparent,
                            telemetry.copy(alpha = 0.16f),
                            glassInk.copy(alpha = 0.14f),
                            Color.Transparent
                        )
                    ),
                    start = Offset(w * 0.10f, h),
                    end = Offset(w * 0.90f, h),
                    strokeWidth = 0.6.dp.toPx()
                )
            }
            .padding(horizontal = 16.dp, vertical = 18.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // LEFT COLUMN: 3 amber equalizer bars + "Sunaro" + floating telemetry table
            Column(
                modifier = Modifier.weight(1.06f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SunaroBarsMark(
                        color = amberAccent,
                        pulse = pulse,
                        modifier = Modifier.size(width = 16.dp, height = 18.dp)
                    )
                    Text(
                        text = "Sunaro",
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontFamily = FontFamily.SansSerif,
                            fontWeight = FontWeight.Light,
                            fontSize = 19.sp,
                            letterSpacing = 1.6.sp
                        ),
                        color = glassInk.copy(alpha = 0.86f)
                    )
                }

                // Feathered optical rule fading to transparent
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(0.75.dp)
                        .background(
                            Brush.horizontalGradient(
                                listOf(
                                    amberAccent.copy(alpha = 0.55f),
                                    glassInk.copy(alpha = 0.16f),
                                    Color.Transparent
                                )
                            )
                        )
                )

                Column(verticalArrangement = Arrangement.spacedBy(3.5.dp)) {
                    labels.sequence.take(5).forEachIndexed { index, paramName ->
                        val readout = when (index) {
                            0 -> String.format(Locale.US, "%04.1f%%", 96.4 + ((tick + index * 3) % 35) / 10.0)
                            1 -> "OPTICAL"
                            2 -> "${3050 + ((tick * 5) % 80)}K"
                            3 -> String.format(Locale.US, "%02dms", 3 + ((tick + index) % 4))
                            else -> String.format(Locale.US, "0.%02d", 94 + ((tick + index * 2) % 5))
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = String.format(Locale.US, "%02d  %s", index + 1, paramName),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 8.5.sp,
                                    letterSpacing = 0.7.sp
                                ),
                                color = glassInk.copy(alpha = 0.52f),
                                maxLines = 1
                            )
                            Text(
                                text = readout,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 8.5.sp,
                                    letterSpacing = 0.5.sp
                                ),
                                color = telemetry.copy(alpha = 0.76f),
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            // Soft fading vertical hair-separator
            Box(
                modifier = Modifier
                    .width(0.6.dp)
                    .height(92.dp)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, glassInk.copy(alpha = 0.22f), Color.Transparent)
                        )
                    )
            )

            // RIGHT COLUMN: Stepped optical hairline + EMANATOR DETECTED + ∞ [CONNECT]
            Column(
                modifier = Modifier.weight(0.95f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                ) {
                    drawLine(
                        brush = Brush.horizontalGradient(
                            listOf(Color.Transparent, glassInk.copy(alpha = 0.45f), Color.Transparent)
                        ),
                        start = Offset(0f, size.height),
                        end = Offset(size.width, size.height),
                        strokeWidth = 0.8.dp.toPx()
                    )
                    drawLine(
                        brush = Brush.horizontalGradient(
                            listOf(Color.Transparent, amberAccent.copy(alpha = 0.65f), Color.Transparent)
                        ),
                        start = Offset(size.width * 0.45f, 1.dp.toPx()),
                        end = Offset(size.width * 0.96f, 1.dp.toPx()),
                        strokeWidth = 1.dp.toPx()
                    )
                }

                Text(
                    text = labels.status,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Light,
                        fontSize = 8.5.sp,
                        letterSpacing = 1.6.sp
                    ),
                    color = glassInk.copy(alpha = 0.68f * pulse),
                    maxLines = 1
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    InfinityGlyph(
                        color = glassInk.copy(alpha = 0.78f),
                        modifier = Modifier.size(width = 23.dp, height = 12.dp)
                    )
                    Box(
                        modifier = Modifier
                            .border(
                                width = 0.7.dp,
                                brush = Brush.linearGradient(
                                    listOf(
                                        glassInk.copy(alpha = 0.48f),
                                        telemetry.copy(alpha = 0.28f)
                                    )
                                ),
                                shape = RoundedCornerShape(2.dp)
                            )
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = labels.action.removeSurrounding("[", "]"),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Light,
                                fontSize = 8.5.sp,
                                letterSpacing = 1.6.sp
                            ),
                            color = glassInk.copy(alpha = 0.82f)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(2.dp))

                Text(
                    text = String.format(Locale.US, "OPTICAL LINK // CH-%02d", (tick % 8) + 1),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 7.sp,
                        letterSpacing = 1.0.sp
                    ),
                    color = glassInk.copy(alpha = 0.34f),
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun SunaroBarsMark(
    color: Color,
    pulse: Float,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val barW = size.width * 0.22f
        val gap = size.width * 0.14f
        val heights = listOf(0.95f, 0.72f + 0.12f * pulse, 0.48f + 0.16f * (1f - pulse))
        heights.forEachIndexed { idx, frac ->
            val h = size.height * frac.coerceIn(0.3f, 1f)
            val x = idx * (barW + gap)
            drawRoundRect(
                color = color.copy(alpha = 0.88f - idx * 0.14f),
                topLeft = Offset(x, size.height - h),
                size = Size(barW, h),
                cornerRadius = CornerRadius(barW * 0.35f, barW * 0.35f)
            )
        }
    }
}

@Composable
private fun InfinityGlyph(
    color: Color,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val midY = h * 0.5f
        val path = Path().apply {
            moveTo(w * 0.5f, midY)
            cubicTo(w * 0.36f, 0f, w * 0.04f, 0f, w * 0.04f, midY)
            cubicTo(w * 0.04f, h, w * 0.36f, h, w * 0.5f, midY)
            cubicTo(w * 0.64f, 0f, w * 0.96f, 0f, w * 0.96f, midY)
            cubicTo(w * 0.96f, h, w * 0.64f, h, w * 0.5f, midY)
        }
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = 1.25.dp.toPx(), cap = StrokeCap.Round)
        )
    }
}
