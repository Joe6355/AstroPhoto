package com.joe6355.astrophoto

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF

/** Draws screen-sized labels at points expressed in original, unrotated image coordinates. */
internal class PhotoStarOverlay {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xffd3f4ff.toInt() }
    private val backdrop = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xe6101a23.toInt() }

    private data class Mark(val point: PointF, val name: String)

    fun draw(canvas: Canvas, labels: List<PhotoStarLabel>, source: PhotoRegionSource, viewport: PhotoViewport,
        width: Float, height: Float, dp: Float, textSize: Float) {
        ink.textSize = textSize
        ink.strokeWidth = dp
        val font = ink.fontMetrics
        val padding = 4 * dp
        val gap = 9 * dp
        val labelHeight = font.descent - font.ascent + padding
        val raw = FloatArray(2)
        val showCatalogueNumbers = viewport.zoom >= 1.7f || labels.all { it.name.startsWith("HIP ") }
        val marks = labels.mapNotNull { label ->
            if (!showCatalogueNumbers && label.name.startsWith("HIP ")) return@mapNotNull null
            raw[0] = label.x * source.rawSize.width
            raw[1] = label.y * source.rawSize.height
            source.orientationMatrix.mapPoints(raw)
            val x = viewport.translation.x + raw[0] * viewport.scale
            val y = viewport.translation.y + raw[1] * viewport.scale
            if (x in 0f..width && y in 0f..height) Mark(PointF(x, y), label.name) else null
        }
        val placed = mutableListOf<Pair<Mark, RectF>>()
        for (mark in marks) {
            val x = mark.point.x
            val y = mark.point.y
            val labelWidth = ink.measureText(mark.name) + 2 * padding
            val choices = listOf(
                PointF(x + gap, y - labelHeight - 2 * dp),
                PointF(x - gap - labelWidth, y - labelHeight - 2 * dp),
                PointF(x + gap, y + 2 * dp),
                PointF(x - gap - labelWidth, y + 2 * dp),
                PointF(x - labelWidth / 2, y - gap - labelHeight),
                PointF(x - labelWidth / 2, y + gap)
            )
            val box = choices.asSequence().map { RectF(it.x, it.y, it.x + labelWidth, it.y + labelHeight) }
                .firstOrNull { position ->
                    position.left >= dp && position.right <= width - dp &&
                        position.top >= dp && position.bottom <= height - dp &&
                        placed.none { RectF.intersects(it.second, position) } &&
                        marks.none { other ->
                            val p = other.point
                            p.x in position.left - padding..position.right + padding &&
                                p.y in position.top - padding..position.bottom + padding
                        }
                } ?: continue
            placed += mark to box
        }
        for ((mark, box) in placed) {
            val x = mark.point.x
            val y = mark.point.y
            canvas.drawLine(x, y, x.coerceIn(box.left, box.right), y.coerceIn(box.top, box.bottom), ink)
        }
        for (mark in marks) {
            val x = mark.point.x
            val y = mark.point.y
            canvas.drawCircle(x, y, 4 * dp, backdrop)
            ink.style = Paint.Style.STROKE
            canvas.drawCircle(x, y, 3 * dp, ink)
            ink.style = Paint.Style.FILL
        }
        for ((mark, box) in placed) {
            canvas.drawRoundRect(box, 3 * dp, 3 * dp, backdrop)
            canvas.drawText(mark.name, box.left + padding, box.top + padding / 2 - font.ascent, ink)
        }
    }
}
