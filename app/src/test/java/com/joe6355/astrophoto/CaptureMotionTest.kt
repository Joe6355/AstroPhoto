package com.joe6355.astrophoto

import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class CaptureMotionTest {
    private val optics = FinderOptics(1_000.0, 1_000.0, 1200, 800, 0)
    private val north = finderOrientation(0.0, 0.0)

    @Test fun timingUsesOnlyPausesBetweenFramesAndActualStartOfExposure() {
        assertEquals(CaptureMotionPlan(0, 1001), captureMotionPlan(1_000_500_000, false, 300, 10, 5))
        assertEquals(CaptureMotionPlan(5_000, 39_000), captureMotionPlan(10_000_000_000, true, 3, 2, 5))
        assertEquals(CaptureMotionPlan(2_000, 3_000), captureMotionPlan(1_000_000_000, true, 1, 60, 2))
    }

    @Test fun projectionsRespectMagneticCorrectionRotationAndJpegDimensions() {
        val samples = listOf(MotionSample(0, 12.0, 0.0), MotionSample(60_000, 13.0, 0.0))
        val upright = projectMotion(samples, optics, north, 0, 12.0)
        // 1000 * tan(1 degree) = 17.455 pixels.
        assertFalse(upright.warning)
        assertTrue(upright.label, upright.label.contains("→ 17 пикс."))
        val turned = projectMotion(samples, optics, north, 1, 12.0)
        assertTrue(turned.label, turned.label.contains("↑ 17 пикс."))
        assertTrue(projectMotion(samples, null, north, 0, 12.0).label.contains("предпросмотр"))
        val angularOnly = projectMotion(samples, optics, null, 0, 0.0)
        assertTrue(angularOnly.label.contains("60′"))
        assertTrue(angularOnly.path.isEmpty())
        assertTrue(projectMotion(listOf(MotionSample(125, 0.0, 0.0)), optics, north, 0, 0.0).label.contains("125 мс"))
    }

    @Test fun firstExitIsReportedEvenIfTheTrackReentersTheFrame() {
        val samples = listOf(MotionSample(0, 0.0, 10.0), MotionSample(60_000, 40.0, 10.0),
            MotionSample(120_000, 0.0, 10.0))
        val edge = projectMotion(samples, optics, north, 0, 0.0)
        assertTrue(edge.warning)
        assertEquals(2, edge.path.size)
        assertTrue(edge.label.contains("краем"))
        val below = projectMotion(listOf(MotionSample(0, 0.0, -0.5)), optics, north, 0, 0.0)
        assertTrue(below.warning)
        assertTrue(below.label.contains("горизонтом"))
        val crossing = projectMotion(listOf(MotionSample(0, 0.0, 1.0),
            MotionSample(60_000, 0.0, -1.0)), optics, north, 0, 0.0)
        assertTrue(crossing.label, crossing.label.contains("30 сек"))
        assertTrue(projectMotion(listOf(MotionSample(0, 180.0, 25.0)), optics, north, 0, 0.0).warning)
    }

    @Test fun ephemerisCoversBothEndpointsAndBoundsWorkForLongSeries() {
        val guide = SkyGuide(plannerCities.first(), PlannerTarget.POLARIS)
        val now = Instant.parse("2026-12-26T14:00:00Z")
        val plan = CaptureMotionPlan(5_000, 40_005_000)
        val track = sampleMotion(guide, now, plan)
        assertEquals(plan.firstMs, track.first().ms)
        assertEquals(plan.lastMs, track.last().ms)
        assertEquals(181, track.size)
        assertEquals(targetPosition(guide.target, guide.place, now.plusMillis(plan.lastMs)).azimuth, track.last().azimuth, 1e-8)
        assertTrue(track.all { it.altitude > 0 })
    }
}
