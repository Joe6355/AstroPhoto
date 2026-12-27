package com.joe6355.astrophoto

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale

internal enum class SkySymbol {
    SKY, CALENDAR, LIGHTS, MOON, PLANET, CLUSTER, NEBULA, GALAXY, STAR, METEOR, ECLIPSE, PAIR, LOCATION
}

@Composable
internal fun SkyGlyph(symbol: SkySymbol, color: Color, modifier: Modifier) {
    Canvas(modifier) {
        scale(size.minDimension / 32f, Offset.Zero) {
            val stroke = Stroke(1.9f, cap = StrokeCap.Round)
            val centre = Offset(16f, 16f)
            fun line(x: Float, y: Float, endX: Float, endY: Float, a: Float = 1f) =
                drawLine(color.copy(alpha = a), Offset(x, y), Offset(endX, endY), 1.8f, StrokeCap.Round)
            fun star(x: Float, y: Float, radius: Float) {
                val r = radius * .26f
                drawPath(Path().apply {
                    moveTo(x, y - radius)
                    quadraticTo(x + r, y - r, x + radius, y)
                    quadraticTo(x + r, y + r, x, y + radius)
                    quadraticTo(x - r, y + r, x - radius, y)
                    quadraticTo(x - r, y - r, x, y - radius)
                }, color)
            }
            when (symbol) {
                SkySymbol.LOCATION -> {
                    drawPath(Path().apply {
                        moveTo(16f, 29f)
                        cubicTo(12f, 24.5f, 5.5f, 19.5f, 5.5f, 13f)
                        cubicTo(5.5f, -.6f, 26.5f, -.6f, 26.5f, 13f)
                        cubicTo(26.5f, 19.5f, 20f, 24.5f, 16f, 29f)
                        close()
                    }, color, style = stroke)
                    drawCircle(color, 3.5f, Offset(16f, 13f), style = stroke)
                }
                SkySymbol.SKY -> {
                    val nodes = listOf(Offset(4f, 20f), Offset(11f, 8f), Offset(21f, 14f), Offset(28f, 6f), Offset(23f, 25f))
                    for (i in 0..3) drawLine(color.copy(alpha = .7f), nodes[i], nodes[i + 1], 1.55f)
                    nodes.forEachIndexed { index, p ->
                        if (index == 1 || index == 4) star(p.x, p.y, 4.9f)
                        else drawCircle(color, 2.25f, p)
                    }
                    star(12f, 25f, 2.45f)
                }
                SkySymbol.CALENDAR -> {
                    drawRoundRect(color, Offset(3.5f, 6f), Size(25f, 22f), CornerRadius(5f), style = stroke)
                    line(3.5f, 12f, 28.5f, 12f)
                    line(10f, 3f, 10f, 8.5f)
                    line(22f, 3f, 22f, 8.5f)
                    star(20.5f, 20f, 5.1f)
                    drawCircle(color, 1.45f, Offset(10.5f, 18f))
                    drawCircle(color, 1.45f, Offset(10.5f, 23f))
                }
                SkySymbol.LIGHTS -> {
                    val horizon = Offset(16f, 25f)
                    drawCircle(Brush.radialGradient(listOf(color.copy(alpha = .64f), Color.Transparent), horizon, 16f), 16f, horizon)
                    line(3f, 25f, 29f, 25f)
                    drawArc(color, 180f, 180f, false, Offset(8f, 17f), Size(16f, 16f), style = stroke)
                    line(5f, 14.5f, 7f, 16.5f)
                    line(16f, 10f, 16f, 13f)
                    line(25f, 16.5f, 27f, 14.5f)
                    star(23f, 6f, 4f)
                    star(7f, 6f, 2.35f)
                }
                SkySymbol.MOON -> {
                    drawPath(Path().apply {
                        moveTo(15f, 4f)
                        cubicTo(-2f, 6f, 2f, 32f, 20f, 27f)
                        quadraticTo(26f, 25f, 28f, 19f)
                        cubicTo(17f, 23f, 10f, 13f, 15f, 4f)
                        close()
                    }, color, style = stroke)
                    star(23f, 10f, 5f)
                }
                SkySymbol.PLANET, SkySymbol.GALAXY -> rotate(-28f, centre) {
                    if (symbol == SkySymbol.PLANET) {
                        drawCircle(color.copy(alpha = .2f), 10f, centre)
                        drawCircle(color, 10f, centre, style = stroke)
                        drawArc(color, -35f, 250f, false, Offset(1f, 12f), Size(30f, 8f), style = stroke)
                    } else {
                        drawOval(color, Offset(2f, 9f), Size(28f, 14f), style = stroke)
                        drawOval(color, Offset(8f, 13f), Size(16f, 6f))
                        star(24f, 5f, 3f)
                    }
                }
                SkySymbol.NEBULA -> {
                    for (i in 0..2) rotate(i * 60f, centre) {
                        drawOval(color.copy(alpha = .7f), Offset(3f, 10f), Size(26f, 12f), style = stroke)
                    }
                    drawCircle(color, 2.6f, centre)
                }
                SkySymbol.STAR, SkySymbol.CLUSTER -> {
                    star(14f, 16f, 11f)
                    star(24f, 7f, 4.5f)
                    if (symbol == SkySymbol.CLUSTER) {
                        star(24f, 24f, 5.5f)
                        drawCircle(color, 1.6f, Offset(5f, 6f))
                        drawCircle(color, 1.6f, Offset(5f, 25f))
                    }
                }
                SkySymbol.ECLIPSE -> {
                    drawCircle(color, 9f, centre, style = stroke)
                    drawArc(color, 110f, 140f, false, Offset(3f, 3f), Size(26f, 26f), style = stroke)
                    star(22.5f, 9.5f, 5.2f)
                }
                SkySymbol.METEOR -> {
                    line(12f, 20f, 27f, 5f)
                    line(6f, 17f, 15f, 8f, .55f)
                    line(15f, 26f, 25f, 16f, .55f)
                    star(9f, 23f, 6.5f)
                }
                SkySymbol.PAIR -> {
                    drawCircle(color, 7f, Offset(11f, 21f), style = stroke)
                    drawCircle(color, 4f, Offset(24f, 8f), style = stroke)
                    star(24f, 23f, 3f)
                }
            }
        }
    }
}
