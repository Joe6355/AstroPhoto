package com.joe6355.astrophoto

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class CloudForecastTest {
    private val now = Instant.parse("2026-12-28T18:00:00Z")
    private fun at(minutes: Int) = now.plusSeconds(60L * minutes)
    private fun sample(minutes: Int, cover: Int) = CloudSample(at(minutes), cover)
    private fun night(vararg windows: Pair<Int, Int>): PlannerNight =
        PlannerNight(LocalDate.of(2026, 12, 28), NightInterval(at(-600), at(840)), emptyList(),
            emptyList(), emptyList(), windows.map { NightInterval(at(it.first), at(it.second)) },
            PlannerTiming.DARK_SKY)

    @Test fun cellIsCoarseAndIndependentOfSiteNameAndZone() {
        val location = PlannerPlace("Secret", 56.84237, -60.57915, ZoneId.of("UTC"))
        assertEquals("lat=56.8&lon=-60.6", ForecastCell(location).query)
        assertEquals("lat=0.0&lon=180.0", ForecastCell(location.copy(latitude = -0.0001, longitude = 180.0)).query)
    }

    @Test fun excludesPastDaylightAndEdgesAcrossMidnight() {
        val sky = CloudForecast(now, listOf(sample(-1, 0), sample(10, 23), sample(60, 0),
            sample(80, 0), sample(120, 14), sample(180, 14), sample(840, 0)))
        val night = sky.forNight(night(-30 to 60, 120 to 230), now)
        assertEquals(5, night.observations.size)
        assertEquals(sample(120, 14), night.best)
        assertEquals(night.best, night.recommended)
    }

    @Test fun missingSamplesAreNotClearAndNoSixHourInterpolation() {
        val sky = CloudForecast(now, listOf(sample(0, 0), sample(360, 1)))
        val result = sky.forNight(night(5 to 355), now)
        assertNull(result.best)
        assertNull(result.recommended)
        assertNull(sky.forNight(night(), now).best)
    }

    @Test fun reserveHalfAnHourAndRejectOvercast() {
        val data = CloudForecast(now, listOf(sample(15, 2), sample(60, 30), sample(90, 31)))
        val forecast = data.forNight(night(0 to 44, 60 to 90), now)
        assertEquals(sample(15, 2), forecast.best)
        assertEquals(sample(60, 30), forecast.recommended)
        assertNull(data.forNight(night(90 to 200), now).recommended)
    }

    @Test fun staleForecastIsInformationalOnlyThenExpires() {
        val sky = CloudForecast(at(-720), listOf(sample(60, 1)))
        val result = sky.forNight(night(0 to 120), now)
        assertNotNull(result.best)
        assertNull(result.recommended)
        assertFalse(sky.copy(issued = at(-1440)).usable(now))
        assertFalse(sky.copy(issued = at(11)).usable(now))
        assertFalse(sky.copy(samples = listOf(sample(-1, 0))).usable(now))
    }
}
