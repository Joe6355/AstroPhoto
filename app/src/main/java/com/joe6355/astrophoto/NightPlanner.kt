package com.joe6355.astrophoto

import io.github.cosinekitty.astronomy.Aberration
import io.github.cosinekitty.astronomy.Body
import io.github.cosinekitty.astronomy.Direction
import io.github.cosinekitty.astronomy.EquatorEpoch
import io.github.cosinekitty.astronomy.Observer
import io.github.cosinekitty.astronomy.Refraction
import io.github.cosinekitty.astronomy.Spherical
import io.github.cosinekitty.astronomy.Time
import io.github.cosinekitty.astronomy.Topocentric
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

internal enum class PlannerTiming(val title: String, val description: String) {
    DARK_SKY("Безлунные окна", "Когда темно и цель над горизонтом"),
    MOON("Луна над горизонтом", "Включая светлые часы"),
    PLANET("Время для планеты", "Цель над горизонтом, Солнце под горизонтом");
}

// Fixed targets use SIMBAD ICRS/J2000 positions or a framing centre between their stars.
internal enum class PlannerTarget(val label: String, private val direction: Spherical?, val body: Body? = null) {
    MOON("Луна", Body.Moon),
    PLEIADES("Плеяды", 3 + 46 / 60.0 + 24.2 / 3600.0, 24 + 6 / 60.0 + 50 / 3600.0),
    ORION("Туманность Ориона", 5 + 35 / 60.0 + 16.8 / 3600.0, -(5 + 23 / 60.0 + 15 / 3600.0)),
    ANDROMEDA("Галактика Андромеды", 42 / 60.0 + 44.330 / 3600.0, 41 + 16 / 60.0 + 7.5 / 3600.0),
    JUPITER("Юпитер", Body.Jupiter),
    VENUS("Венера", Body.Venus),
    MARS("Марс", Body.Mars),
    SATURN("Сатурн", Body.Saturn),
    ORION_BELT("Пояс Ориона", 5.603559, -1.201919), // Alnilam
    BIG_DIPPER("Большой Ковш", 12.257100, 57.032617), // Megrez
    CASSIOPEIA("Кассиопея", 0.945148, 60.716740), // Gamma Cassiopeiae
    POLARIS("Полярная звезда", 2.530304, 89.264109),
    SUMMER_TRIANGLE("Летний треугольник", 19.699927, 31.684676),
    DOUBLE_CLUSTER("Двойное скопление Персея", 2.343425, 57.142487), // NGC 869 and NGC 884
    HYADES("Гиады", 4.496472, 16.948056),
    BEEHIVE("Скопление Ясли", 8.670278, 19.621111);

    constructor(label: String, raHours: Double, decDegrees: Double) : this(label, Spherical(decDegrees, 15 * raHours, 1.0))
    constructor(label: String, body: Body) : this(label, null, body)

    val timing get() = when (body) {
        null -> PlannerTiming.DARK_SKY
        Body.Moon -> PlannerTiming.MOON
        else -> PlannerTiming.PLANET
    }

    fun fixedEquatorialAt(time: Time) = rotationEqjEqd(time).rotate(checkNotNull(direction).toVector(time)).toEquatorial()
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
    val windows: List<NightInterval>,
    val timing: PlannerTiming
) {
    val emptyReason: String? get() {
        if (windows.isNotEmpty()) return null
        return when (timing) {
            PlannerTiming.MOON -> "Луна весь период под горизонтом."
            PlannerTiming.PLANET -> "Планета под горизонтом в часы без Солнца."
            PlannerTiming.DARK_SKY -> when {
                darkness.isEmpty() -> "Солнце всю ночь выше границы астрономических сумерек."
                moonless.isEmpty() -> "Луна над горизонтом всю тёмную часть ночи."
                else -> "В безлунные часы выбранная цель под горизонтом."
            }
        }
    }
}

private const val DAY_MILLIS = 86_400_000.0
private val Instant.astroTime get() = Time.fromMillisecondsSince1970(toEpochMilli())

private fun position(body: Body, observer: Observer, instant: Instant): Topocentric {
    val time = instant.astroTime
    val coordinates = equator(body, time, observer, EquatorEpoch.OfDate, Aberration.Corrected)
    return horizon(time, observer, coordinates.ra, coordinates.dec, Refraction.None)
}

internal fun targetPosition(target: PlannerTarget, place: PlannerPlace, instant: Instant): Topocentric {
    target.body?.let { return position(it, place.observer, instant) }
    val time = instant.astroTime
    val coordinates = target.fixedEquatorialAt(time)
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

private fun fixedTargetIntervals(span: NightInterval, place: PlannerPlace, target: PlannerTarget): List<NightInterval> {
    // Culminations bracket monotonic arcs of altitude. Refine each horizon crossing using the
    // catalogue direction at the actual instant, including precession and nutation.
    val halfSiderealDayMillis = 43_082_045L
    val time = span.start.astroTime
    val hourAngle = siderealTime(time) + place.longitude / 15 - target.fixedEquatorialAt(time).ra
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
    val above = target.body?.let { body ->
        intervalsWithin(span, Direction.Rise, { position(body, observer, middle).altitude >= 0.0 }) { direction, time, days ->
            searchAltitude(body, observer, direction, time, days, 0.0)
        }
    } ?: fixedTargetIntervals(span, place, target)
    val timing = target.timing
    if (timing == PlannerTiming.MOON) return PlannerNight(date, span, emptyList(), emptyList(), above, above, timing)
    if (timing == PlannerTiming.PLANET) {
        val sunDown = intervalsWithin(span, Direction.Set, { !sunAboveHorizon(place, middle) }) { direction, time, days ->
            searchAltitude(Body.Sun, observer, direction, time, days, 0.0)
        }
        return PlannerNight(date, span, emptyList(), emptyList(), above,
            sunDown.flatMap { night -> above.mapNotNull(night::intersection) }, timing)
    }
    val darkness = intervalsWithin(span, Direction.Set, { position(Body.Sun, observer, middle).altitude < -18.0 }) {
            direction, time, days -> searchAltitude(Body.Sun, observer, direction, time, days, -18.0)
    }
    val moonDown = intervalsWithin(span, Direction.Set, {
        // Same sea-level upper-limb convention as searchRiseSet (34 arcminutes of refraction).
        val moon = equator(Body.Moon, middle.astroTime, observer, EquatorEpoch.OfDate, Aberration.Corrected)
        val radius = Math.toDegrees(asin(1_738.1 / (149_597_870.7 * moon.dist)))
        horizon(middle.astroTime, observer, moon.ra, moon.dec, Refraction.None).altitude < -34.0 / 60 - radius
    }) { direction, time, days -> searchRiseSet(Body.Moon, observer, direction, time, days) }
    val moonless = darkness.flatMap { night -> moonDown.mapNotNull(night::intersection) }
    return PlannerNight(date, span, darkness, moonless, above,
        moonless.flatMap { night -> above.mapNotNull(night::intersection) }, timing)
}
