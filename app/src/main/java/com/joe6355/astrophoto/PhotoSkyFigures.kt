package com.joe6355.astrophoto

import io.github.cosinekitty.astronomy.Time
import kotlin.math.cos

internal data class PhotoSkyLine(val start: PhotoPoint, val end: PhotoPoint)
internal data class PhotoSkyFigure(val name: String, val lines: List<PhotoSkyLine>)

private val figureStarDirections: Map<Int, StarRay> by lazy {
    val epoch = Time(0.0)
    SkyPattern.entries.flatMap { pattern -> pattern.outlines.flatMap { it } }.distinct().associateWith { id ->
        val direction = skyMapStarDirection(id).toVector(epoch)
        StarRay(direction.x, direction.y, direction.z)
    }
}

// The map and the photo solver use different catalogues of J2000 positions.
internal val samePhotoStar = cos(Math.toRadians(0.035))

internal val PlannerTarget.photoFigureLabel: String get() = when (pattern) {
    SkyPattern.BIG_DIPPER -> "Большая Медведица"
    SkyPattern.NORTHERN_CROSS -> "Лебедь"
    SkyPattern.LEO_SICKLE -> "Лев"
    else -> label
}

internal fun photoSkyFigures(catalogue: List<StarRay>, measured: Map<Int, PhotoPoint>): List<PhotoSkyFigure> {
    val vertices = figureStarDirections.mapNotNull { (id, position) ->
        val closest = measured.keys.maxByOrNull { catalogue[it] dot position } ?: return@mapNotNull null
        if ((catalogue[closest] dot position) >= samePhotoStar) id to measured.getValue(closest) else null
    }.toMap()

    return PlannerTarget.entries.mapNotNull { target ->
        val pattern = target.pattern ?: return@mapNotNull null
        val lines = pattern.outlines.flatMap { outline ->
            outline.zipWithNext().mapNotNull { (first, second) ->
                val start = vertices[first]
                val end = vertices[second]
                if (start != null && end != null) PhotoSkyLine(start, end) else null
            }
        }
        if (lines.size < 2) return@mapNotNull null
        PhotoSkyFigure(target.photoFigureLabel, lines)
    }
}
