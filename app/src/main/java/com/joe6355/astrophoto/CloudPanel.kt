package com.joe6355.astrophoto

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.joe6355.astrophoto.ui.*
import com.joe6355.astrophoto.ui.theme.warning
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val weatherStamp = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.forLanguageTag("ru"))

internal fun forecastClock(at: Instant, zone: ZoneId): String {
    val local = at.plusSeconds(30).atZone(zone)
    val time = local.toLocalTime().withSecond(0).withNano(0).toString()
    return if (zone.rules.getValidOffsets(local.toLocalDateTime()).size > 1) "$time (${local.offset})" else time
}

@Composable
internal fun CloudPanel(
    place: PlannerPlace, now: Instant, source: CloudSource, week: List<PlannerNight?>?,
    nightContent: @Composable (Int, PlannerNight?, NightClouds?) -> Unit
) = key(place, source) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<CloudState?>(null) }
    var loading by remember { mutableStateOf(false) }
    var details by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { state = source.load(place, false) }
    val data = state
    val forecast = data?.forecast?.takeIf { it.usable(now) }
    val fresh = forecast?.fresh(now) == true
    val ready = data != null && !loading && now >= data.retryAt
    val nights = remember(week, forecast, now) {
        week.orEmpty().map { night -> night?.let { forecast?.forNight(it, now) } }
    }
    val next = nights.firstNotNullOfOrNull { it?.recommended }
    val caption = when {
        loading -> "Загружаем прогноз…"
        data?.failed == true && forecast == null -> "Прогноз недоступен"
        data?.failed == true -> "Не удалось обновить"
        forecast == null -> "Показать облачность"
        !fresh -> "Прогноз устарел"
        next != null -> "Мало облаков · ${weatherStamp.format(next.at.atZone(place.zone))}"
        else -> "Облачность"
    }
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
        .background(colors.primary.copy(alpha = .08f))
        .clickable(enabled = !loading && data != null, role = Role.Button) { details = true }
        .testTag("cloud-panel").heightIn(min = 52.dp).padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        else Icon(painterResource(R.drawable.ic_cloud_forecast), null, Modifier.size(24.dp), tint = colors.primary)
        Column(Modifier.weight(1f)) {
            Text(caption, style = MaterialTheme.typography.labelLarge,
                color = if (forecast != null && !fresh) colors.warning else colors.primary)
            if (forecast != null) Text(if (next == null || data.failed)
                "MET Norway · ${weatherStamp.format(forecast.issued.atZone(place.zone))}" else "${next.percent} % · MET Norway",
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        AstroChevron()
    }
    if (details) SessionAlbumSheet("Облачность", { details = false }) {
        val cell = remember(place) { ForecastCell(place) }
        Text(place.name, style = MaterialTheme.typography.titleMedium)
        if (forecast != null) Text("Прогноз от ${weatherStamp.format(forecast.issued.atZone(place.zone))} · ${place.zone.id}",
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        Text("По вашему запросу MET Norway получит округлённые координаты (${cell.lat}°, ${cell.lon}°) и IP-адрес. В фоне запросов нет.",
            style = MaterialTheme.typography.bodyMedium)
        if (ready) AstroPrimaryButton(if (forecast == null) "Загрузить прогноз" else "Обновить прогноз", {
            details = false
            loading = true
            scope.launch {
                try { state = source.load(place, true) } finally { loading = false }
            }
        }, Modifier.fillMaxWidth().testTag("cloud-fetch"))
        else if (data != null && !loading) Text("Обновить можно после ${weatherStamp.format(data.retryAt.atZone(place.zone))}",
            style = MaterialTheme.typography.labelLarge, color = colors.primary)
        Text("Выделяем время, когда цель видна ещё не менее 30 минут и облачность до $LOW_CLOUD_COVER %. На дальние даты прогноз реже.",
            style = MaterialTheme.typography.bodyMedium)
        Text("Данные MET Norway. Значения округлены, время съёмки подбирает AstroPhoto.",
            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        ForecastLinks()
    }
    if (week == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    week?.forEachIndexed { index, night -> nightContent(index, night, nights[index]) }
}

@Composable
private fun ForecastLinks() {
    val context = LocalContext.current
    var error by remember { mutableStateOf(false) }
    fun open(url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            error = true
        } catch (_: SecurityException) {
            error = true
        }
    }
    FlowRow {
        AstroTextButton("MET Norway", { open(WEATHER_SOURCE) })
        AstroTextButton("CC BY 4.0", { open(WEATHER_LICENSE) })
    }
    if (error) Text("Браузер недоступен", color = MaterialTheme.colorScheme.error)
}

@Composable
internal fun ForecastNightRow(
    date: String, zone: ZoneId, night: PlannerNight?, clouds: NightClouds?
) {
    val colors = MaterialTheme.colorScheme
    val accent = if (clouds?.recommended != null) colors.primary else colors.onSurfaceVariant
    val point = clouds?.recommended
    val canOpen = clouds != null && clouds.observations.isNotEmpty()
    var expanded by remember { mutableStateOf(false) }
    val control = if (canOpen) Modifier.clickable(role = Role.Button, onClickLabel = "Облачность по часам") {
        expanded = true
    } else Modifier
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small).then(control)
        .testTag("night-${night?.date}").padding(vertical = 5.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(date, style = MaterialTheme.typography.labelLarge)
            if (clouds != null) Row(verticalAlignment = Alignment.CenterVertically) {
                val label = when {
                    point != null -> "${forecastClock(point.at, zone)} · ${point.percent} %"
                    clouds.best != null -> "От ${clouds.best.percent} %"
                    night?.windows?.isNotEmpty() == true -> "Нет прогноза на это время"
                    canOpen -> "По часам"
                    else -> "Нет данных"
                }
                Text(label, color = accent, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f, fill = false))
                if (canOpen) AstroChevron(tint = accent)
            }
        }
        Text(night?.windows?.takeIf { it.isNotEmpty() }?.joinToString(" · ") {
            "${forecastClock(it.start, zone)} – ${forecastClock(it.end, zone)}"
        } ?: night?.emptyReason ?: "Расчёт недоступен", style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant)
    }
    if (expanded && clouds != null && night != null) SessionAlbumSheet("Облачность · $date", { expanded = false }) {
        Text("${zone.id} · MET Norway", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        Text("Выделено время для выбранной цели", style = MaterialTheme.typography.bodyMedium)
        var day = night.date
        clouds.observations.forEach { sample ->
            val local = sample.at.atZone(zone)
            if (day != local.toLocalDate()) {
                day = local.toLocalDate()
                Text(day.format(dayLabel), style = MaterialTheme.typography.labelLarge)
            }
            val visible = night.windows.any { sample.at in it }
            val tint = when {
                !visible -> colors.onSurfaceVariant
                sample.percent <= LOW_CLOUD_COVER -> colors.primary
                else -> colors.warning
            }
            Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
                .background(if (visible) tint.copy(alpha = .10f) else colors.surface.copy(alpha = 0f))
                .padding(horizontal = 10.dp, vertical = 7.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(forecastClock(sample.at, zone), style = MaterialTheme.typography.labelLarge, color = tint)
                Box(Modifier.weight(1f).height(6.dp).clip(CircleShape).background(colors.outlineVariant.copy(alpha = .4f))) {
                    Box(Modifier.fillMaxHeight().fillMaxWidth(sample.percent / 100f).clip(CircleShape).background(tint))
                }
                Text("${sample.percent} %", style = MaterialTheme.typography.labelLarge, color = tint)
            }
        }
    }
}
