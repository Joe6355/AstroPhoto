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
import androidx.compose.foundation.layout.widthIn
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

@Composable
internal fun SkyMapScreen(place: PlannerPlace, now: Instant, onBack: () -> Unit, onAim: (PlannerTarget) -> Unit) {
    var followPhone by rememberSaveable { mutableStateOf(true) }
    var azimuth by rememberSaveable { mutableDoubleStateOf(0.0) }
    var altitude by rememberSaveable { mutableDoubleStateOf(35.0) }
    val resumed = finderResumed()
    val reading = rememberFinderAttitude(resumed && followPhone) as? FinderAttitude.Reading
    val live = followPhone && reading?.reliable == true
    val declination = skyDeclination(place, now)
    val turns = if (live) LocalView.current.display?.rotation ?: 0 else 0
    val orientation = if (live) requireNotNull(reading).rotation else remember(azimuth, altitude) { finderOrientation(azimuth, altitude) }
    val magneticDeclination = if (live) declination else 0.0
    val stars = remember(place, now) { skyMapStars(place, now).filter { (_, position) -> position.altitude >= 0 } }
    val targets = remember(place, now) { PlannerTarget.entries.map { it to targetPosition(it, place, now) }
        .filter { (_, position) -> position.altitude >= 0 } }
    val accent = MaterialTheme.colorScheme.primary
    val ink = MaterialTheme.colorScheme.onSurface
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            AstroTopBar("Карта неба", onBack = onBack)
            Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text("За телефоном", style = MaterialTheme.typography.titleSmall)
                    Text(if (live) "Коснитесь объекта, чтобы навестись" else "Перетаскивайте карту",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = followPhone, onCheckedChange = { followPhone = it },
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
                fun point(az: Double, alt: Double): Offset? {
                    val projected = projectFinderTarget(az, alt, magneticDeclination, orientation, turns)
                    if (projected.distance >= 90) return null
                    val norm = hypot(projected.right, projected.up)
                    if (norm < 1e-6) return centre
                    val scale = projected.distance * pixelsPerDegree / norm
                    return centre + Offset((projected.right * scale).toFloat(), (-projected.up * scale).toFloat())
                }

                val starPoints = stars.mapNotNull { (star, at) -> point(at.azimuth, at.altitude)?.let { star.id to (star to it) } }.toMap()
                val targetPoints = targets.mapNotNull { (target, at) -> point(at.azimuth, at.altitude)?.let { target to it } }
                    .filter { (_, position) -> position.x in 0f..width && position.y in 0f..height }
                val currentTargets by rememberUpdatedState(targetPoints)
                val currentAim by rememberUpdatedState(onAim)
                val hitRadius = with(density) { 28.dp.toPx() }
                Canvas(Modifier.matchParentSize()
                    .pointerInput(pixelsPerDegree) {
                        detectDragGestures { change, delta ->
                            change.consume()
                            followPhone = false
                            azimuth = (azimuth - delta.x / pixelsPerDegree).mod(360.0)
                            altitude = (altitude + delta.y / pixelsPerDegree).coerceIn(-85.0, 85.0)
                        }
                    }
                    .pointerInput(hitRadius) {
                        detectTapGestures { tap ->
                            currentTargets.minByOrNull { (_, position) -> (tap - position).getDistance() }
                                ?.takeIf { (_, position) -> (tap - position).getDistance() <= hitRadius }
                                ?.let { (target, _) -> currentAim(target) }
                        }
                    }) {
                    (0..360 step 10).map { point(it.toDouble(), 0.0) }.zipWithNext().forEach { (a, b) ->
                        if (a != null && b != null) drawLine(ink.copy(alpha = .24f), a, b, 1.dp.toPx())
                    }
                    skyMapOutlines.forEach { outline ->
                        outline.zipWithNext().forEach { (from, to) ->
                            val a = starPoints[from]?.second
                            val b = starPoints[to]?.second
                            if (a != null && b != null) drawLine(accent.copy(alpha = .34f), a, b, 1.dp.toPx())
                        }
                    }
                    starPoints.values.forEach { (star, position) ->
                        drawCircle(ink, (2.55f - star.magnitude * .42f).coerceAtLeast(.9f).dp.toPx(), position)
                    }
                    targetPoints.forEach { (_, position) -> drawCircle(accent, 5.dp.toPx(), position, style = Stroke(1.3.dp.toPx())) }
                }
                val labelWidth = with(density) { 136.dp.toPx() }
                val labelHeight = with(density) { 44.dp.toPx() }
                val drawnLabels = mutableListOf<Offset>()
                targetPoints.sortedBy { (_, position) -> (position - centre).getDistance() }.forEach { (target, position) ->
                    val left = (position.x + with(density) { 9.dp.toPx() }).coerceAtMost((width - labelWidth).coerceAtLeast(0f))
                    val top = (position.y - labelHeight / 2).coerceIn(0f, (height - labelHeight).coerceAtLeast(0f))
                    if (drawnLabels.none { abs(it.x - left) < labelWidth && abs(it.y - top) < labelHeight }) {
                        drawnLabels += Offset(left, top)
                        Box(Modifier.offset { IntOffset(left.roundToInt(), top.roundToInt()) }.widthIn(max = 136.dp)
                            .testTag("map-target-${target.name}").heightIn(min = 44.dp)
                            .clickable(role = Role.Button) { onAim(target) },
                            contentAlignment = Alignment.CenterStart) {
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
