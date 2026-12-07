package com.joe6355.astrophoto

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF

/** Draws screen-sized labels at points expressed in original, unrotated image coordinates. */
internal class PhotoStarOverlay {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xffd3f4ff.toInt() }
    private val backdrop = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xe6101a23.toInt() }

    fun draw(canvas: Canvas, labels: List<PhotoStarLabel>, source: PhotoRegionSource, viewport: PhotoViewport,
        width: Float, height: Float, dp: Float, textSize: Float) {
        ink.textSize = textSize
        ink.strokeWidth = dp
        val font = ink.fontMetrics
        val padding = 4 * dp
        val gap = 9 * dp
        val labelHeight = font.descent - font.ascent + padding
        val occupied = mutableListOf<RectF>()
        val raw = FloatArray(2)
        val showCatalogueNumbers = viewport.zoom >= 1.7f || labels.all { it.name.startsWith("HIP ") }
        for (label in labels) {
            if (!showCatalogueNumbers && label.name.startsWith("HIP ")) continue
            raw[0] = label.x * source.rawSize.width
            raw[1] = label.y * source.rawSize.height
            source.orientationMatrix.mapPoints(raw)
            val x = viewport.translation.x + raw[0] * viewport.scale
            val y = viewport.translation.y + raw[1] * viewport.scale
            if (x !in 0f..width || y !in 0f..height) continue
            canvas.drawCircle(x, y, 4 * dp, backdrop)
            ink.style = Paint.Style.STROKE
            canvas.drawCircle(x, y, 3 * dp, ink)
            ink.style = Paint.Style.FILL
            val labelWidth = ink.measureText(label.name) + 2 * padding
            val right = x + gap
            val left = x - gap - labelWidth
            val above = y - labelHeight - 2 * dp
            val below = y + 2 * dp
            val box = listOf(
                RectF(right, above, right + labelWidth, above + labelHeight),
                RectF(left, above, left + labelWidth, above + labelHeight),
                RectF(right, below, right + labelWidth, below + labelHeight),
                RectF(left, below, left + labelWidth, below + labelHeight)
            ).firstOrNull { position ->
                position.left >= dp && position.right <= width - dp &&
                    position.top >= dp && position.bottom <= height - dp &&
                    occupied.none { RectF.intersects(it, position) }
            } ?: continue
            occupied += box
            val nearX = x.coerceIn(box.left, box.right)
            val nearY = y.coerceIn(box.top, box.bottom)
            canvas.drawLine(x + if (nearX > x) 4 * dp else -4 * dp, y, nearX, nearY, ink)
            canvas.drawRoundRect(box, 3 * dp, 3 * dp, backdrop)
            canvas.drawText(label.name, box.left + padding, box.top + padding / 2 - font.ascent, ink)
        }
    }
}
