package com.joe6355.astrophoto

import io.github.cosinekitty.astronomy.Aberration
import io.github.cosinekitty.astronomy.Body
import io.github.cosinekitty.astronomy.Direction
import io.github.cosinekitty.astronomy.EquatorEpoch
import io.github.cosinekitty.astronomy.Observer
import io.github.cosinekitty.astronomy.Refraction
import io.github.cosinekitty.astronomy.RotationMatrix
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

internal enum class DeepSkyKind { GALAXY, CLUSTER, NEBULA }

internal enum class PlannerTarget(val label: String, private val direction: Spherical?, val body: Body? = null,
                                  val pattern: SkyPattern? = null, val deepSkyKind: DeepSkyKind? = null) {
    MOON("Луна", Body.Moon),
    PLEIADES("Плеяды", 3 + 46 / 60.0 + 24.2 / 3600.0, 24 + 6 / 60.0 + 50 / 3600.0, DeepSkyKind.CLUSTER),
    ORION("Туманность Ориона", 5 + 35 / 60.0 + 16.8 / 3600.0, -(5 + 23 / 60.0 + 15 / 3600.0), DeepSkyKind.NEBULA),
    ANDROMEDA("Галактика Андромеды", 42 / 60.0 + 44.330 / 3600.0, 41 + 16 / 60.0 + 7.5 / 3600.0, DeepSkyKind.GALAXY),
    JUPITER("Юпитер", Body.Jupiter),
    VENUS("Венера", Body.Venus),
    MARS("Марс", Body.Mars),
    SATURN("Сатурн", Body.Saturn),
    ORION_BELT("Пояс Ориона", SkyPattern.ORION_BELT),
    BIG_DIPPER("Большой Ковш", SkyPattern.BIG_DIPPER),
    CASSIOPEIA("Кассиопея", SkyPattern.CASSIOPEIA),
    POLARIS("Полярная звезда", 424),
    SUMMER_TRIANGLE("Летний треугольник", SkyPattern.SUMMER_TRIANGLE),
    DOUBLE_CLUSTER("Двойное скопление Персея", 2.343425, 57.142487, DeepSkyKind.CLUSTER), // NGC 869 and NGC 884
    HYADES("Гиады", 4.496472, 16.948056, DeepSkyKind.CLUSTER),
    BEEHIVE("Скопление Ясли", 8.670278, 19.621111, DeepSkyKind.CLUSTER),
    ORION_CONSTELLATION("Орион", SkyPattern.ORION),
    NORTHERN_CROSS("Северный Крест", SkyPattern.NORTHERN_CROSS),
    SOUTHERN_CROSS("Южный Крест", SkyPattern.SOUTHERN_CROSS),
    LEO_SICKLE("Серп Льва", SkyPattern.LEO_SICKLE),
    ALPHA_PERSEI_CLUSTER("Скопление Альфы Персея", 51.617 / 15, 48.975, DeepSkyKind.CLUSTER), // Melotte 20
    COMA_CLUSTER("Скопление Волос Вероники", 186.014 / 15, 25.652, DeepSkyKind.CLUSTER), // Melotte 111
    PTOLEMY_CLUSTER("Скопление Птолемея", 17.896472, -34.841111, DeepSkyKind.CLUSTER), // M7
    SIRIUS("Сириус", 2491),
    VEGA("Вега", 7001),
    CAPELLA("Капелла", 1708),
    ALDEBARAN("Альдебаран", 1457),
    BETELGEUSE("Бетельгейзе", 2061),
    RIGEL("Ригель", 1713),
    ARCTURUS("Арктур", 5340),
    DENEB("Денеб", 7924),
    ALTAIR("Альтаир", 7557),
    REGULUS("Регул", 3982),
    PROCYON("Процион", 2943),
    ANTARES("Антарес", 6134),
    FOMALHAUT("Фомальгаут", 8728),
    CANOPUS("Канопус", 2326),
    ACHERNAR("Ахернар", 472),
    ALPHA_CENTAURI("Альфа Центавра", 5459),
    SPICA("Спика", 5056),
    POLLUX("Поллукс", 2990),
    CASTOR("Кастор", 2891),
    // Additional chart objects and figures (see sky-catalogue-credits.txt).
    URSA_MINOR("Малая Медведица", SkyPattern.URSA_MINOR),
    DRACO("Дракон", SkyPattern.DRACO),
    BOOTES("Волопас", SkyPattern.BOOTES),
    CORONA_BOREALIS("Северная Корона", SkyPattern.CORONA_BOREALIS),
    HERCULES("Геркулес", SkyPattern.HERCULES),
    LYRA("Лира", SkyPattern.LYRA),
    CEPHEUS("Цефей", SkyPattern.CEPHEUS),
    PERSEUS("Персей", SkyPattern.PERSEUS),
    ANDROMEDA_CONSTELLATION("Андромеда", SkyPattern.ANDROMEDA_CONSTELLATION),
    AURIGA("Возничий", SkyPattern.AURIGA),
    GEMINI("Близнецы", SkyPattern.GEMINI),
    TAURUS("Телец", SkyPattern.TAURUS),
    AQUILA("Орёл", SkyPattern.AQUILA),
    PEGASUS("Пегас", SkyPattern.PEGASUS),
    DELPHINUS("Дельфин", SkyPattern.DELPHINUS),
    SAGITTA("Стрела", SkyPattern.SAGITTA),
    LACERTA("Ящерица", SkyPattern.LACERTA),
    TRIANGULUM("Треугольник", SkyPattern.TRIANGULUM),
    SCUTUM("Щит", SkyPattern.SCUTUM),
    ARIES("Овен", SkyPattern.ARIES),
    M2("Шаровое скопление M2", 21.5575028, -0.8233056, DeepSkyKind.CLUSTER), // NGC7089
    M3("Шаровое скопление M3", 13.7031194, 28.3754444, DeepSkyKind.CLUSTER), // NGC5272
    M5("Шаровое скопление M5", 15.3093750, 2.0826944, DeepSkyKind.CLUSTER), // NGC5904
    M8("Туманность Лагуна M8", 18.0614639, -24.3801667, DeepSkyKind.NEBULA), // NGC6523
    M13("Скопление Геркулеса M13", 16.6948972, 36.4613056, DeepSkyKind.CLUSTER), // NGC6205
    M15("Шаровое скопление M15", 21.4995500, 12.1668333, DeepSkyKind.CLUSTER), // NGC7078
    M17("Туманность Омега M17", 18.3464194, -16.1715278, DeepSkyKind.NEBULA), // NGC6618
    M20("Трёхраздельная туманность M20", 18.0450306, -22.9718889, DeepSkyKind.NEBULA), // NGC6514
    M27("Туманность Гантель M27", 19.9934389, 22.7210278, DeepSkyKind.NEBULA), // NGC6853
    M33("Галактика Треугольника M33", 1.5641361, 30.6602222, DeepSkyKind.GALAXY), // NGC0598
    M35("Скопление M35", 6.1514056, 24.3386389, DeepSkyKind.CLUSTER), // NGC2168
    M36("Скопление M36", 5.6049278, 34.1407500, DeepSkyKind.CLUSTER), // NGC1960
    M37("Скопление M37", 5.8717639, 32.5530000, DeepSkyKind.CLUSTER), // NGC2099
    M38("Скопление M38", 5.4784694, 35.8549167, DeepSkyKind.CLUSTER), // NGC1912
    M41("Скопление M41", 6.7666500, -20.7542222, DeepSkyKind.CLUSTER), // NGC2287
    M57("Туманность Кольцо M57", 18.8930583, 33.0285833, DeepSkyKind.NEBULA), // NGC6720
    M81("Галактика Боде M81", 9.9258806, 69.0653056, DeepSkyKind.GALAXY), // NGC3031
    M82("Галактика Сигара M82", 9.9313139, 69.6793889, DeepSkyKind.GALAXY), // NGC3034
    M92("Шаровое скопление M92", 17.2853528, 43.1365278, DeepSkyKind.CLUSTER); // NGC6341

    constructor(label: String, raHours: Double, decDegrees: Double, kind: DeepSkyKind) :
        this(label, Spherical(decDegrees, 15 * raHours, 1.0), deepSkyKind = kind)
    constructor(label: String, body: Body) : this(label, null, body)
    constructor(label: String, starId: Int) : this(label, skyMapStarDirection(starId))
    constructor(label: String, pattern: SkyPattern) : this(label, pattern.centre, pattern = pattern)

    val timing get() = when (body) {
        null -> PlannerTiming.DARK_SKY
        Body.Moon -> PlannerTiming.MOON
        else -> PlannerTiming.PLANET
    }

    val isDeepSky get() = deepSkyKind != null

    fun photoFixedDirection(): StarRay? = direction?.takeIf { pattern == null }
        ?.toVector(Time(0.0))?.let { StarRay(it.x, it.y, it.z) }

    fun fixedEquatorialAt(time: Time, rotation: RotationMatrix = rotationEqjEqd(time)) =
        rotation.rotate(checkNotNull(direction).toVector(time)).toEquatorial()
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
internal val Instant.astroTime get() = Time.fromMillisecondsSince1970(toEpochMilli())

internal fun position(body: Body, observer: Observer, instant: Instant): Topocentric {
    val time = instant.astroTime
    val coordinates = equator(body, time, observer, EquatorEpoch.OfDate, Aberration.Corrected)
    return horizon(time, observer, coordinates.ra, coordinates.dec, Refraction.None)
}

/** One observer and one precession matrix for the whole catalogue at a given instant. */
internal fun plannerPositions(place: PlannerPlace, instant: Instant): List<Pair<PlannerTarget, Topocentric>> {
    val time = instant.astroTime
    val rotation = rotationEqjEqd(time)
    val observer = place.observer
    return PlannerTarget.entries.map { target ->
        target to targetPosition(target, observer, time, rotation)
    }
}

internal fun targetPosition(target: PlannerTarget, place: PlannerPlace, instant: Instant): Topocentric =
    targetPosition(target, place.observer, instant.astroTime)

private fun targetPosition(target: PlannerTarget, observer: Observer, time: Time, rotation: RotationMatrix? = null): Topocentric {
    val coordinates = target.body?.let {
        equator(it, time, observer, EquatorEpoch.OfDate, Aberration.Corrected)
    } ?: target.fixedEquatorialAt(time, rotation ?: rotationEqjEqd(time))
    return horizon(time, observer, coordinates.ra, coordinates.dec, Refraction.None)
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
