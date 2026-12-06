package com.joe6355.astrophoto

import java.time.Instant
import kotlin.math.abs
import kotlin.math.cos

internal data class StarExposureTiming(
    val startElapsedNanos: Long,
    val exposureNanos: Long,
    val completedElapsedNanos: Long,
    val hardwareClockMatches: Boolean
)

internal data class StarExposurePose(val orientation: FloatArray, val instant: Instant)

/** Collect readings during one exposure. With an unknown camera clock, require the whole capture to be steady. */
internal class StarExposureSamples(private val startedNanos: Long, private val startedAt: Instant) {
    private val samples = mutableListOf<FinderAttitude.Reading>()

    fun add(reading: FinderAttitude.Reading) {
        if (samples.size < 4096 && reading.elapsedNanos > (samples.lastOrNull()?.elapsedNanos ?: 0)) samples += reading
    }

    fun pose(timing: StarExposureTiming): StarExposurePose? {
        if (timing.exposureNanos <= 0 || timing.startElapsedNanos < startedNanos - maxSensorGap ||
            timing.startElapsedNanos > timing.completedElapsedNanos) return null
        val exposureEnd = timing.startElapsedNanos + timing.exposureNanos
        val start = if (timing.hardwareClockMatches) timing.startElapsedNanos else startedNanos
        val end = if (timing.hardwareClockMatches) exposureEnd else timing.completedElapsedNanos
        val middle = timing.startElapsedNanos + timing.exposureNanos / 2
        if (end < start || middle > timing.completedElapsedNanos + maxSensorGap) return null
        val startIndex = samples.indexOfLast { it.elapsedNanos <= start }.coerceAtLeast(0)
        val endIndex = samples.indexOfFirst { it.elapsedNanos >= end }.let { if (it < 0) samples.lastIndex else it }
        if (endIndex <= startIndex) return null
        val window = samples.subList(startIndex, endIndex + 1)
        if (abs(window.first().elapsedNanos - start) > maxSensorGap || abs(window.last().elapsedNanos - end) > maxSensorGap ||
            window.zipWithNext().any { (a, b) -> b.elapsedNanos - a.elapsedNanos > maxSensorGap }) return null
        val closest = window.minBy { abs(it.elapsedNanos - middle) }
        if (window.any { !stablePose(closest.rotation, it.rotation) }) return null
        return StarExposurePose(closest.rotation, startedAt.plusNanos(middle - startedNanos))
    }

    private fun stablePose(a: FloatArray, b: FloatArray): Boolean {
        // For orthogonal matrices the trace of the relative rotation is 1 + 2*cos(angle).
        val trace = a.indices.sumOf { a[it].toDouble() * b[it] }
        return trace >= minimumTrace
    }

    private companion object {
        const val maxSensorGap = 300_000_000L
        val minimumTrace = 1 + 2 * cos(Math.toRadians(0.75))
    }
}
