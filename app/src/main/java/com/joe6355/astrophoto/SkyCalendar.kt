package com.joe6355.astrophoto

import io.github.cosinekitty.astronomy.*
import java.time.Instant
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal enum class SkyEventType(val label: String) {
    SHOWER("Метеоры"), ECLIPSE("Затмения"), CONJUNCTION("Соединения")
}

internal data class SkyEvent(val type: SkyEventType, val peak: Instant, val title: String, val detail: String,
                             val solar: Boolean = false, val approximate: Boolean = false,
                             val observeAt: Instant? = null)

private data class Shower(val name: String, val longitude: Double, val ra: Double, val dec: Double)

// Annual reference solar longitudes and radiant coordinates (J2000).
// IMO Meteor Shower Calendar 2027, Table 5. Activity is broad and peaks vary by year.
private val annualShowers = listOf(
    Shower("Квадрантиды", 283.15, 230.0, 49.0),
    Shower("Лириды", 32.32, 271.0, 34.0),
    Shower("Эта-Аквариды", 45.5, 338.0, -1.0),
    Shower("Южные Дельта-Аквариды", 128.0, 340.0, -16.0),
    Shower("Персеиды", 140.0, 48.0, 58.0),
    Shower("Дракониды", 195.4, 263.0, 56.0),
    Shower("Ориониды", 208.0, 95.0, 16.0),
    Shower("Южные Тауриды", 223.0, 52.0, 15.0),
    Shower("Северные Тауриды", 230.0, 58.0, 22.0),
    Shower("Леониды", 235.27, 152.0, 22.0),
    Shower("Геминиды", 262.2, 112.0, 33.0),
    Shower("Урсиды", 270.7, 217.0, 76.0)
)
private val planets = linkedMapOf(Body.Mercury to "Меркурий", Body.Venus to "Венера", Body.Mars to "Марс",
    Body.Jupiter to "Юпитер", Body.Saturn to "Сатурн", Body.Uranus to "Уран", Body.Neptune to "Нептун")
private val eventClock = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.forLanguageTag("ru"))
private val Time.instant get() = Instant.ofEpochMilli(toMillisecondsSince1970())
private fun signedAngle(angle: Double) = (angle + 180.0).mod(360.0) - 180.0

/** Use half-open intervals. A wrap through opposition is not a conjunction. */
internal fun crossesLongitude(a: Double, b: Double): Boolean =
    abs(a - b) < 180.0 && (a == 0.0 || a < 0 && b > 0 || a > 0 && b < 0)

private fun crossingTime(start: Instant, end: Instant, initial: Double, angle: (Time) -> Double): Instant {
    if (initial == 0.0) return start
    var lo = start.toEpochMilli()
    var hi = end.toEpochMilli()
    while (hi - lo > 1000) {
        val mid = lo + (hi - lo) / 2
        if (angle(Time.fromMillisecondsSince1970(mid)) * initial > 0) lo = mid else hi = mid
    }
    return Instant.ofEpochMilli(lo + (hi - lo) / 2)
}

private fun solarJ2000(time: Time): Double =
    (rotationEqjEcl().rotate(helioVector(Body.Earth, time)).toSpherical().lon + 180.0).mod(360.0)

private fun observingTime(place: PlannerPlace, peak: Instant, minimumAltitude: (Instant) -> Double): Pair<Instant, Double>? {
    val observer = place.observer
    val candidates = (-16L..16L).map { peak.truncatedTo(ChronoUnit.HOURS).plus(it, ChronoUnit.HOURS) }
    return candidates.filter { position(Body.Sun, observer, it).altitude <= -12.0 }
        .map { it to minimumAltitude(it) }.filter { it.second > 0.0 }.maxByOrNull { it.second }
}

private fun observingHint(place: PlannerPlace, best: Pair<Instant, Double>?): String {
    if (best == null) return "В тёмные часы рядом с событием цель не видна над горизонтом или небо слишком светлое."
    val height = best.second.roundToInt()
    return "Ориентир · ${eventClock.format(best.first.atZone(place.zone))} · высота ≈ $height°"
}

private fun showerEvent(shower: Shower, peak: Instant, place: PlannerPlace): SkyEvent {
    val radiant = Spherical(shower.dec, shower.ra, 1.0)
    val best = observingTime(place, peak) {
        val time = it.astroTime
        val coords = rotationEqjEqd(time).rotate(radiant.toVector(time)).toEquatorial()
        horizon(time, place.observer, coords.ra, coords.dec, Refraction.None).altitude
    }
    return SkyEvent(SkyEventType.SHOWER, peak, shower.name,
        "Ожидаемый пик потока. Высота указана для радианта.\n${observingHint(place, best)}",
        approximate = true, observeAt = best?.first)
}

private fun conjunction(a: Body, b: Body, peak: Instant, place: PlannerPlace): SkyEvent {
    val t = peak.astroTime
    val distance = geoVector(a, t, Aberration.None).angleWith(geoVector(b, t, Aberration.None))
    val separation = String.format(Locale.forLanguageTag("ru"), "%.2f°", distance)
    val best = observingTime(place, peak) {
        min(position(a, place.observer, it).altitude, position(b, place.observer, it).altitude)
    }
    return SkyEvent(SkyEventType.CONJUNCTION, peak, "${planets.getValue(a)} и ${planets.getValue(b)}",
        "Одинаковая эклиптическая долгота. Между планетами $separation. Указана высота нижней планеты.\n${observingHint(place, best)}")
}

private fun eclipseName(kind: EclipseKind, solar: Boolean): String {
    val description = when (kind) {
        EclipseKind.Total -> "Полное"
        EclipseKind.Annular -> "Кольцеобразное"
        EclipseKind.Partial -> "Частное"
        EclipseKind.Penumbral -> "Полутеневое"
    }
    return if (solar) "$description солнечное затмение" else "$description лунное затмение"
}

private fun eclipses(place: PlannerPlace, range: NightInterval, check: () -> Unit): List<SkyEvent> = buildList {
    fun localStamp(time: Instant) = eventClock.format(time.atZone(place.zone))
    val observer = place.observer
    val from = range.start.minusSeconds(86_400).astroTime
    for (event in lunarEclipsesAfter(from)) {
        check()
        val peak = event.peak.instant
        if (peak >= range.end) break
        if (peak !in range) continue
        val halfSeconds = (event.sdPenum * 60).roundToLong()
        val start = peak.minusSeconds(halfSeconds)
        val end = peak.plusSeconds(halfSeconds)
        val height = position(Body.Moon, observer, peak).altitude
        val visible = when {
            height > 0.0 -> "В максимуме Луна над горизонтом · ≈ ${height.roundToInt()}°"
            (0..24).any { position(Body.Moon, observer, start.plusSeconds(halfSeconds * it / 12)).altitude > 0 } ->
                "Только часть затмения над горизонтом. В максимуме Луна уже под горизонтом."
            else -> "Для выбранного места Луна под горизонтом."
        }
        add(SkyEvent(SkyEventType.ECLIPSE, peak, eclipseName(event.kind, false),
            "С учётом полутени • ${localStamp(start)} — ${localStamp(end)}\n$visible"))
    }
    // A global maximum and the local maximum can fall on different civil dates.
    for (global in globalSolarEclipsesAfter(from)) {
        check()
        val peak = global.peak.instant
        if (peak >= range.end.plusSeconds(86_400)) break
        val local = searchLocalSolarEclipse(peak.minusSeconds(86_400).astroTime, observer)
        val sameEvent = abs(local.peak.time.ut - global.peak.ut) < 1.0
        val time = if (sameEvent) local.peak.time.instant else peak
        if (time !in range) continue
        val info = if (!sameEvent) "В выбранном месте не видно. Указан мировой максимум."
            else {
                val where = if (local.peak.altitude > 0) "В максимуме закрыто ≈ ${(local.obscuration * 100).roundToInt()}% диска."
                    else "Максимум за горизонтом. Видна только часть события."
                "Начало и конец • ${localStamp(local.partialBegin.time.instant)} — ${localStamp(local.partialEnd.time.instant)}\n$where"
            }
        add(SkyEvent(SkyEventType.ECLIPSE, time, eclipseName(if (sameEvent) local.kind else global.kind, true),
            info, solar = true))
    }
}

/** Times are calculated in UTC. Month boundaries use the observation site, not the phone's clock zone. */
internal fun skyEvents(place: PlannerPlace, month: YearMonth, check: () -> Unit = {}): List<SkyEvent> {
    fun start(m: YearMonth) = m.atDay(1).atStartOfDay(place.zone).toInstant()
    val range = NightInterval(start(month), start(month.plusMonths(1)))
    val result = mutableListOf<SkyEvent>()
    val bodies = planets.keys.toList()
    fun longitudes(t: Time) = bodies.map { equatorialToEcliptic(geoVector(it, t, Aberration.None)).elon }
    var cursor = range.start
    var before = longitudes(cursor.astroTime)
    var sun = solarJ2000(cursor.astroTime)
    while (cursor < range.end) {
        check()
        val end = minOf(cursor.plusSeconds(6 * 3600L), range.end)
        val after = longitudes(end.astroTime)
        val nextSun = solarJ2000(end.astroTime)
        for (shower in annualShowers) {
            val a = signedAngle(sun - shower.longitude)
            if (crossesLongitude(a, signedAngle(nextSun - shower.longitude))) {
                val peak = crossingTime(cursor, end, a) { signedAngle(solarJ2000(it) - shower.longitude) }
                result.add(showerEvent(shower, peak, place))
            }
        }
        for (i in bodies.indices) for (j in i + 1 until bodies.size) {
            val a = signedAngle(before[i] - before[j])
            if (crossesLongitude(a, signedAngle(after[i] - after[j]))) {
                // pairLongitude is in [0, 360). Keep the signed convention used for the bracket.
                val peak = crossingTime(cursor, end, a) { signedAngle(pairLongitude(bodies[i], bodies[j], it)) }
                result.add(conjunction(bodies[i], bodies[j], peak, place))
            }
        }
        before = after
        sun = nextSun
        cursor = end
    }
    check()
    result.addAll(eclipses(place, range, check))
    return result.sortedBy { it.peak }
}
