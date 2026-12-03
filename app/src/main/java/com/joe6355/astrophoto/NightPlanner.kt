package com.joe6355.astrophoto

import io.github.cosinekitty.astronomy.Aberration
import io.github.cosinekitty.astronomy.Body
import io.github.cosinekitty.astronomy.Direction
import io.github.cosinekitty.astronomy.EquatorEpoch
import io.github.cosinekitty.astronomy.Observer
import io.github.cosinekitty.astronomy.Refraction
import io.github.cosinekitty.astronomy.Spherical
import io.github.cosinekitty.astronomy.Time
import io.github.cosinekitty.astronomy.equator
import io.github.cosinekitty.astronomy.horizon
import io.github.cosinekitty.astronomy.rotationEqjEqd
import io.github.cosinekitty.astronomy.searchAltitude
import io.github.cosinekitty.astronomy.searchRiseSet
import io.github.cosinekitty.astronomy.siderealTime
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.asin
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal data class PlannerPlace(val name: String, val latitude: Double, val longitude: Double, val zone: ZoneId) {
    val observer get() = Observer(latitude, longitude, 0.0)
}

internal val plannerCities = listOf(
    PlannerPlace("Екатеринбург", 56.84, 60.60, ZoneId.of("Asia/Yekaterinburg")),
    PlannerPlace("Москва", 55.75, 37.62, ZoneId.of("Europe/Moscow")),
    PlannerPlace("Санкт-Петербург", 59.94, 30.31, ZoneId.of("Europe/Moscow")),
    PlannerPlace("Мурманск", 68.97, 33.07, ZoneId.of("Europe/Moscow")),
    PlannerPlace("Новосибирск", 55.03, 82.92, ZoneId.of("Asia/Novosibirsk")),
    PlannerPlace("Владивосток", 43.12, 131.89, ZoneId.of("Asia/Vladivostok"))
)

internal fun customPlannerPlace(latitude: String, longitude: String, zoneName: String): PlannerPlace? {
    val lat = latitude.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in -90.0..90.0 } ?: return null
    val lon = longitude.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in -180.0..180.0 } ?: return null
    val zone = runCatching { ZoneId.of(zoneName.trim()) }.getOrNull() ?: return null
    return PlannerPlace("Своя точка", lat, lon, zone)
}

// Fixed SIMBAD ICRS/J2000 directions for the centres of extended objects.
internal enum class PlannerTarget(val label: String, raHours: Double, decDegrees: Double) {
    PLEIADES("Плеяды", 3 + 46 / 60.0 + 24.2 / 3600.0, 24 + 6 / 60.0 + 50 / 3600.0),
    ORION("Туманность Ориона", 5 + 35 / 60.0 + 16.8 / 3600.0, -(5 + 23 / 60.0 + 15 / 3600.0)),
    ANDROMEDA("Галактика Андромеды", 42 / 60.0 + 44.330 / 3600.0, 41 + 16 / 60.0 + 7.5 / 3600.0);

    private val direction = Spherical(decDegrees, 15 * raHours, 1.0)
    fun equatorialAt(time: Time) = rotationEqjEqd(time).rotate(direction.toVector(time)).toEquatorial()
}

internal data class NightInterval(val start: Instant, val end: Instant) {
    operator fun contains(time: Instant) = time >= start && time < end

    fun intersection(other: NightInterval): NightInterval? {
        val from = maxOf(start, other.start)
        val until = minOf(end, other.end)
        return if (from < until) NightInterval(from, until) else null
    }
}

internal data class PlannerNight(
    val date: LocalDate,
    val span: NightInterval,
    val darkness: List<NightInterval>,
    val moonless: List<NightInterval>,
    val aboveHorizon: List<NightInterval>,
    val windows: List<NightInterval>
) {
    val emptyReason: String? get() = when {
        darkness.isEmpty() -> "Солнце всю ночь выше границы астрономических сумерек."
        moonless.isEmpty() -> "Луна над горизонтом всю тёмную часть ночи."
        windows.isEmpty() -> "В безлунные часы выбранная цель под горизонтом."
        else -> null
    }
}

private const val DAY_MILLIS = 86_400_000.0
private val Instant.astroTime get() = Time.fromMillisecondsSince1970(toEpochMilli())

private fun position(body: Body, observer: Observer, instant: Instant): io.github.cosinekitty.astronomy.Topocentric {
    val time = instant.astroTime
    val coordinates = equator(body, time, observer, EquatorEpoch.OfDate, Aberration.Corrected)
    return horizon(time, observer, coordinates.ra, coordinates.dec, Refraction.None)
}

internal fun targetPosition(target: PlannerTarget, place: PlannerPlace, instant: Instant): io.github.cosinekitty.astronomy.Topocentric {
    val time = instant.astroTime
    val coordinates = target.equatorialAt(time)
    return horizon(time, place.observer, coordinates.ra, coordinates.dec, Refraction.None)
}

internal fun sunAboveHorizon(place: PlannerPlace, instant: Instant) = position(Body.Sun, place.observer, instant).altitude > 0

internal fun compassDirection(azimuth: Double) =
    listOf("С", "СВ", "В", "ЮВ", "Ю", "ЮЗ", "З", "СЗ")[(azimuth / 45.0).roundToInt().mod(8)]

internal fun firstPlannerNight(now: Instant, place: PlannerPlace): LocalDate {
    val local = now.atZone(place.zone)
    return if (local.toLocalTime() < LocalTime.NOON && position(Body.Sun, place.observer, now).altitude < -18.0)
        local.toLocalDate().minusDays(1) else local.toLocalDate()
}

// A local noon-to-noon span can have zero, one, or multiple crossings, especially at high latitudes and DST.
private fun intervalsWithin(
    span: NightInterval,
    enter: Direction,
    activeWithoutCrossing: () -> Boolean,
    nextCrossing: (Direction, Time, Double) -> Time?
): List<NightInterval> {
    val events = mutableListOf<Pair<Instant, Direction>>()
    for (direction in listOf(Direction.Rise, Direction.Set)) {
        var cursor = span.start
        while (cursor < span.end) {
            val days = Duration.between(cursor, span.end).toMillis() / DAY_MILLIS
            val event = nextCrossing(direction, cursor.astroTime, days) ?: break
            val at = Instant.ofEpochMilli(event.toMillisecondsSince1970())
            if (at < cursor || at >= span.end) break
            events += at to direction
            cursor = at.plusSeconds(1)
        }
    }
    if (events.isEmpty()) return if (activeWithoutCrossing()) listOf(span) else emptyList()
    events.sortBy { it.first }
    var from: Instant? = span.start.takeIf { events.first().second != enter }
    return buildList {
        for ((at, direction) in events) {
            if (direction == enter) from = at else {
                from?.takeIf { it < at }?.let { add(NightInterval(it, at)) }
                from = null
            }
        }
        from?.let { add(NightInterval(it, span.end)) }
    }
}

private fun targetIntervals(span: NightInterval, place: PlannerPlace, target: PlannerTarget): List<NightInterval> {
    // Culminations bracket monotonic arcs of altitude. Refine each horizon crossing using the
    // catalogue direction at the actual instant, including precession and nutation.
    val halfSiderealDayMillis = 43_082_045L
    val time = span.start.astroTime
    val hourAngle = siderealTime(time) + place.longitude / 15 - target.equatorialAt(time).ra
    val untilTransit = (-hourAngle).mod(12.0) / 12 * halfSiderealDayMillis
    val boundaries = mutableListOf<Instant>()
    var transit = span.start.plusMillis(untilTransit.roundToLong())
    while (transit < span.end) {
        if (transit > span.start) boundaries += transit
        transit = transit.plusMillis(halfSiderealDayMillis)
    }
    boundaries += span.end
    fun isAbove(at: Instant) = targetPosition(target, place, at).altitude >= 0.0
    return buildList {
        var previous = span.start
        var rise = span.start.takeIf(::isAbove)
        for (boundary in boundaries) {
            val wasAbove = rise != null
            if (isAbove(boundary) != wasAbove) {
                var low = previous.toEpochMilli()
                var high = boundary.toEpochMilli()
                while (high - low > 250) {
                    val mid = low + (high - low) / 2
                    if (isAbove(Instant.ofEpochMilli(mid)) == wasAbove) low = mid else high = mid
                }
                val crossing = Instant.ofEpochMilli(high)
                if (rise == null) rise = crossing else {
                    add(NightInterval(rise, crossing))
                    rise = null
                }
            }
            previous = boundary
        }
        rise?.takeIf { it < span.end }?.let { add(NightInterval(it, span.end)) }
    }
}

internal fun calculatePlannerNight(date: LocalDate, place: PlannerPlace, target: PlannerTarget): PlannerNight {
    val span = NightInterval(date.atTime(LocalTime.NOON).atZone(place.zone).toInstant(),
        date.plusDays(1).atTime(LocalTime.NOON).atZone(place.zone).toInstant())
    val middle = span.start.plusMillis(Duration.between(span.start, span.end).toMillis() / 2)
    val observer = place.observer
    val darkness = intervalsWithin(span, Direction.Set, { position(Body.Sun, observer, middle).altitude < -18.0 }) {
            direction, time, days -> searchAltitude(Body.Sun, observer, direction, time, days, -18.0)
    }
    val moonDown = intervalsWithin(span, Direction.Set, {
        // Same sea-level upper-limb convention as searchRiseSet (34 arcminutes of refraction).
        val moon = equator(Body.Moon, middle.astroTime, observer, EquatorEpoch.OfDate, Aberration.Corrected)
        val radius = Math.toDegrees(asin(1_738.1 / (149_597_870.7 * moon.dist)))
        horizon(middle.astroTime, observer, moon.ra, moon.dec, Refraction.None).altitude < -34.0 / 60 - radius
    }) { direction, time, days -> searchRiseSet(Body.Moon, observer, direction, time, days) }
    val above = targetIntervals(span, place, target)
    val moonless = darkness.flatMap { night -> moonDown.mapNotNull(night::intersection) }
    return PlannerNight(date, span, darkness, moonless, above,
        moonless.flatMap { night -> above.mapNotNull(night::intersection) })
}

internal data class PlannedSeries(val exposureNs: Long, val frames: Int, val pause: Int, val timer: Int) {
    val durationMillis get() = estimatedSeriesDurationMillis(exposureNs, frames, pause, timer)

    fun fits(start: Instant, windows: List<NightInterval>): Boolean =
        windows.any { start in it && durationMillis <= Duration.between(start, it.end).toMillis() }
}

internal fun parsePlannedSeries(exposure: String, frames: String, pause: Int, timer: Int): PlannedSeries? {
    val seconds = exposure.trim().replace(',', '.')
    if (seconds.length > 20 || seconds.any { !it.isDigit() && it != '.' }) return null
    val ns = runCatching { seconds.toBigDecimal().movePointRight(9).longValueExact() }.getOrNull() ?: return null
    val count = frames.toIntOrNull()?.takeIf { it in 1..500 } ?: return null
    return if (ns > 0 && pause in SERIES_DELAYS_SECONDS && timer in START_TIMER_SECONDS)
        PlannedSeries(ns, count, pause, timer) else null
}
