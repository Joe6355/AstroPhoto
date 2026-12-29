package com.joe6355.astrophoto

import io.github.cosinekitty.astronomy.Body
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class SkyReminderTest {
    private val site = plannerCities.single { it.name == "Москва" }
    private val now = Instant.parse("2026-12-29T18:00:00Z")
    private val window = NightInterval(now.plusSeconds(3600), now.plusSeconds(6 * 3600))
    private val night = PlannerNight(LocalDate.of(2026, 12, 29), NightInterval(now, now.plusSeconds(10 * 3600)),
        emptyList(), emptyList(), emptyList(), listOf(window), PlannerTiming.DARK_SKY)
    private val target = PlannerTarget.PLEIADES
    private val plan = requireNotNull(night.observationFor(site, target, null, now))

    @Test fun meteorUsesLocalObservingHourAndOmitsInvisibleRadiants() {
        val month = YearMonth.of(2027, 1)
        fun event(place: PlannerPlace) = skyEvents(place, month).single { it.title == "Квадрантиды" }
        val visible = event(site)
        val meteor = requireNotNull(visible.showerObservation(site))
        assertTrue(meteor.shower)
        assertTrue(visible.detail, visible.detail.contains(meteor.localTime))
        assertTrue(position(Body.Sun, site.observer, meteor.at).altitude <= -12.0)
        val south = site.copy(latitude = -80.0)
        assertNull(event(south).showerObservation(south))
        assertNull(visible.copy(type = SkyEventType.CONJUNCTION).showerObservation(site))
    }

    @Test fun weatherPicksAnHourAcrossMidnightWhileOfflineUsesVisibility() {
        val clear = CloudSample(now.plusSeconds(4 * 3600), 5)
        val clouds = CloudForecast(now, listOf(clear)).forNight(night, now)
        val suggested = requireNotNull(night.observationFor(site, target, clouds, now))
        assertEquals(window.start, plan.at)
        assertFalse(plan.shower)
        assertEquals(clear.at, suggested.at)
        assertEquals(30, suggested.at.atZone(site.zone).dayOfMonth)
        assertEquals(plan.key, suggested.key)
        assertNotEquals(plan.key, night.observationFor(plannerCities.first(), target, clouds, now)?.key)
        assertNotEquals(plan.key, night.observationFor(site, PlannerTarget.ORION, clouds, now)?.key)
        assertEquals(plan, night.observationFor(site, target, clouds.copy(recommended = null), now))
        assertNull(night.copy(windows = emptyList()).observationFor(site, target, clouds, now))
        assertNull(night.observationFor(site, target, clouds, clear.at.minusSeconds(1800)))
    }

    @Test fun onlyFutureLeadTimesAndNextWindowAreOffered() {
        assertEquals(listOf(30), plan.availableLeads(now))
        assertTrue(plan.availableLeads(now.plusSeconds(1800)).isEmpty())
        val later = NightInterval(window.end.plusSeconds(60), window.end.plusSeconds(3600))
        val next = night.copy(windows = listOf(window, later))
        assertEquals(later.start, next.observationFor(site, target, null, window.start)?.at)
        assertEquals(listOf(30, 60, 120, 360, 1440), plan.availableLeads(now.minusSeconds(86400)))
    }

    @Test fun delayedWakeupGroupsDueSkipsMissedAndKeepsNextAlarm() {
        val first = SkyReminder(plan, 30)
        val same = SkyReminder(plan.copy(key = "other", at = plan.at.plusSeconds(1800)), 60)
        val later = SkyReminder(plan.copy(key = "tomorrow", at = plan.at.plusSeconds(86400)), 60)
        val missed = SkyReminder(plan.copy(key = "old", at = first.trigger), 30)
        val queued = listOf(first, later, same, missed)
        val batch = pendingReminders(queued, first.trigger)
        assertEquals(listOf(first, same), batch.due)
        assertEquals(listOf(later), batch.upcoming)
        assertEquals(listOf(same), pendingReminders(queued, plan.at).due)
        assertEquals(ReminderBatch(emptyList(), emptyList()), pendingReminders(queued, later.observation.at))
    }

    @Test fun astronomicalSecondsRoundToTheSameMinuteInThePlanAndReminder() {
        val at = Instant.parse("2026-12-31T20:59:42Z")
        val observation = plan.copy(at = at)
        val reminder = SkyReminder(observation, 30)
        assertEquals("00:00", forecastClock(at, site.zone))
        assertTrue(observation.localTime.contains("1 янв"))
        assertTrue(observation.localTime.endsWith("00:00"))
        assertTrue(reminder.localTime.endsWith("23:30"))
        assertEquals(at.minusSeconds(1800), reminder.trigger)
    }

    @Test fun autumnClockChangeUsesElapsedMinutesWithoutAmbiguousDisplay() {
        val berlin = plan.copy(zone = ZoneId.of("Europe/Berlin"), at = Instant.parse("2026-10-25T01:30:00Z"))
        val reminder = SkyReminder(berlin, 60)
        assertEquals(Instant.parse("2026-10-25T00:30:00Z"), reminder.trigger)
        assertTrue(berlin.localTime.contains("02:30 (+01:00)"))
        assertTrue(reminder.localTime.contains("02:30 (+02:00)"))
    }
}
