package com.joe6355.astrophoto

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A date identifies the whole local night, including hours after midnight. */
internal data class Observation(
    val key: String, val title: String, val location: String,
    val zone: ZoneId, val at: Instant, val shower: Boolean
) {
    fun availableLeads(now: Instant): List<Int> = listOf(30, 60, 120, 360, 1440)
        .filter { at.minusSeconds(it * 60L) > now }

    val localTime: String get() = reminderTime(at, zone)
}

internal data class SkyReminder(val observation: Observation, val minutes: Int) {
    val key get() = observation.key
    val trigger: Instant get() = observation.at.minusSeconds(minutes * 60L)
    val localTime: String get() = reminderTime(trigger, observation.zone)
}

private val reminderClock = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.forLanguageTag("ru"))

private fun reminderTime(instant: Instant, zone: ZoneId): String {
    val local = instant.atZone(zone)
    val time = reminderClock.format(local)
    return if (zone.rules.getValidOffsets(local.toLocalDateTime()).size > 1) "$time (${local.offset})" else time
}

private fun observation(
    place: PlannerPlace, day: LocalDate, title: String, at: Instant, shower: Boolean
): Observation {
    // Changing the weather or lead time replaces the same reminder. No raw GPS fix in the queue.
    val area = ForecastCell(place).query.hashCode()
    val key = "$shower/$day/$title/${place.zone.id}/$area"
    return Observation(key, title, place.name, place.zone, at, shower)
}

internal fun SkyEvent.showerObservation(place: PlannerPlace): Observation? {
    if (type != SkyEventType.SHOWER || observeAt == null) return null
    return observation(place, peak.atZone(place.zone).toLocalDate(), title, observeAt, true)
}

internal fun PlannerNight.observationFor(
    place: PlannerPlace, target: PlannerTarget, clouds: NightClouds?, now: Instant
): Observation? {
    // A cached forecast is a suggestion, not a promise about the weather on the day.
    val limit = now.plusSeconds(1800)
    val suggested = clouds?.recommended?.at?.takeIf { at -> at > limit && windows.any { at in it } }
    val start = suggested ?: windows.firstOrNull { it.start > limit }?.start ?: return null
    return observation(place, date, target.label, start, false)
}

internal data class ReminderBatch(val due: List<SkyReminder>, val upcoming: List<SkyReminder>)

/** Drain all simultaneous reminders on one wakeup and never announce a missed observation. */
internal fun pendingReminders(reminders: Collection<SkyReminder>, now: Instant): ReminderBatch {
    val sorted = reminders.filter { it.observation.at > now }.sortedBy { it.trigger }
    val (due, future) = sorted.partition { it.trigger <= now }
    return ReminderBatch(due, future)
}
