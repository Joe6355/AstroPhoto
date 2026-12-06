package com.joe6355.astrophoto

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.joe6355.astrophoto.ui.AstroTopBar
import java.time.Instant
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

internal fun skyMapOffset(projection: FinderProjection, pixelsPerDegree: Float): Offset? {
    if (projection.distance >= 90) return null
    val norm = hypot(projection.right, projection.up)
    if (norm < 1e-6) return Offset.Zero
    val scale = projection.distance * pixelsPerDegree / norm
    return Offset((projection.right * scale).toFloat(), (-projection.up * scale).toFloat())
}

private data class SkyMapSegment(val target: PlannerTarget, val start: Offset, val end: Offset) {
    fun distanceFrom(point: Offset): Float {
        val line = end - start
        val delta = point - start
        val projection = (delta.x * line.x + delta.y * line.y) / line.getDistanceSquared().coerceAtLeast(1f)
        return (delta - line * projection.coerceIn(0f, 1f)).getDistance()
    }
}

@Composable
internal fun SkyMapScreen(place: PlannerPlace, now: Instant, correction: FinderCorrection?,
                          onBack: () -> Unit, onAim: (PlannerTarget) -> Unit) {
    var followPhone by rememberSaveable { mutableStateOf(true) }
    var azimuth by rememberSaveable { mutableDoubleStateOf(0.0) }
    var altitude by rememberSaveable { mutableDoubleStateOf(35.0) }
    val resumed = finderResumed()
    val attitude = rememberFinderAttitude(resumed && followPhone)
    val liveRotation = attitude.guideRotation(correction)
    val declination = skyDeclination(place, now)
    val live = liveRotation != null
    val heading by rememberUpdatedState(liveRotation?.let { finderHeading(it, declination) })
    fun stopFollowing() {
        heading?.let { (az, alt) ->
            azimuth = az
            altitude = alt
        }
        followPhone = false
    }
    val turns = if (live) LocalView.current.display?.rotation ?: 0 else 0
    val orientation = liveRotation ?: remember(azimuth, altitude) { finderOrientation(azimuth, altitude) }
    val magneticDeclination = if (live) declination else 0.0
    val stars = remember(place, now) { skyMapStars(place, now).filter { (_, position) -> position.altitude >= 0 } }
    val targets = remember(place, now) { PlannerTarget.entries.map { it to targetPosition(it, place, now) }
        .filter { (_, position) -> position.altitude >= 0 } }
    val figures = remember { PlannerTarget.entries.filter { it.pattern != null } }
    val accent = MaterialTheme.colorScheme.primary
    val ink = MaterialTheme.colorScheme.onSurface
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            AstroTopBar("Карта неба", onBack = onBack)
            Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text("За телефоном", style = MaterialTheme.typography.titleSmall)
                    val hint = when {
                        live && correction != null -> "Перекрестие — направление камеры · ${correction.source.label}"
                        live -> "Перекрестие — направление камеры"
                        else -> "Перетаскивайте карту"
                    }
                    Text(hint,
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = followPhone, onCheckedChange = { if (it) followPhone = true else stopFollowing() },
                    modifier = Modifier.semantics { contentDescription = "Карта за телефоном" })
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().clipToBounds().background(MaterialTheme.colorScheme.background)
                .testTag("live-sky-map")) {
                val density = LocalDensity.current
                val width = constraints.maxWidth.toFloat()
                val height = constraints.maxHeight.toFloat()
                val centre = Offset(width / 2, height / 2)
                // The short side spans 100° through the centre, with equal radial scale in both axes.
                val pixelsPerDegree = (minOf(width, height) / 100f).coerceAtLeast(1f)
                fun point(az: Double, alt: Double): Offset? =
                    skyMapOffset(projectFinderTarget(az, alt, magneticDeclination, orientation, turns), pixelsPerDegree)
                        ?.let { centre + it }

                val starPoints = stars.mapNotNull { (star, at) -> point(at.azimuth, at.altitude)?.let { star.id to (star to it) } }.toMap()
                val targetPoints = targets.mapNotNull { (target, at) -> point(at.azimuth, at.altitude)?.let { target to it } }
                    .filter { (_, position) -> position.x in 0f..width && position.y in 0f..height }
                val segments = figures.flatMap { target ->
                    checkNotNull(target.pattern).outlines.flatMap { outline ->
                        outline.zipWithNext().mapNotNull { (from, to) ->
                            val start = starPoints[from]?.second
                            val end = starPoints[to]?.second
                            if (start != null && end != null) SkyMapSegment(target, start, end) else null
                        }
                    }
                }
                val currentTargets by rememberUpdatedState(targetPoints)
                val currentSegments by rememberUpdatedState(segments)
                val currentAim by rememberUpdatedState(onAim)
                val pointHitRadius = with(density) { 16.dp.toPx() }
                val lineHitRadius = with(density) { 12.dp.toPx() }
                Canvas(Modifier.matchParentSize()
                    .pointerInput(pixelsPerDegree) {
                        detectDragGestures(onDragStart = { stopFollowing() }) { change, delta ->
                            change.consume()
                            azimuth = (azimuth - delta.x / pixelsPerDegree).mod(360.0)
                            altitude = (altitude + delta.y / pixelsPerDegree).coerceIn(-90.0, 90.0)
                        }
                    }
                    .pointerInput(pointHitRadius, lineHitRadius) {
                        detectTapGestures { tap ->
                            val point = currentTargets.minByOrNull { (_, position) -> (tap - position).getDistanceSquared() }
                                ?.takeIf { (_, position) -> (tap - position).getDistance() <= pointHitRadius }
                            val figure = currentSegments.minByOrNull { it.distanceFrom(tap) }
                                ?.takeIf { it.distanceFrom(tap) <= lineHitRadius }
                            (point?.first ?: figure?.target)?.let(currentAim)
                        }
                    }) {
                    (0..360 step 10).map { point(it.toDouble(), 0.0) }.zipWithNext().forEach { (a, b) ->
                        if (a != null && b != null) drawLine(ink.copy(alpha = .24f), a, b, 1.dp.toPx())
                    }
                    segments.forEach { (_, start, end) ->
                        drawLine(accent.copy(alpha = .5f), start, end, 1.dp.toPx())
                    }
                    starPoints.values.forEach { (star, position) ->
                        drawCircle(ink, (2.55f - star.magnitude * .42f).coerceAtLeast(.9f).dp.toPx(), position)
                    }
                    targetPoints.forEach { (target, position) ->
                        val radius = if (target.pattern == null) 5.dp else 7.dp
                        drawCircle(accent, radius.toPx(), position, style = Stroke(1.3.dp.toPx()))
                    }
                    if (live) drawFinderCrosshair(ink)
                }
                val labelSpace = minOf(maxWidth, 136.dp)
                val labelWidth = with(density) { labelSpace.toPx() }
                val labelHeight = with(density) { 44.dp.toPx() }
                val labelGap = with(density) { 10.dp.toPx() }
                val drawnLabels = mutableListOf<Offset>()
                val labelOrder = compareByDescending<Pair<PlannerTarget, Offset>> { it.first.pattern != null }
                    .thenBy { (_, position) -> (position - centre).getDistanceSquared() }
                targetPoints.sortedWith(labelOrder).forEach { (target, position) ->
                    val top = (position.y - labelHeight / 2).coerceIn(0f, (height - labelHeight).coerceAtLeast(0f))
                    val preferRight = position.x + labelGap + labelWidth <= width || position.x < width / 2
                    val (left, toRight) = listOf(preferRight, !preferRight).firstNotNullOfOrNull { right ->
                        val candidate = (if (right) position.x + labelGap else position.x - labelGap - labelWidth)
                            .coerceIn(0f, (width - labelWidth).coerceAtLeast(0f))
                        (candidate to right).takeIf {
                            drawnLabels.none { abs(it.x - candidate) < labelWidth && abs(it.y - top) < labelHeight }
                        }
                    } ?: return@forEach
                    drawnLabels += Offset(left, top)
                    Box(Modifier.offset { IntOffset(left.roundToInt(), top.roundToInt()) }.width(labelSpace),
                        contentAlignment = if (toRight) Alignment.CenterStart else Alignment.CenterEnd) {
                        Box(Modifier.heightIn(min = 44.dp).testTag("map-target-${target.name}")
                            .clickable(role = Role.Button) { onAim(target) }, contentAlignment = Alignment.Center) {
                            Surface(color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .88f),
                                shape = MaterialTheme.shapes.small) {
                                Text(target.label, Modifier.padding(horizontal = 8.dp, vertical = 5.dp), maxLines = 2,
                                    overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}
