// Copyright 2026 Softea · GitHub @JumpTea. GNU AGPL v3. See NOTICE for applicable author attribution terms under section 7(b).
package io.sunaro.app.ui.home

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import io.sunaro.app.core.plans.PlanArt
import io.sunaro.app.core.plans.PlanScene
import kotlin.math.*
import kotlin.random.Random

/** A small paper landscape, drawn at the display resolution, also available without a network. */
@Composable
internal fun PlanIllustration(art: PlanArt, modifier: Modifier) {
    Canvas(modifier.semantics { contentDescription = art.scene.motif }) {
        val random = Random(art.seed)
        val dusk = art.evening
        val ink = if (dusk) Color(0xff283353) else Color(0xff234e50)
        val paper = Color(0xffffefcf)
        val coral = if (dusk) Color(0xffec9269) else Color(0xffd46946)
        val sage = if (dusk) Color(0xff737699) else Color(0xff8eaf96)
        val sea = if (dusk) Color(0xff515778) else Color(0xff488887)
        val sky = when { dusk -> Color(0xff4a4f79); art.scene == PlanScene.COAST -> Color(0xff7cc2c8)
            art.scene == PlanScene.GARDEN -> Color(0xffaabf96); else -> Color(0xffeeb98e) }
        drawRect(Brush.verticalGradient(listOf(sky, if (dusk) Color(0xffec987d) else paper)))
        scale(size.width / 600f, size.height / 280f, Offset.Zero) {
            fun polygon(color: Color, vararg points: Int) {
                drawPath(Path().apply {
                    moveTo(points[0].toFloat(), points[1].toFloat())
                    for (i in 2 until points.size step 2) lineTo(points[i].toFloat(), points[i+1].toFloat())
                    close()
                }, color)
            }
            fun ridge(y: Float, amp: Float, color: Color) {
                val phase = random.nextFloat() * 6f
                drawPath(Path().apply {
                    moveTo(0f, 280f)
                    for (i in 0..600 step 3) lineTo(i.toFloat(), y + amp * (.68f * sin(i/63f + phase) + .25f * sin(i/29f) + .04f * random.nextFloat()))
                    lineTo(600f, 280f); close()
                }, color)
            }
            val sun = Offset(335 + random.nextFloat()*155, 67 + random.nextFloat()*30)
            drawCircle(paper.copy(alpha = .16f), 71f, sun)
            drawCircle(paper, 45f, sun)
            repeat(11) {
                val x = random.nextInt(600).toFloat()
                val y = random.nextInt(18, 135).toFloat()
                drawOval(paper.copy(alpha = .32f), Offset(x - 65f, y), Size(random.nextInt(56, 170).toFloat(), random.nextInt(2, 7).toFloat()))
            }
            ridge(143f, 52f, sage.copy(alpha = .75f)); ridge(173f, 30f, sea)
            when (art.scene) {
                PlanScene.COAST -> {
                    drawRect(Brush.verticalGradient(listOf(sage, sea, ink), 166f, 290f), Offset(0f,166f), Size(600f,114f))
                    repeat(85) {
                        val pos = Offset(random.nextFloat()*600, random.nextFloat()*100+172)
                        drawLine(paper.copy(alpha = .4f), pos, pos + Offset(random.nextFloat()*49, 0f), 1.5f)
                    }
                    polygon(paper, 227,74, 227,189, 147,189); polygon(coral, 234,95, 234,189, 288,189)
                    polygon(ink, 131,196, 302,196, 273,215, 154,215)
                }
                PlanScene.BOOKS -> {
                    ridge(217f, 14f, ink)
                    polygon(coral, 105,129, 297,159, 481,128, 526,225, 295,252, 70,223)
                    polygon(paper, 127,101, 244,111, 297,145, 295,243, 233,216, 86,212)
                    polygon(Color(0xffffd5a2), 297,145, 364,112, 460,101, 509,213, 371,217, 295,243)
                    for (i in 0..4) drawLine(ink.copy(alpha=.45f),Offset(141f-i*4,133f+i*14),Offset(265f,151f+i*14),2f)
                    polygon(ink, 371,201, 453,107, 464,116, 385,207, 363,216)
                }
                PlanScene.GARDEN -> {
                    ridge(210f, 14f, ink)
                    for (i in -2..2) {
                        val end = Offset(275f + i*63, 52f + abs(i)*36)
                        drawLine(ink, Offset(275f,215f), end, 4f)
                        for (j in 0..6) drawCircle(if (i%2 == 0) coral else paper, 14f,
                            end + Offset(cos(j*.897f)*18, sin(j*.897f)*18))
                        drawCircle(Color(0xffecb25f), 10f, end)
                    }
                    polygon(coral, 210,183, 340,183, 321,263, 229,263); polygon(paper, 203,177, 347,177, 347,192, 203,192)
                }
                PlanScene.CITY -> {
                    for (x in 0..600 step 47) {
                        val h = random.nextInt(65, 195)
                        val c = if (random.nextBoolean()) ink else sea
                        drawRect(c, Offset(x.toFloat(),h.toFloat()), Size(44f,230f))
                        for (y in h+10..235 step 18) for (w in x+7..x+34 step 13)
                            if (random.nextBoolean()) drawRect(paper.copy(alpha = .72f),Offset(w.toFloat(), y.toFloat()),Size(5f,8f))
                    }
                    ridge(233f, 17f, ink)
                }
                else -> {
                    ridge(192f, 28f, ink)
                    drawPath(Path().apply {
                        moveTo(365f,186f); cubicTo(510f,203f,167f,224f,141f,284f)
                        lineTo(355f,284f); cubicTo(230f,248f,513f,199f,365f,186f)
                    }, if (art.scene == PlanScene.TRAIL) coral else paper.copy(alpha=.83f))
                    for (i in 0..17) {
                        val x = if (i < 9) random.nextInt(10,172) else random.nextInt(432,603)
                        val y = random.nextInt(194,270); val h = random.nextInt(26,117)
                        polygon(if (i % 4 == 0) sea else ink, x,y-h, x-h/4,y, x+h/4,y)
                    }
                    if (art.scene == PlanScene.HORIZON) {
                        polygon(paper, 112,50, 310,64, 194,132, 179,89); polygon(coral, 179,89, 310,64, 195,103, 194,132)
                    }
                }
            }
            repeat(3) {
                val x = 62f + it*26; val y = 41f + (it%2)*12
                drawPath(Path().apply { moveTo(x,y); quadraticTo(x+6,y,x+9,y+6); quadraticTo(x+11,y,x+20,y-1) },ink,style=Stroke(2f))
            }
            repeat(1500) { drawCircle(paper.copy(alpha=.1f),random.nextFloat()*1.2f, Offset(random.nextFloat()*600,random.nextFloat()*280)) }
        }
    }
}
