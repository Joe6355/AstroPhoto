package com.joe6355.astrophoto

import io.github.cosinekitty.astronomy.Body
import io.github.cosinekitty.astronomy.pairLongitude
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class SkyCalendarTest {
    private val moscow = PlannerPlace("Москва", 55.75, 37.62, ZoneId.of("Europe/Moscow"))

    @Test fun conjunctionIsNotOppositionAndAnEndpointBelongsToOneInterval() {
        assertTrue(crossesLongitude(-0.2, 0.3))
        assertTrue(crossesLongitude(0.3, -0.2))
        assertTrue(crossesLongitude(0.0, -0.2))
        assertFalse(crossesLongitude(-0.2, 0.0))
        assertFalse(crossesLongitude(179.99, -179.99))
        assertFalse(crossesLongitude(-179.99, 179.99))
    }

    @Test fun quadrantidsFollowTheImoReferenceAndLocalDate() {
        // IMO Meteor Shower Calendar 2027, Quadrantids, approximately 03 UT on Jan 4.
        val events = skyEvents(moscow, YearMonth.of(2027, 1))
        val peak = events.single { it.type == SkyEventType.SHOWER && it.title == "Квадрантиды" }
        assertTrue(peak.approximate)
        assertTrue(peak.peak.toString(), Duration.between(Instant.parse("2027-01-04T03:00:00Z"), peak.peak).abs() < Duration.ofHours(2))
        assertEquals(4, peak.peak.atZone(moscow.zone).dayOfMonth)
        assertEquals(3, peak.peak.atZone(ZoneOffset.ofHours(-10)).dayOfMonth)
        assertEquals(events.sortedBy { it.peak }, events)
    }

    @Test fun lunarEclipseUsesSameGlobalTimeButDifferentLocalVisibility() {
        // NASA LE2026Mar03T, greatest eclipse 11:33:37 UT.
        fun eclipse(place: PlannerPlace) = skyEvents(place, YearMonth.of(2026, 3)).single {
            it.type == SkyEventType.ECLIPSE && !it.solar
        }
        val here = eclipse(moscow)
        val pacific = eclipse(PlannerPlace("Гонолулу", 21.3, -157.85, ZoneId.of("Pacific/Honolulu")))
        assertEquals("Полное лунное затмение", here.title)
        assertTrue(here.peak.toString(), Duration.between(Instant.parse("2026-03-03T11:33:37Z"), here.peak).abs() < Duration.ofMinutes(3))
        assertEquals(here.peak, pacific.peak)
        assertTrue(here.detail, here.detail.contains("под горизонтом"))
        assertTrue(pacific.detail, pacific.detail.contains("над горизонтом"))
    }

    @Test fun solarEclipseReportsLocalPhaseOrExplicitlyMarksGlobalMaximum() {
        val month = YearMonth.of(2026, 8)
        val local = skyEvents(PlannerPlace("Мадрид", 40.42, -3.70, ZoneId.of("Europe/Madrid")), month).single { it.solar }
        val far = skyEvents(PlannerPlace("Сидней", -33.87, 151.21, ZoneId.of("Australia/Sydney")), month).single { it.solar }
        assertEquals("Частное солнечное затмение", local.title)
        assertTrue(local.detail.contains("Начало"))
        assertTrue(far.detail.contains("мировой максимум"))
        assertTrue(far.peak.toString(), far.peak.toString().startsWith("2026-08-12"))
        assertNotEquals(local.peak, far.peak)
    }

    @Test fun venusAndJupiterMeetInJuneAndMonthIsBoundedByThePlaceZone() {
        val site = PlannerPlace("Гонолулу", 21.3, -157.85, ZoneId.of("Pacific/Honolulu"))
        val june = YearMonth.of(2026, 6)
        val events = skyEvents(site, june)
        val pair = events.single { it.type == SkyEventType.CONJUNCTION && it.title == "Венера и Юпитер" }
        assertEquals(LocalDate.of(2026, 6, 9), pair.peak.atZone(ZoneOffset.UTC).toLocalDate())
        val difference = pairLongitude(Body.Venus, Body.Jupiter, pair.peak.astroTime)
        assertTrue("Longitude residual = $difference", minOf(difference, 360.0 - difference) < 0.0001)
        assertTrue(events.all { YearMonth.from(it.peak.atZone(site.zone)) == june })
        assertEquals(events.size, events.distinctBy { it.peak to it.title }.size)
    }

    @Test fun localCalendarBoundaryIncludesEachEventExactlyOnceAcrossYearAndZoneChanges() {
        val zones = listOf("Pacific/Kiritimati", "Pacific/Pago_Pago", "Asia/Kathmandu")
        val start = YearMonth.of(2026, 12)
        val zeniths = zones.map { zone ->
            val site = PlannerPlace("Контроль", 69.0, 33.0, ZoneId.of(zone))
            val events = (0L..1L).flatMap { delta ->
                val month = start.plusMonths(delta)
                skyEvents(site, month).also { list ->
                    assertTrue(list.all { YearMonth.from(it.peak.atZone(site.zone)) == month })
                }
            }
            events.single { it.title == "Квадрантиды" }.peak
        }
        assertTrue(Duration.between(zeniths.min(), zeniths.max()).toMillis() <= 1000)
    }
}
