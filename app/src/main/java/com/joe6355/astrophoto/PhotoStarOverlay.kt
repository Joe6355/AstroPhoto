package com.joe6355.astrophoto

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface

internal fun PhotoStarSolution.showCatalogueNumbers(zoom: Float) =
    zoom >= 1.7f || labels.all { it.name.startsWith("HIP ") }

/** Draws outlines and screen-sized labels at points in the original, unrotated photo. */
internal class PhotoStarOverlay {
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xffd3f4ff.toInt() }
    private val objectInk = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xffffd491.toInt() }
    private val backdrop = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xe6101a23.toInt() }
    private val figureLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xdb84efd1.toInt()
        strokeCap = Paint.Cap.ROUND
    }
    private val figureShadow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xdd142a2c.toInt()
        strokeCap = Paint.Cap.ROUND
    }
    private val figureText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xffabf8e1.toInt()
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }

    private data class Mark(val point: PointF, val marker: PhotoMarker, val dimmed: Boolean = false) {
        val name get() = marker.name
        val projected get() = marker is PhotoSkyObject
    }
    private var titleHits = emptyList<Pair<String, RectF>>()
    private var labelHits = emptyList<Pair<Mark, RectF>>()
    private var pointHits = emptyList<Mark>()
    private var unit = 1f

    // Use only geometry from the current draw. A printed name always wins over a nearby marker.
    fun markerAt(x: Float, y: Float): PhotoMarker? {
        if (titleHits.any { it.second.contains(x, y) }) return null
        labelHits.firstOrNull { it.second.contains(x, y) }?.let { return it.first.marker }
        fun distance(mark: Mark) = PointF.length(x - mark.point.x, y - mark.point.y)
        pointHits.minByOrNull(::distance)?.takeIf { distance(it) <= 10 * unit }?.let { return it.marker }
        if (figureAt(x, y) != null) return null
        fun gap(box: RectF) = PointF.length(x - x.coerceIn(box.left, box.right), y - y.coerceIn(box.top, box.bottom))
        return labelHits.minByOrNull { gap(it.second) }?.takeIf { gap(it.second) <= 5 * unit }?.first?.marker
    }

    fun figureAt(x: Float, y: Float): String? =
        titleHits.firstOrNull { (_, bounds) -> bounds.contains(x, y) }?.first ?:
            titleHits.firstOrNull { (_, b) -> x in b.left - 4 * unit..b.right + 4 * unit &&
                y in b.top - 4 * unit..b.bottom + 4 * unit }?.first

    fun draw(canvas: Canvas, solution: PhotoStarSolution, source: PhotoRegionSource, viewport: PhotoViewport,
        width: Float, height: Float, dp: Float, textSize: Float, selectedFigure: String? = null,
        includeStars: Boolean = true, includeLines: Boolean = true, includeObjects: Boolean = false) {
        ink.textSize = textSize
        ink.strokeWidth = dp
        objectInk.textSize = textSize
        objectInk.strokeWidth = dp
        figureText.textSize = textSize
        figureLine.strokeWidth = 1.5f * dp
        figureShadow.strokeWidth = 3.5f * dp
        val font = ink.fontMetrics
        val padding = 4 * dp
        val gap = 9 * dp
        val labelHeight = font.descent - font.ascent + padding
        val raw = FloatArray(2)
        fun screenPoint(x: Float, y: Float): PointF {
            raw[0] = x * source.rawSize.width
            raw[1] = y * source.rawSize.height
            source.orientationMatrix.mapPoints(raw)
            return PointF(viewport.translation.x + raw[0] * viewport.scale,
                viewport.translation.y + raw[1] * viewport.scale)
        }
        fun isVisible(point: PointF) = point.x in 0f..width && point.y in 0f..height

        val labels = if (includeStars) solution.labels else emptyList()
        val highlighted = solution.figures.firstOrNull { it.name == selectedFigure }
        val selectedPoints = highlighted?.lines.orEmpty().flatMap { listOf(it.start, it.end) }.toSet()
        val showCatalogueNumbers = solution.showCatalogueNumbers(viewport.zoom)
        val objects = if (includeObjects) solution.objects.mapNotNull { obj ->
            screenPoint(obj.point.x, obj.point.y).takeIf(::isVisible)?.let { Mark(it, obj) }
        } else emptyList()
        val marks = objects + labels.mapNotNull { label ->
            if (!showCatalogueNumbers && label.name.startsWith("HIP ")) return@mapNotNull null
            screenPoint(label.x, label.y).takeIf(::isVisible)?.let {
                Mark(it, label, highlighted != null && PhotoPoint(label.x, label.y) !in selectedPoints)
            }
        }
        val figures = solution.figures.map { figure ->
            figure.name to figure.lines.map { (start, end) ->
                screenPoint(start.x, start.y) to screenPoint(end.x, end.y)
            }
        }
        val nodes = marks.map { it.point } + figures.flatMap { (_, lines) ->
            lines.flatMap { (start, end) -> listOf(start, end) }.filter(::isVisible)
        }
        val occupied = mutableListOf<RectF>()
        fun placeLabel(choices: List<PointF>, labelWidth: Float, heightOfLabel: Float): RectF? {
            val box = choices.asSequence().map { RectF(it.x, it.y, it.x + labelWidth, it.y + heightOfLabel) }
                .firstOrNull { position ->
                    position.left >= dp && position.right <= width - dp &&
                        position.top >= dp && position.bottom <= height - dp &&
                        occupied.none { RectF.intersects(it, position) } &&
                        nodes.none { point ->
                            point.x in position.left - padding..position.right + padding &&
                                point.y in position.top - padding..position.bottom + padding
                        }
                }
            if (box != null) occupied += box
            return box
        }

        val figureFont = figureText.fontMetrics
        val titleHeight = figureFont.descent - figureFont.ascent + padding
        val titles = figures.mapNotNull { (name, lines) ->
            val dimmed = highlighted != null && name != highlighted.name
            figureLine.alpha = if (dimmed) 72 else 219
            figureShadow.alpha = if (dimmed) 74 else 221
            figureLine.strokeWidth = if (name == highlighted?.name) 2.4f * dp else 1.5f * dp
            val visible = lines.flatMap { (start, end) -> listOf(start, end) }.distinct().filter(::isVisible)
            if (includeLines) {
                for ((start, end) in lines) {
                    canvas.drawLine(start.x, start.y, end.x, end.y, figureShadow)
                    canvas.drawLine(start.x, start.y, end.x, end.y, figureLine)
                }
                for (point in visible) canvas.drawCircle(point.x, point.y, 1.7f * dp, figureLine)
            }
            if (visible.size < 2) return@mapNotNull null
            val left = visible.minOf { it.x }
            val right = visible.maxOf { it.x }
            val top = visible.minOf { it.y }
            val bottom = visible.maxOf { it.y }
            val titleWidth = figureText.measureText(name) + 2 * padding
            val centreX = ((left + right - titleWidth) / 2).coerceIn(dp, maxOf(dp, width - titleWidth - dp))
            val centreY = (top + bottom - titleHeight) / 2
            val choices = listOf(
                PointF(centreX, top - titleHeight - gap), PointF(centreX, bottom + gap),
                PointF(right + gap, centreY), PointF(left - titleWidth - gap, centreY),
                PointF(centreX, centreY)
            )
            placeLabel(choices, titleWidth, titleHeight)?.let { name to it }
        }
        unit = dp
        titleHits = titles
        pointHits = marks

        fun markInk(mark: Mark): Paint {
            backdrop.alpha = if (mark.dimmed) 100 else 230
            return (if (mark.projected) objectInk else ink).apply { alpha = if (mark.dimmed) 88 else 255 }
        }

        val placed = mutableListOf<Pair<Mark, RectF>>()
        for (mark in marks) {
            val x = mark.point.x
            val y = mark.point.y
            val labelWidth = markInk(mark).measureText(mark.name) + 2 * padding
            val choices = listOf(
                PointF(x + gap, y - labelHeight - 2 * dp),
                PointF(x - gap - labelWidth, y - labelHeight - 2 * dp),
                PointF(x + gap, y + 2 * dp),
                PointF(x - gap - labelWidth, y + 2 * dp),
                PointF(x - labelWidth / 2, y - gap - labelHeight),
                PointF(x - labelWidth / 2, y + gap)
            )
            val box = placeLabel(choices, labelWidth, labelHeight) ?: continue
            placed += mark to box
        }
        labelHits = placed
        for ((mark, box) in placed) {
            val x = mark.point.x
            val y = mark.point.y
            canvas.drawLine(x, y, x.coerceIn(box.left, box.right), y.coerceIn(box.top, box.bottom), markInk(mark))
        }
        for (mark in marks) {
            val paint = markInk(mark)
            val x = mark.point.x
            val y = mark.point.y
            paint.style = Paint.Style.STROKE
            if (mark.projected) {
                val radius = 4 * dp
                canvas.save()
                canvas.rotate(45f, x, y)
                canvas.drawRect(x - radius, y - radius, x + radius, y + radius, backdrop)
                canvas.drawRect(x - radius, y - radius, x + radius, y + radius, paint)
                canvas.restore()
            } else {
                canvas.drawCircle(x, y, 4 * dp, backdrop)
                canvas.drawCircle(x, y, 3 * dp, paint)
            }
            paint.style = Paint.Style.FILL
        }
        for ((mark, box) in placed) {
            val paint = markInk(mark)
            canvas.drawRoundRect(box, 3 * dp, 3 * dp, backdrop)
            canvas.drawText(mark.name, box.left + padding, box.top + padding / 2 - font.ascent, paint)
        }
        for ((name, box) in titles) {
            val dimmed = highlighted != null && name != highlighted.name
            backdrop.alpha = if (dimmed) 100 else 230
            figureText.alpha = if (dimmed) 110 else 255
            canvas.drawRoundRect(box, 3 * dp, 3 * dp, backdrop)
            canvas.drawText(name, box.left + padding, box.top + padding / 2 - figureFont.ascent, figureText)
        }
    }
}
