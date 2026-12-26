package com.joe6355.astrophoto

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.time.Instant
import kotlin.math.*

internal data class CaptureMotionPlan(val firstMs: Long, val lastMs: Long)

internal fun captureMotionPlan(exposureNs: Long, series: Boolean, count: Int, delaySeconds: Int,
                               timerSeconds: Int): CaptureMotionPlan {
    val timer = if (series) timerSeconds.coerceAtLeast(0) else 0
    return CaptureMotionPlan(timer * 1000L,
        estimatedSeriesDurationMillis(exposureNs, if (series) count.coerceAtLeast(1) else 1, delaySeconds, timer))
}

internal data class MotionSample(val ms: Long, val azimuth: Double, val altitude: Double)

internal fun sampleMotion(guide: SkyGuide, now: Instant, plan: CaptureMotionPlan,
                          check: () -> Unit = {}): List<MotionSample> {
    val span = plan.lastMs - plan.firstMs
    val steps = ceil(span / 120_000.0).toInt().coerceIn(2, 180)
    return List(steps + 1) { i ->
        check()
        val ms = plan.firstMs + span * i / steps
        val pos = targetPosition(guide.target, guide.place, now.plusMillis(ms))
        MotionSample(ms, pos.azimuth, pos.altitude)
    }
}

internal data class ProjectedMotion(val path: List<FinderProjection>, val label: String, val warning: Boolean)

private fun motionDuration(ms: Long) = if (ms < 1000) "$ms мс" else formatSeriesDuration(ms)

private fun angularShift(start: MotionSample, end: MotionSample): String {
    val a = Math.toRadians(start.altitude)
    val b = Math.toRadians(end.altitude)
    val dot = sin(a) * sin(b) + cos(a) * cos(b) * cos(Math.toRadians(end.azimuth - start.azimuth))
    val seconds = Math.toDegrees(acos(dot.coerceIn(-1.0, 1.0))) * 3600
    return when {
        seconds < 1 -> "< 1″"
        seconds < 60 -> "${seconds.roundToInt()}″"
        else -> "${(seconds / 60).roundToInt()}′"
    }
}

internal fun projectMotion(samples: List<MotionSample>, jpeg: FinderOptics?, rotation: FloatArray?,
                           displayTurns: Int, declination: Double): ProjectedMotion {
    require(samples.isNotEmpty())
    val path = if (rotation == null) emptyList() else samples.map {
        projectFinderTarget(it.azimuth, it.altitude, declination, rotation, displayTurns)
    }
    val time = "≈ " + motionDuration(samples.last().ms)
    val below = samples.indexOfFirst { it.altitude < 0 }
    fun warning(at: Int, reason: String, fraction: Double = 1.0): ProjectedMotion {
        val ms = if (at == 0) samples[0].ms else samples[at - 1].ms +
            ((samples[at].ms - samples[at - 1].ms) * fraction.coerceIn(0.0, 1.0)).roundToLong()
        val whenText = if (ms == 0L) "" else " · ≈ " + motionDuration(ms)
        return ProjectedMotion(path.take(at + 1), reason + whenText, true)
    }
    fun horizonWarning(): ProjectedMotion {
        val previous = samples.getOrNull(below - 1)?.altitude
        val fraction = if (previous == null) 0.0 else previous / (previous - samples[below].altitude)
        return warning(below, "За горизонтом", fraction)
    }
    if (jpeg == null || rotation == null) {
        if (below >= 0) return horizonWarning()
        val estimate = angularShift(samples.first(), samples.last())
        val scope = if (rotation == null) "без направления" else "предпросмотр"
        return ProjectedMotion(path, "$time · $estimate · $scope", false)
    }
    val swapped = (jpeg.sensorTurns - displayTurns).mod(2) != 0
    val width = (if (swapped) jpeg.height else jpeg.width).toFloat()
    val height = (if (swapped) jpeg.width else jpeg.height).toFloat()
    val offsets = path.map { jpeg.offset(it, width, height, displayTurns) }
    for (i in samples.indices) {
        if (i == below) return horizonWarning()
        val offset = offsets[i]
        if (i == 0 && (offset == null || abs(offset.first) >= width / 2 || abs(offset.second) >= height / 2))
            return warning(i, "Вне кадра")
        if (offset == null) return warning(i, "За краем кадра")
        if (abs(offset.first) >= width / 2 || abs(offset.second) >= height / 2) {
            val prev = checkNotNull(offsets[i - 1])
            fun hit(from: Float, to: Float, limit: Float) = if (abs(to) < limit) 1.0
                else ((sign(to) * limit - from) / (to - from)).toDouble()
            return warning(i, "За краем кадра", minOf(hit(prev.first, offset.first, width / 2),
                hit(prev.second, offset.second, height / 2)))
        }
    }
    val start = checkNotNull(offsets.first())
    val end = checkNotNull(offsets.last())
    val dx = end.first - start.first
    val dy = end.second - start.second
    val distance = hypot(dx, dy)
    val drift = if (distance < 1f) "сдвиг < 1 пикс." else {
        val arrow = listOf("→", "↘", "↓", "↙", "←", "↖", "↑", "↗")[(atan2(dy, dx) * 4 / PI).roundToInt().mod(8)]
        "$arrow ${distance.roundToInt()} пикс. в JPEG"
    }
    return ProjectedMotion(path, "$time  ·  $drift", false)
}

@Composable
internal fun BoxScope.MotionOverlay(guide: SkyGuide, now: Instant, plan: CaptureMotionPlan, frame: FinderFrame,
                                     rotation: FloatArray?, turns: Int, declination: Double) {
    // Recompute the ephemeris on clock ticks only. A sensor update just reprojects the same track.
    val track by key(guide, plan) {
        produceState<List<MotionSample>?>(null, now) {
            value = withContext(Dispatchers.Default) {
                try { sampleMotion(guide, now, plan) { ensureActive() } }
                catch (_: io.github.cosinekitty.astronomy.InternalError) { emptyList() }
            }
        }
    }
    val points = track ?: return
    val motion = if (points.isEmpty()) null else projectMotion(points, frame.jpegOptics, rotation, turns, declination)
    val accent = if (motion?.warning == true) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.tertiary
    val optics = frame.optics
    if (motion != null && optics != null && motion.path.size > 1) Canvas(Modifier.fillMaxSize().clipToBounds()) {
        val line = Path()
        var last: Offset? = null
        for (sample in motion.path) {
            val (dx, dy) = optics.offset(sample, size.width, size.height, turns) ?: break
            if (abs(dx) > size.width * 4 || abs(dy) > size.height * 4) break
            val point = center + Offset(dx, dy)
            if (last == null) line.moveTo(point.x, point.y) else line.lineTo(point.x, point.y)
            last = point
        }
        drawPath(line, Color.Black.copy(alpha = .8f), style = Stroke(5.dp.toPx(), cap = StrokeCap.Round))
        drawPath(line, accent, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round))
        last?.let {
            drawCircle(Color.Black, 5.dp.toPx(), it)
            drawCircle(accent, 3.5.dp.toPx(), it)
        }
    }
    Text(motion?.label ?: "Прогноз недоступен", Modifier.align(Alignment.Center).offset(y = (-40).dp)
        .testTag("camera-motion-forecast").background(Color.Black.copy(alpha = .85f), RoundedCornerShape(8.dp))
        .padding(horizontal = 10.dp, vertical = 4.dp), color = if (motion?.warning == true) Color(0xffffb19f) else Color.White,
        style = MaterialTheme.typography.labelMedium)
}
