package com.joe6355.astrophoto

import org.junit.Assert.*
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs

class NightPlannerTest {
    private val yekaterinburg = plannerCities.first()
    private val december = LocalDate.of(2026, 12, 3)

    @Test fun astronomicalDarknessAndMoonriseMatchUsnoAcrossMidnight() {
        val night = calculatePlannerNight(december, yekaterinburg, PlannerTarget.PLEIADES)
        val moonless = night.moonless.single()
        fun near(actual: Instant, expected: String) {
            assertTrue("Expected $expected, got $actual", abs(Duration.between(Instant.parse(expected), actual).seconds) <= 120)
        }
        // USNO year tables, 56.84 N / 60.60 E, UTC+05. Times are rounded to a minute.
        near(moonless.start, "2026-12-03T13:44:00Z")
        near(moonless.end, "2026-12-03T22:52:00Z")
        near(night.darkness.single().end, "2026-12-04T01:51:00Z")
        assertTrue(night.windows.all { window -> night.moonless.any { it.intersection(window) == window } })
        assertTrue(Instant.parse("2026-12-03T18:00:00Z") in night.windows.single())
        assertEquals(december, firstPlannerNight(Instant.parse("2026-12-03T22:30:00Z"), yekaterinburg))
        assertEquals(december.plusDays(1), firstPlannerNight(Instant.parse("2026-12-04T04:30:00Z"), yekaterinburg))
    }

    @Test fun allCatalogueDirectionsMatchIndependentAirlessAltAzReference() {
        // Astropy 8.0.3, ICRS to AltAz, height 0 m and pressure 0 hPa.
        val instant = Instant.parse("2026-12-03T18:00:00Z")
        for ((target, azimuth, altitude) in listOf(
            Triple(PlannerTarget.PLEIADES, 157.1411, 55.8536),
            Triple(PlannerTarget.ORION, 136.1814, 19.4388),
            Triple(PlannerTarget.ANDROMEDA, 246.9341, 64.3195)
        )) {
            val actual = targetPosition(target, yekaterinburg, instant)
            assertEquals(target.name, azimuth, actual.azimuth, 0.05)
            assertEquals(target.name, altitude, actual.altitude, 0.05)
        }
    }

    @Test fun whiteNightsAndCircumpolarTargetsHaveExplicitOutcomes() {
        val summer = calculatePlannerNight(LocalDate.of(2026, 6, 21), plannerCities.first { it.name == "Санкт-Петербург" }, PlannerTarget.ORION)
        assertTrue(summer.darkness.isEmpty())
        assertNotNull(summer.emptyReason)
        val north = PlannerPlace("Полюс", 89.9, 0.0, ZoneId.of("UTC"))
        val winter = calculatePlannerNight(LocalDate.of(2026, 12, 20), north, PlannerTarget.ANDROMEDA)
        assertEquals(listOf(winter.span), winter.darkness)
        assertEquals(listOf(winter.span), winter.aboveHorizon)
        val orion = calculatePlannerNight(winter.date, north, PlannerTarget.ORION)
        assertTrue(orion.aboveHorizon.isEmpty())
        assertTrue(orion.windows.isEmpty())
    }

    @Test fun nightUsesSelectedZoneIncludingBothClockChanges() {
        val berlin = customPlannerPlace("52,52", "13.405", "Europe/Berlin")!!
        for ((date, length) in listOf("2026-03-28" to 23L, "2026-10-24" to 25L)) {
            val night = calculatePlannerNight(LocalDate.parse(date), berlin, PlannerTarget.ORION)
            assertEquals(length, Duration.between(night.span.start, night.span.end).toHours())
            assertEquals(12, night.span.end.atZone(berlin.zone).hour)
            for (minute in 0L until length * 60 step 20L) {
                val at = night.span.start.plusSeconds(minute * 60)
                val altitude = targetPosition(PlannerTarget.ORION, berlin, at).altitude
                if (abs(altitude) > 0.01) assertEquals(altitude > 0, night.aboveHorizon.any { at in it })
            }
        }
        assertNull(customPlannerPlace("NaN", "1", "UTC"))
        assertNull(customPlannerPlace("0", "181", "UTC"))
        assertNull(customPlannerPlace("0", "0", "invalid/time"))
        assertNotNull(customPlannerPlace("-31,5", "-63,4", "-03:00"))
    }

    @Test fun seriesFitsOnlyTheRemainingPartOfOneContinuousWindow() {
        val plan = parsePlannedSeries("0,5", "10", 2, 5)!!
        assertEquals(28_000L, plan.durationMillis)
        val start = Instant.EPOCH
        val windows = listOf(NightInterval(start, start.plusSeconds(35)), NightInterval(start.plusSeconds(40), start.plusSeconds(60)))
        assertTrue(plan.fits(start.plusSeconds(7), windows))
        assertFalse(plan.fits(start.plusMillis(7_001), windows))
        assertFalse(plan.fits(start.plusSeconds(35), windows))
        assertFalse(plan.fits(start.minusSeconds(1), windows))
        for (input in listOf("", "0", "-1", "1e80", "NaN", "0.0000000001")) {
            assertNull(parsePlannedSeries(input, "1", 0, 0))
        }
        assertNull(parsePlannedSeries("1", "501", 0, 0))
    }

    @Test fun cameraAdaptsOnlyTheSeriesAndReportsItsActualDuration() {
        val settings = SavedCameraSettings(iso = 1600, focusDistance = 1.5f, focusMode = CameraFocusMode.MF.name)
        val controls = CameraControlsState(settings)
        val camera = ManualCameraCapabilities("test", 1L..1_000_000_000L, 50..3200, 10f, true, true, true, true)
        val plan = PlannedSeries(4_000_000_000L, 4, 1, 3)
        val message = controls.applyPlannedSeries(plan, camera)
        assertEquals(1_000_000_000L, controls.exposureTimeNs.longValue)
        assertEquals(4, controls.seriesFrameCount.intValue)
        assertEquals(1, controls.seriesDelaySeconds.intValue)
        assertEquals(3, controls.startTimerSeconds.intValue)
        assertEquals(1600, controls.iso.intValue)
        assertEquals(CameraFocusMode.MF, controls.focusMode.value)
        assertTrue(message.contains(formatSeriesDuration(10_000L)))
        assertTrue(controls.applyPlannedSeries(plan, camera.copy(supportsManualSensor = false)).contains("автоматически"))
    }
}
