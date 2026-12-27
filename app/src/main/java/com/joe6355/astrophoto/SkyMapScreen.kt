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
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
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
import com.joe6355.astrophoto.ui.AstroTextButton
import com.joe6355.astrophoto.ui.AstroTopBar
import com.joe6355.astrophoto.ui.screenEntrance
import io.github.cosinekitty.astronomy.Refraction
import io.github.cosinekitty.astronomy.Time
import io.github.cosinekitty.astronomy.Topocentric
import io.github.cosinekitty.astronomy.Vector
import io.github.cosinekitty.astronomy.horizon
import io.github.cosinekitty.astronomy.rotationEqjEqd
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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

internal fun PhotoMarker.positionAt(place: PlannerPlace, now: Instant): Topocentric = when (this) {
    is PhotoSkyObject -> targetPosition(target, place, now)
    is PhotoStarLabel -> {
        val time = Time.fromMillisecondsSince1970(now.toEpochMilli())
        val eq = rotationEqjEqd(time).rotate(Vector(direction.x, direction.y, direction.z, time)).toEquatorial()
        horizon(time, place.observer, eq.ra, eq.dec, Refraction.None)
    }
}

private data class VisibleSky(
    val stars: List<Pair<SkyMapStar, Topocentric>> = emptyList(),
    val targets: List<Pair<PlannerTarget, Topocentric>> = emptyList()
)

@Composable
internal fun SkyMapScreen(place: PlannerPlace, now: Instant, correction: FinderCorrection?,
                          onBack: () -> Unit, onAim: ((PlannerTarget) -> Unit)? = null, focus: PhotoMarker? = null) {
    val pin = remember(focus, place, now) { focus?.positionAt(place, now) }
    var followPhone by rememberSaveable { mutableStateOf(pin == null) }
    var azimuth by rememberSaveable { mutableDoubleStateOf(pin?.azimuth ?: 0.0) }
    var altitude by rememberSaveable { mutableDoubleStateOf(pin?.altitude ?: 35.0) }
    fun centreOn(position: Topocentric) {
        followPhone = false
        azimuth = position.azimuth
        altitude = position.altitude
    }
    val selectTarget: (PlannerTarget) -> Unit = onAim ?: { centreOn(targetPosition(it, place, now)) }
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
    val showBelow = pin != null && pin.altitude < 0
    val sky by key(place, showBelow) {
        produceState(remember { VisibleSky() }, now) {
            value = withContext(Dispatchers.Default) {
                VisibleSky(
                    skyMapStars(place, now).filter { (_, at) -> showBelow || at.altitude >= 0 },
                    plannerPositions(place, now).filter { (_, at) -> at.altitude >= 0 }
                )
            }
        }
    }
    val (stars, targets) = sky
    val edges = remember {
        buildList {
            PlannerTarget.entries.forEach { target ->
                target.pattern?.outlines?.forEach { outline ->
                    for (i in 1 until outline.size) add(Triple(target, outline[i - 1], outline[i]))
                }
            }
        }
    }
    val accent = MaterialTheme.colorScheme.primary
    val ink = MaterialTheme.colorScheme.onSurface
    Surface(Modifier.fillMaxSize().screenEntrance("map")) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            AstroTopBar("Карта неба", onBack = onBack, iconBack = pin != null) {
                if (!followPhone) AstroTextButton("На север", {
                    azimuth = 0.0
                    altitude = 35.0
                })
            }
            if (pin != null && focus != null) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).testTag("photo-map-focus")) {
                        Text(focus.title, color = accent, style = MaterialTheme.typography.titleMedium)
                        val status = if (showBelow) "Сейчас под горизонтом" else "Высота сейчас"
                        Text("${place.name} · $status ${pin.altitude.roundToInt()}°", style = MaterialTheme.typography.bodySmall)
                    }
                    AstroTextButton(onClick = { centreOn(pin) }) { Text("В центр") }
                }
            }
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

                val starPoints = buildMap {
                    for ((star, at) in stars) point(at.azimuth, at.altitude)?.let { put(star.id, star to it) }
                }
                val targetPoints = targets.mapNotNull { (target, at) ->
                    if (target == focus?.target) null else point(at.azimuth, at.altitude)
                        ?.takeIf { it.x in 0f..width && it.y in 0f..height }?.let { target to it }
                }
                val segments = edges.mapNotNull { (target, from, to) ->
                    val start = starPoints[from]?.second
                    val end = starPoints[to]?.second
                    if (start != null && end != null) SkyMapSegment(target, start, end) else null
                }
                val currentTargets by rememberUpdatedState(targetPoints)
                val currentSegments by rememberUpdatedState(segments)
                val currentAim by rememberUpdatedState(selectTarget)
                val pinnedPoint = pin?.let { point(it.azimuth, it.altitude) }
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
                    var previous = point(0.0, 0.0)
                    for (az in 10..360 step 10) {
                        val next = point(az.toDouble(), 0.0)
                        if (previous != null && next != null) drawLine(ink.copy(alpha = .24f), previous, next, 1.dp.toPx())
                        previous = next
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
                    pinnedPoint?.let {
                        drawCircle(accent.copy(alpha = .32f), 14.dp.toPx(), it)
                        drawCircle(accent, 12.dp.toPx(), it, style = Stroke(2.dp.toPx()))
                        drawCircle(ink, 2.dp.toPx(), it)
                    }
                    if (live) drawFinderCrosshair(ink)
                }
                val labelSeparation = 4.dp
                val labelLimit = if (maxWidth >= 280.dp) (maxWidth - labelSeparation) / 2 else maxWidth
                val labelSpace = minOf(labelLimit, maxOf(136.dp, 90.dp * density.fontScale))
                val labelWidth = with(density) { labelSpace.toPx() }
                val lineHeight = MaterialTheme.typography.labelMedium.lineHeight
                val labelHeight = with(density) { maxOf(48.dp.toPx(), 2 * lineHeight.toPx() + 10.dp.toPx()) }
                val labelGap = with(density) { 10.dp.toPx() }
                val separation = with(density) { labelSeparation.toPx() }
                val drawnLabels = mutableListOf<Offset>()
                val pinClearance = with(density) { 16.dp.toPx() }
                if (focus != null && pin != null && pinnedPoint != null &&
                    pinnedPoint.x in 0f..width && pinnedPoint.y in 0f..height) {
                    val left = (pinnedPoint.x - labelWidth / 2).coerceIn(0f, (width - labelWidth).coerceAtLeast(0f))
                    val desiredTop = if (pinnedPoint.y >= labelHeight + pinClearance)
                        pinnedPoint.y - labelHeight - pinClearance else pinnedPoint.y + pinClearance
                    val top = desiredTop.coerceIn(0f, (height - labelHeight).coerceAtLeast(0f))
                    drawnLabels += Offset(left, top)
                    Box(Modifier.offset { IntOffset(left.roundToInt(), top.roundToInt()) }
                        .width(labelSpace).heightIn(min = 48.dp).testTag("photo-map-pin")
                        .clickable(role = Role.Button) { centreOn(pin) }, contentAlignment = Alignment.Center) {
                        Surface(shape = MaterialTheme.shapes.small, color = accent) {
                            Text(focus.name, Modifier.padding(horizontal = 10.dp, vertical = 5.dp), maxLines = 2,
                                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onPrimary)
                        }
                    }
                }
                // A label at the centre must not disappear behind a more distant constellation.
                val labelOrder = compareByDescending<Pair<PlannerTarget, Offset>> { (_, position) ->
                    (position - centre).getDistanceSquared() <= pointHitRadius * pointHitRadius
                }.thenByDescending { it.first.pattern != null }
                    .thenBy { (_, position) -> (position - centre).getDistanceSquared() }
                targetPoints.sortedWith(labelOrder).forEach { (target, position) ->
                    val top = (position.y - labelHeight / 2).coerceIn(0f, (height - labelHeight).coerceAtLeast(0f))
                    val preferRight = position.x + labelGap + labelWidth <= width || position.x < width / 2
                    val (left, toRight) = listOf(preferRight, !preferRight).firstNotNullOfOrNull { right ->
                        val candidate = (if (right) position.x + labelGap else position.x - labelGap - labelWidth)
                            .coerceIn(0f, (width - labelWidth).coerceAtLeast(0f))
                        (candidate to right).takeIf {
                            (pinnedPoint == null || pinnedPoint.x !in candidate - pinClearance..candidate + labelWidth + pinClearance ||
                                pinnedPoint.y !in top - pinClearance..top + labelHeight + pinClearance) &&
                            drawnLabels.none {
                                abs(it.x - candidate) < labelWidth + separation &&
                                    abs(it.y - top) < labelHeight + separation
                            }
                        }
                    } ?: return@forEach
                    drawnLabels += Offset(left, top)
                    Box(Modifier.offset { IntOffset(left.roundToInt(), top.roundToInt()) }.width(labelSpace),
                        contentAlignment = if (toRight) Alignment.CenterStart else Alignment.CenterEnd) {
                        Box(Modifier.heightIn(min = 48.dp).testTag("map-target-${target.name}")
                            .clickable(role = Role.Button) { selectTarget(target) }, contentAlignment = Alignment.Center) {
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
