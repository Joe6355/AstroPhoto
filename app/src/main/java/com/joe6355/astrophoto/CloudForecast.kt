package com.joe6355.astrophoto

import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** The weather service only sees a grid cell, even if the planner uses a precise map pin. */
internal class ForecastCell(place: PlannerPlace) {
    val lat = (place.latitude * 10).roundToInt() / 10.0
    val lon = (place.longitude * 10).roundToInt() / 10.0
    val query get() = "lat=$lat&lon=$lon"
}

internal data class CloudSample(val at: Instant, val percent: Int)

internal data class CloudForecast(val issued: Instant, val samples: List<CloudSample>) {
    fun usable(now: Instant) = issued <= now.plusSeconds(600) &&
        Duration.between(issued, now) < Duration.ofHours(24) && samples.any { it.at >= now }

    fun fresh(now: Instant) = usable(now) && Duration.between(issued, now) < Duration.ofHours(12)
}

internal const val LOW_CLOUD_COVER = 30

private val observingClock = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
private val observingDateTime = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.forLanguageTag("ru"))

/** Display the same minute in the list, editor and notification. Alarms retain the exact instant. */
internal fun forecastClock(at: Instant, zone: ZoneId, withDate: Boolean = false): String {
    val local = at.plusSeconds(30).atZone(zone)
    val time = (if (withDate) observingDateTime else observingClock).format(local)
    return if (zone.rules.getValidOffsets(local.toLocalDateTime()).size > 1) "$time (${local.offset})" else time
}

internal data class NightClouds(
    val observations: List<CloudSample>,
    val best: CloudSample?,
    val recommended: CloudSample?
)

/** MET gives instantaneous estimates, including sparse 6-hour data. Never fill gaps with zero or
 * extend an estimate past the Moon, horizon or twilight boundary. All intervals are half-open. */
internal fun CloudForecast.forNight(night: PlannerNight, now: Instant): NightClouds {
    val samples = if (usable(now)) samples.filter { it.at >= now && it.at in night.span } else emptyList()
    val opportunities = samples.filter { point -> night.windows.any { point.at in it } }
    val order = compareBy<CloudSample> { it.percent }.thenBy { it.at }
    val best = opportunities.minWithOrNull(order)
    // Reserve time to shoot after the suggested start. A shorter window is still displayed.
    val recommended = if (fresh(now)) opportunities.filter { point ->
        point.percent <= LOW_CLOUD_COVER && night.windows.any {
            point.at in it && point.at.plusSeconds(1800) <= it.end
        }
    }.minWithOrNull(order) else null
    return NightClouds(samples, best, recommended)
}
