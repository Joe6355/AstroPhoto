package com.joe6355.astrophoto

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.joe6355.astrophoto.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

private val ruCalendar = Locale.forLanguageTag("ru")
private val monthTitle = DateTimeFormatter.ofPattern("LLLL yyyy", ruCalendar)
private val exactDate = DateTimeFormatter.ofPattern("d MMMM · HH:mm", ruCalendar)
private val peakDate = DateTimeFormatter.ofPattern("d MMMM", ruCalendar)

@Composable
internal fun SkyCalendarScreen(place: PlannerPlace, today: LocalDate, onBack: () -> Unit) {
    var offset by rememberSaveable { mutableIntStateOf(0) }
    val month = YearMonth.from(today).plusMonths(offset.toLong())
    var selected by rememberSaveable(month) { mutableIntStateOf(0) }
    var filter by rememberSaveable { mutableStateOf<SkyEventType?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    fun shift(to: Int) { offset = to; selected = 0 }
    BackHandler { onBack() }
    AstroScaffold("Календарь событий", onBack = onBack) {
        key(place, month, retry) {
            var failed by remember { mutableStateOf(false) }
            val events by produceState<List<SkyEvent>?>(null) {
                try {
                    value = withContext(Dispatchers.Default) { skyEvents(place, month) { ensureActive() } }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: io.github.cosinekitty.astronomy.InternalError) { failed = true }
                catch (_: Exception) { failed = true }
            }
            val filtered = remember(events, filter) { events.orEmpty().filter { filter == null || it.type == filter } }
            val days = remember(filtered) { filtered.groupBy { it.peak.atZone(place.zone).dayOfMonth } }
            val shown = if (selected == 0) filtered else days[selected].orEmpty()
            LazyColumn(Modifier.fillMaxSize().testTag("sky-calendar"), contentPadding = PaddingValues(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    Text("${place.name} · ${place.zone.id}", style = MaterialTheme.typography.bodyMedium)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        IconButton({ shift(offset - 1) }, enabled = offset > -120, modifier = Modifier.testTag("calendar-previous")
                            .semantics { contentDescription = "Предыдущий месяц" }) { AstroChevron(angle = 180f) }
                        Text(month.format(monthTitle).replaceFirstChar { it.uppercase() }, Modifier.weight(1f),
                            textAlign = TextAlign.Center, style = MaterialTheme.typography.titleLarge)
                        IconButton({ shift(offset + 1) }, enabled = offset < 120, modifier = Modifier.testTag("calendar-next")
                            .semantics { contentDescription = "Следующий месяц" }) { AstroChevron() }
                    }
                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                        val columns = when {
                            maxWidth >= 500.dp * LocalDensity.current.fontScale -> 4
                            maxWidth >= 248.dp * LocalDensity.current.fontScale -> 2
                            else -> 1
                        }
                        FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = columns,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            (listOf(null) + SkyEventType.entries).forEach { kind ->
                                FilterChip(filter == kind, { filter = kind; selected = 0 },
                                    { Text(kind?.label ?: "Все", Modifier.fillMaxWidth(), textAlign = TextAlign.Center) },
                                    Modifier.weight(1f).testTag("event-filter-${kind?.name ?: "ALL"}"))
                            }
                        }
                    }
                }
                item {
                    MonthGrid(month, today, selected, days) { selected = if (selected == it) 0 else it }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        AstroTextButton("Сегодня", { shift(0) })
                        if (selected != 0) AstroTextButton("Весь месяц", { selected = 0 })
                    }
                }
                when {
                    failed -> item {
                        Text("Для этого месяца расчёт недоступен")
                        AstroTextButton("Повторить", { retry++ })
                    }
                    events == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    shown.isEmpty() -> item {
                        Text(if (selected != 0) "В этот день нет выбранных событий." else "В этом месяце нет выбранных событий.")
                        if (offset < 120) AstroSecondaryButton("Следующий месяц", { shift(offset + 1) }, Modifier.fillMaxWidth())
                    }
                    else -> items(shown, key = { it.title + it.peak.toString() }) { event ->
                        AstroCard(Modifier.fillMaxWidth().testTag("event-${event.type.name}"),
                            containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .46f)) {
                            val time = event.peak.atZone(place.zone)
                            val stamp = if (event.approximate) "Около " + peakDate.format(time) else exactDate.format(time)
                            Text("${event.type.label}  ·  $stamp", style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary)
                            Text(event.title, style = MaterialTheme.typography.titleLarge)
                            Text(event.detail, style = MaterialTheme.typography.bodyMedium)
                            if (event.solar) Text("Не смотрите прямо на Солнце. Для съёмки нужен специальный " +
                                "солнечный фильтр перед объективом.", color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
                item {
                    Text("Время места наблюдения. Расчёт без погоды и рельефа. Пики 12 ежегодных потоков " +
                        "ориентировочные, возможен сдвиг на соседнюю ночь.\nAstronomy Engine · IMO, календарь 2027, табл. 5",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun MonthGrid(month: YearMonth, today: LocalDate, selected: Int, events: Map<Int, List<SkyEvent>>,
                      choose: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val leading = month.atDay(1).dayOfWeek.value - 1
    val length = month.lengthOfMonth()
    Row(Modifier.fillMaxWidth()) {
        listOf("Пн","Вт","Ср","Чт","Пт","Сб","Вс").forEach {
            Text(it, Modifier.weight(1f), textAlign = TextAlign.Center, color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall)
        }
    }
    repeat((leading + length + 6) / 7) { week ->
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            repeat(7) { dow ->
                val day = 7 * week + dow + 1 - leading
                if (day !in 1..length) Spacer(Modifier.weight(1f))
                else {
                    val marked = events[day].orEmpty()
                    val current = month.atDay(day) == today
                    val caption = marked.joinToString { it.title }
                    Surface(modifier = Modifier.weight(1f).padding(1.dp).testTag("calendar-day-$day")
                        .semantics { contentDescription = listOf(peakDate.format(month.atDay(day)), caption)
                            .filter(String::isNotBlank).joinToString(", ") }, onClick = { choose(day) },
                        shape = MaterialTheme.shapes.medium, color = when {
                            selected == day -> colors.primary
                            marked.isNotEmpty() -> colors.primaryContainer
                            current -> colors.secondaryContainer
                            else -> colors.surface
                        }) {
                        Box(Modifier.heightIn(min = 40.dp), contentAlignment = Alignment.Center) {
                            Text(day.toString(), style = MaterialTheme.typography.labelLarge, maxLines = 1)
                            if (marked.isNotEmpty()) Text("•".repeat(marked.size.coerceAtMost(3)), Modifier.align(Alignment.BottomCenter),
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}
