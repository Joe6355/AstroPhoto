package com.joe6355.astrophoto

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.joe6355.astrophoto.ui.AstroCard
import com.joe6355.astrophoto.ui.AstroTextButton
import java.time.Instant
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal data class SkyRecommendation(
    val target: PlannerTarget,
    val bestAt: Instant,
    val bestAltitude: Double,
    val suitableNow: Boolean
)

/** Uses the same target-specific windows as the planner and looks up to 24 hours ahead. */
internal fun recommendSkyTargets(place: PlannerPlace, now: Instant, checkCancelled: () -> Unit = {}): List<SkyRecommendation> {
    val cutoff = now.plus(24, ChronoUnit.HOURS)
    val local = now.atZone(place.zone)
    val date = local.toLocalDate().minusDays(if (local.toLocalTime() < LocalTime.NOON) 1 else 0)
    val range = NightInterval(now, cutoff)
    val minimumAltitude = 20.0
    return PlannerTarget.entries.mapNotNull { target ->
        checkCancelled()
        var bestAt = now
        var bestAltitude = Double.NEGATIVE_INFINITY
        var suitableNow = false
        fun consider(at: Instant) {
            val altitude = targetPosition(target, place, at).altitude
            if (at == now && altitude >= minimumAltitude) suitableNow = true
            if (altitude > bestAltitude) {
                bestAt = at
                bestAltitude = altitude
            }
        }
        for (night in listOf(date, date.plusDays(1))) {
            val windows = try { calculatePlannerNight(night, place, target).windows }
            catch (_: io.github.cosinekitty.astronomy.InternalError) { emptyList() }
            for (window in windows) {
                val remaining = window.intersection(range) ?: continue
                var at = remaining.start
                while (at < remaining.end) {
                    consider(at)
                    at = at.plus(15, ChronoUnit.MINUTES)
                }
                consider(remaining.end.minusMillis(1))
            }
        }
        if (bestAltitude < minimumAltitude) null else SkyRecommendation(target, bestAt, bestAltitude, suitableNow)
    }.sortedWith(compareByDescending<SkyRecommendation> { it.suitableNow }.thenByDescending { it.bestAltitude }).take(3)
}

private val recommendationClock = DateTimeFormatter.ofPattern("HH:mm")

@Composable
internal fun HomeSkyRecommendations(store: PlannerPlaceStore, onChoosePlace: () -> Unit, onAim: (SkyGuide) -> Unit) {
    val context = LocalContext.current
    val lifecycle = context.findComponentActivity()?.lifecycle
    val manualPlace = store.manualOverride()
    val place by produceState(manualPlace, store, lifecycle) {
        if (manualPlace != null) return@produceState
        lifecycle?.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            value = if (context.hasPlannerLocationPermission()) context.locatePlannerPlace() else null
        }
    }
    AstroCard(Modifier.fillMaxWidth().testTag("home-sky-recommendations")) {
        Text("Что снять сегодня", style = MaterialTheme.typography.titleMedium)
        val observingPlace = place
        if (observingPlace == null) {
            AstroTextButton("Выбрать место съёмки", onChoosePlace)
        } else {
            val now = plannerNow().truncatedTo(ChronoUnit.MINUTES)
            key(observingPlace) {
                val recommendations by produceState<List<SkyRecommendation>?>(null, now) {
                    value = withContext(Dispatchers.Default) { recommendSkyTargets(observingPlace, now) { ensureActive() } }
                }
                val rows = recommendations
                when {
                    rows == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    rows.isEmpty() -> Text("На ближайшие 24 часа подходящих целей нет.", style = MaterialTheme.typography.bodySmall)
                    else -> {
                        Text(observingPlace.name, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        rows.forEachIndexed { index, row ->
                            if (index > 0) HorizontalDivider()
                            val best = row.bestAt.atZone(observingPlace.zone)
                            val whenBest = (if (best.toLocalDate() == now.atZone(observingPlace.zone).toLocalDate()) "в "
                                else "завтра в ") + best.format(recommendationClock)
                            val hint = when {
                                row.suitableNow && row.bestAt < now.plusSeconds(900) -> "Можно снимать сейчас"
                                row.suitableNow -> "Можно сейчас · выше $whenBest"
                                else -> "Лучше $whenBest"
                            }
                            PlannerTargetRow(row.target, hint, onClick = { onAim(SkyGuide(observingPlace, it)) })
                        }
                    }
                }
            }
        }
    }
}
