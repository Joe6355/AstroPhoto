package com.joe6355.astrophoto

import org.junit.Assert.*
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.LocalTime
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

    @Test fun originalDeepSkyDirectionsMatchIndependentAirlessAltAzReference() {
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

    @Test fun movingTargetsMatchTopocentricHorizonsPositions() {
        // JPL Horizons observer table, Greenwich (51.4779 N, 0 E, height 0), AIRLESS, quantity 4.
        val place = PlannerPlace("Гринвич", 51.4779, 0.0, ZoneId.of("UTC"))
        val instant = Instant.parse("2026-12-06T00:00:00Z")
        for ((target, azimuth, altitude) in listOf(
            Triple(PlannerTarget.MOON, 58.110687, -46.556156),
            Triple(PlannerTarget.VENUS, 57.989949, -34.597144),
            Triple(PlannerTarget.MARS, 88.566566, 14.821210),
            Triple(PlannerTarget.JUPITER, 93.550753, 19.905923),
            Triple(PlannerTarget.SATURN, 251.682288, 15.034180)
        )) {
            val actual = targetPosition(target, place, instant)
            assertEquals(target.name, azimuth, actual.azimuth, 0.05)
            assertEquals(target.name, altitude, actual.altitude, 0.05)
        }
    }

    @Test fun moonForecastUsesMoonUpAndPlanetForecastAllowsTwilight() {
        val atGreenwich = PlannerPlace("Гринвич", 51.4779, 0.0, ZoneId.of("UTC"))
        val date = LocalDate.of(2026, 12, 5)
        val moon = calculatePlannerNight(date, atGreenwich, PlannerTarget.MOON)
        val jupiter = calculatePlannerNight(date, atGreenwich, PlannerTarget.JUPITER)
        assertEquals(moon.aboveHorizon, moon.windows)
        assertTrue(moon.windows.isNotEmpty())
        assertTrue(jupiter.windows.isNotEmpty())
        assertEquals(PlannerTiming.MOON, moon.timing)
        assertEquals(PlannerTiming.PLANET, jupiter.timing)
        for (minute in 0L until 1440 step 20L) {
            val at = moon.span.start.plusSeconds(minute * 60)
            val moonHigh = targetPosition(PlannerTarget.MOON, atGreenwich, at).altitude
            val jupiterHigh = targetPosition(PlannerTarget.JUPITER, atGreenwich, at).altitude
            if (abs(moonHigh) > 0.02) assertEquals(moonHigh > 0, moon.windows.any { at in it })
            if (abs(jupiterHigh) > 0.02) assertEquals(jupiterHigh > 0 && !sunAboveHorizon(atGreenwich, at),
                jupiter.windows.any { at in it })
        }
    }

    @Test fun recommendationsReturnThreeDifferentTargetsFromExistingWindows() {
        val now = Instant.parse("2026-12-03T18:00:00Z")
        val rows = recommendSkyTargets(yekaterinburg, now)
        assertEquals(3, rows.size)
        assertEquals(3, rows.map { it.target }.distinct().size)
        assertTrue(rows.first().suitableNow)
        assertFalse(rows.dropWhile { it.suitableNow }.any { it.suitableNow })
        for (row in rows) {
            assertTrue(row.bestAt in NightInterval(now, now.plusSeconds(86_400)))
            assertTrue(row.bestAltitude >= 20.0)
            val local = row.bestAt.atZone(yekaterinburg.zone)
            val night = local.toLocalDate().minusDays(if (local.toLocalTime() < LocalTime.NOON) 1 else 0)
            assertTrue(calculatePlannerNight(night, yekaterinburg, row.target).windows.any { row.bestAt in it })
        }
    }

    @Test fun mapIncludesBothHemispheresAndEveryPatternEndpoint() {
        val stars = skyMapStars(yekaterinburg, Instant.parse("2026-12-03T18:00:00Z"))
        val ids = stars.map { it.first.id }.toSet()
        assertEquals(stars.size, ids.size)
        assertTrue(ids.containsAll(skyMapOutlines.flatten()))
        val polaris = stars.single { it.first.id == 424 }.second
        assertEquals(yekaterinburg.latitude, polaris.altitude, 1.0)
        assertTrue(stars.single { it.first.id == 4730 }.second.altitude < 0)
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

}
