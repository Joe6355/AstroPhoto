package com.joe6355.astrophoto

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.joe6355.astrophoto.ui.*
import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private val plannerLocale = Locale.forLanguageTag("ru")
private val dayLabel = DateTimeFormatter.ofPattern("EEE, d.MM", plannerLocale)
private val clockLabel = DateTimeFormatter.ofPattern("HH:mm", plannerLocale)
private val nextDayClockLabel = DateTimeFormatter.ofPattern("HH:mm (d.MM)", plannerLocale)
private val startLabel = DateTimeFormatter.ofPattern("d MMM, HH:mm (XXX)", plannerLocale)
private val placeSaver = listSaver<PlannerPlace, Any>(
    save = { listOf(it.name, it.latitude, it.longitude, it.zone.id) },
    restore = { PlannerPlace(it[0] as String, it[1] as Double, it[2] as Double, ZoneId.of(it[3] as String)) }
)

@Composable
internal fun NightPlannerScreen(settings: SavedCameraSettings, onBack: () -> Unit, onOpenCamera: (PlannedSeries) -> Unit) {
    var place by rememberSaveable(stateSaver = placeSaver) { mutableStateOf(plannerCities.first()) }
    var choosingPlace by rememberSaveable { mutableStateOf(false) }
    var target by rememberSaveable { mutableStateOf(PlannerTarget.PLEIADES) }
    var selectedNight by rememberSaveable { mutableIntStateOf(0) }
    var exposure by rememberSaveable { mutableStateOf(BigDecimal.valueOf(settings.exposureTimeNs, 9).stripTrailingZeros().toPlainString()) }
    var frames by rememberSaveable { mutableStateOf(settings.seriesFrameCount.toString()) }
    var pause by rememberSaveable { mutableIntStateOf(settings.seriesDelaySeconds) }
    var timer by rememberSaveable { mutableIntStateOf(settings.startTimerSeconds) }
    val now by produceState(initialValue = Instant.now()) {
        while (true) {
            value = Instant.now()
            delay(60_000L)
        }
    }
    val firstDate = remember(place, now) { firstPlannerNight(now, place) }
    val series = remember(exposure, frames, pause, timer) { parsePlannedSeries(exposure, frames, pause, timer) }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        AstroTopBar("План съёмки", onBack = onBack)
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
            .testTag("planner-scroll").padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AstroSecondaryButton("${place.name}  ·  ${place.zone.id}", { choosingPlace = true }, Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                repeat(7) { index ->
                    FilterChip(selected = selectedNight == index, onClick = { selectedNight = index },
                        label = { Text(firstDate.plusDays(index.toLong()).format(dayLabel)) })
                }
            }
            AstroSegmentedControl(PlannerTarget.entries, target, { it.label }, { target = it })
            key(place, target, firstDate) {
                val week by produceState<List<PlannerNight?>?>(initialValue = null) {
                    value = withContext(Dispatchers.Default) {
                        (0L until 7L).map { offset ->
                            ensureActive()
                            try {
                                calculatePlannerNight(firstDate.plusDays(offset), place, target)
                            } catch (error: io.github.cosinekitty.astronomy.InternalError) {
                                android.util.Log.w("NightPlanner", "Could not calculate a night", error)
                                null
                            }
                        }
                    }
                }
                val night = week?.get(selectedNight)
                if (week == null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else if (night == null) {
                    Text("Расчёт этой ночи недоступен. Выберите другую ночь или место съёмки.")
                } else {
                    val minutes = Duration.between(night.span.start, night.span.end).toMinutes().toInt()
                    val initialMinute = remember(night) { initialPlannerMinute(night, now) }
                    var minute by rememberSaveable(night.date.toEpochDay()) { mutableIntStateOf(initialMinute) }
                    val start = night.span.start.plusSeconds(minute * 60L)
                    val position = remember(start, place, target) { targetPosition(target, place, start) }
                    AstroCard(Modifier.fillMaxWidth()) {
                        Text("Ночь ${night.date.format(dayLabel)} → ${night.date.plusDays(1).format(dayLabel)}",
                            style = MaterialTheme.typography.titleMedium)
                        PlannerBand("Астрономическая ночь", night.darkness, night.span, start, place.zone,
                            MaterialTheme.colorScheme.secondary)
                        PlannerBand("Без Луны", night.moonless, night.span, start, place.zone, MaterialTheme.colorScheme.primary)
                        PlannerBand("Без Луны и цель над горизонтом", night.windows, night.span, start, place.zone,
                            MaterialTheme.colorScheme.tertiary)
                        night.emptyReason?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    }
                    AstroCard(Modifier.fillMaxWidth()) {
                        Text("Начало серии", style = MaterialTheme.typography.titleSmall)
                        Text(start.atZone(place.zone).format(startLabel), style = MaterialTheme.typography.titleLarge)
                        val altitude = position.altitude.roundToInt()
                        val azimuth = position.azimuth.roundToInt().mod(360)
                        Text("${target.label} · ${compassDirection(position.azimuth)} $azimuth° · высота $altitude°" +
                            if (position.altitude < 0) " (под горизонтом)" else "")
                        AstroSlider(minute.toFloat(), { minute = it.roundToInt() },
                            Modifier.fillMaxWidth().semantics { contentDescription = "Время начала серии" },
                            valueRange = 0f..(minutes - 1).toFloat())
                        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            AstroTextButton("−1 мин", { minute-- }, enabled = minute > 0)
                            AstroTextButton("К окну", {
                                val window = night.windows.firstOrNull { it.start > start } ?: night.windows.first()
                                minute = minuteAtOrAfter(night, window.start)
                            }, enabled = night.windows.isNotEmpty())
                            AstroTextButton("+1 мин", { minute++ }, enabled = minute < minutes - 1)
                        }
                    }
                    AstroCard(Modifier.fillMaxWidth()) {
                        Text("Параметры серии", style = MaterialTheme.typography.titleMedium)
                        OutlinedTextField(exposure, { exposure = it }, label = { Text("Выдержка, с") },
                            modifier = Modifier.fillMaxWidth().testTag("planner-exposure"), singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                        OutlinedTextField(frames, { frames = it }, label = { Text("Число кадров") },
                            modifier = Modifier.fillMaxWidth().testTag("planner-frames"), singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
                        Text("Пауза между кадрами", style = MaterialTheme.typography.labelLarge)
                        AstroSegmentedControl(SERIES_DELAYS_SECONDS, pause, { "$it с" }, { pause = it })
                        Text("Таймер старта", style = MaterialTheme.typography.labelLarge)
                        AstroSegmentedControl(START_TIMER_SECONDS, timer, { "$it с" }, { timer = it })
                        if (series == null) {
                            Text("Введите положительную выдержку в секундах и от 1 до 500 кадров.")
                        } else {
                            Text("Длительность ≈ ${formatSeriesDuration(series.durationMillis)}", style = MaterialTheme.typography.titleSmall)
                            val end = night.windows.firstOrNull { start in it }?.end
                            Text(when {
                                end == null -> "В выбранное время условия для цели не совпадают."
                                series.fits(start, night.windows) -> "Серия помещается до ${end.atZone(place.zone).format(clockLabel)}."
                                else -> "До конца интервала ≈ ${formatSeriesDuration(Duration.between(start, end).toMillis())}. Сократите серию или начните раньше."
                            })
                        }
                        AstroPrimaryButton("Открыть камеру", { series?.let(onOpenCamera) },
                            Modifier.fillMaxWidth().testTag("planner-open-camera"), enabled = series != null)
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }
    }
    if (choosingPlace) PlannerPlaceDialog(place, onDismiss = { choosingPlace = false }) {
        place = it
        selectedNight = 0
        choosingPlace = false
    }
}

private fun initialPlannerMinute(night: PlannerNight, now: Instant): Int {
    val window = night.windows.firstOrNull { it.end > now }
    val preferred = when {
        window == null -> now.takeIf { it in night.span } ?: night.span.start.plusSeconds(12 * 3600)
        now in window -> now
        else -> window.start
    }
    return minuteAtOrAfter(night, preferred)
}

private fun minuteAtOrAfter(night: PlannerNight, time: Instant): Int {
    val millis = Duration.between(night.span.start, time).toMillis()
    val last = Duration.between(night.span.start, night.span.end).toMinutes().toInt() - 1
    return ((millis + 59_999) / 60_000).toInt().coerceIn(0, last)
}

@Composable
private fun PlannerBand(
    label: String, intervals: List<NightInterval>, span: NightInterval, selected: Instant, zone: ZoneId, color: Color
) {
    val track = MaterialTheme.colorScheme.outlineVariant
    val marker = MaterialTheme.colorScheme.onSurface
    val widthMillis = Duration.between(span.start, span.end).toMillis().toFloat()
    fun fraction(time: Instant) = Duration.between(span.start, time).toMillis() / widthMillis
    Text(label, style = MaterialTheme.typography.labelLarge)
    Canvas(Modifier.fillMaxWidth().height(12.dp)) {
        val y = size.height / 2
        drawLine(track, Offset(0f, y), Offset(size.width, y), strokeWidth = 5.dp.toPx())
        intervals.forEach {
            drawLine(color, Offset(fraction(it.start) * size.width, y), Offset(fraction(it.end) * size.width, y), 6.dp.toPx())
        }
        val x = fraction(selected) * size.width
        drawLine(marker, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
    }
    Text(intervals.joinToString("  ·  ") { interval ->
        fun clock(t: Instant): String {
            val local = t.plusSeconds(30).atZone(zone)
            val time = if (local.toLocalDate() == span.start.atZone(zone).toLocalDate()) local.format(clockLabel)
                else local.format(nextDayClockLabel)
            return if (zone.rules.getValidOffsets(local.toLocalDateTime()).size > 1) "$time (${local.offset})" else time
        }
        "${clock(interval.start)} – ${clock(interval.end)}"
    }.ifEmpty { "Нет интервала" }, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun PlannerPlaceDialog(place: PlannerPlace, onDismiss: () -> Unit, onSelect: (PlannerPlace) -> Unit) {
    var lat by rememberSaveable { mutableStateOf(place.latitude.toString()) }
    var lon by rememberSaveable { mutableStateOf(place.longitude.toString()) }
    var zone by rememberSaveable { mutableStateOf(place.zone.id) }
    val custom = customPlannerPlace(lat, lon, zone)
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Место съёмки") }, text = {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                plannerCities.forEach { city ->
                    FilterChip(selected = place == city, onClick = { onSelect(city) }, label = { Text(city.name) })
                }
            }
            Text("Свои координаты", style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(lat, { lat = it }, label = { Text("Широта от −90 до 90") }, singleLine = true)
            OutlinedTextField(lon, { lon = it }, label = { Text("Долгота от −180 до 180") }, singleLine = true)
            OutlinedTextField(zone, { zone = it }, label = { Text("Часовой пояс") },
                supportingText = { Text("Например, Asia/Yekaterinburg или +05:00") }, singleLine = true)
        }
    }, confirmButton = {
        TextButton(onClick = { custom?.let(onSelect) }, enabled = custom != null) { Text("Выбрать точку") }
    }, dismissButton = { TextButton(onClick = onDismiss) { Text("Закрыть") } })
}
