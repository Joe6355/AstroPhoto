package com.joe6355.astrophoto

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.joe6355.astrophoto.ui.*
import com.joe6355.astrophoto.ui.theme.LocalTransitionsEnabled
import com.joe6355.astrophoto.ui.theme.warning
import kotlinx.coroutines.*
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.random.Random

private const val THIS_MONTH = 120
private val ruCalendar = Locale.forLanguageTag("ru")
private val monthTitle = DateTimeFormatter.ofPattern("LLLL yyyy", ruCalendar)
private val exactDate = DateTimeFormatter.ofPattern("d MMMM · HH:mm", ruCalendar)
private val peakDate = DateTimeFormatter.ofPattern("d MMMM", ruCalendar)

private fun ColorScheme.eventColor(type: SkyEventType) = when (type) {
    SkyEventType.SHOWER -> primary
    SkyEventType.ECLIPSE -> warning
    SkyEventType.CONJUNCTION -> secondary
}

@Composable
internal fun SkyCalendarScreen(
    place: PlannerPlace, today: LocalDate, reminders: ReminderController? = null, onBack: () -> Unit
) {
    val base = YearMonth.from(today)
    val pager = rememberPagerState(initialPage = THIS_MONTH) { THIS_MONTH * 2 + 1 }
    val scope = rememberCoroutineScope()
    val animated = LocalTransitionsEnabled.current
    var selected by rememberSaveable { mutableStateOf<LocalDate?>(null) }
    var filter by rememberSaveable { mutableStateOf<SkyEventType?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var todayClick by remember { mutableIntStateOf(0) }
    var showInfo by rememberSaveable { mutableStateOf(false) }
    val cache = remember(place) { mutableStateMapOf<YearMonth, List<SkyEvent>?>() }
    val active = pager.settledPage
    LaunchedEffect(place, base, active, retry) {
        val month = base.plusMonths((active - THIS_MONTH).toLong())
        if (selected?.let { YearMonth.from(it) != month } == true) selected = null
        // Cancel obsolete calculations when paging quickly. Keep the two recently visited
        // months on each side so reversing a swipe does not trigger a new ephemeris pass.
        cache.keys.toList().forEach { if (it < month.minusMonths(2) || it > month.plusMonths(2)) cache.remove(it) }
        for (delta in listOf(0, 1, -1)) {
            if (active + delta !in 0 until pager.pageCount) continue
            val wanted = month.plusMonths(delta.toLong())
            if (cache.containsKey(wanted)) continue
            if (delta != 0) delay(180)
            cache[wanted] = try {
                withContext(Dispatchers.Default) { skyEvents(place, wanted) { ensureActive() } }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: io.github.cosinekitty.astronomy.InternalError) { null }
            catch (_: Exception) { null }
        }
    }

    fun go(page: Int) {
        if (page !in 0 until pager.pageCount) return
        selected = null
        scope.launch {
            if (animated) pager.animateScrollToPage(page) else pager.scrollToPage(page)
        }
    }
    BackHandler { onBack() }
    AstroScaffold("Календарь событий", onBack = onBack, actions = {
        AstroTextButton("Сегодня", { todayClick++; go(THIS_MONTH) })
    }) {
        HorizontalPager(pager, Modifier.fillMaxSize().testTag("sky-calendar"), pageSpacing = 8.dp) { page ->
            val month = base.plusMonths((page - THIS_MONTH).toLong())
            val events = cache[month]
            val filtered = remember(events, filter) { events.orEmpty().filter { filter == null || it.type == filter } }
            val days = remember(place, filtered) { filtered.groupBy { it.peak.atZone(place.zone).dayOfMonth } }
            val day = selected?.takeIf { YearMonth.from(it) == month }
            val shown = if (day == null) filtered else days[day.dayOfMonth].orEmpty()
            val list = rememberLazyListState()
            LaunchedEffect(todayClick) {
                if (todayClick > 0 && page == THIS_MONTH) list.scrollToItem(0)
            }
            // A prefetched neighbouring page must not expose a second set of dates and
            // controls to accessibility services while the current month is on screen.
            val pageSemantics = if (page == active) Modifier.testTag("calendar-list")
                else Modifier.clearAndSetSemantics { }
            LazyColumn(Modifier.fillMaxSize().then(pageSemantics), state = list,
                contentPadding = PaddingValues(start = 14.dp, top = 6.dp, end = 14.dp, bottom = 22.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item("calendar") {
                    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large)
                        .background(MaterialTheme.colorScheme.surface).padding(bottom = 8.dp)) {
                        MonthHeader(month, place.name, page, pager.pageCount, ::go)
                        MonthGrid(month, today, day, days) { selected = if (day == it) null else it }
                    }
                    EventFilters(filter) { filter = it; selected = null }
                    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(start = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        val heading = day?.format(peakDate) ?: "События месяца"
                        Text(heading, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        if (day != null) AstroTextButton("Весь месяц", { selected = null })
                    }
                }
                when {
                    events == null && cache.containsKey(month) -> item {
                        Text("Для этого месяца расчёт недоступен")
                        AstroTextButton("Повторить", { cache.remove(month); retry++ })
                    }
                    events == null -> item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    shown.isEmpty() -> item {
                        Text(if (day != null) "В этот день нет выбранных событий." else "В этом месяце нет выбранных событий.",
                            Modifier.padding(horizontal = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (day == null && page < pager.pageCount - 1) AstroTextButton("Следующий месяц", { go(page + 1) })
                    }
                    else -> items(shown, key = { it.title + it.peak.toString() }) { event ->
                        CalendarEvent(event, place, reminders)
                    }
                }
                item("calendar-source") {
                    AstroTextButton(onClick = { showInfo = true }, modifier = Modifier.testTag("calendar-info")) {
                        Icon(painterResource(R.drawable.ic_album_info), null, Modifier.size(17.dp))
                        Text("Местное время и расчёт событий", Modifier.padding(start = 6.dp),
                            style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
    if (showInfo) {
        AlertDialog(onDismissRequest = { showInfo = false }, title = { Text("Как читать календарь") },
            text = {
                Text("Время в месте наблюдения · ${place.name} (${place.zone.id}). " +
                    "Погода и рельеф не учтены. Пик метеорного потока может сдвинуться на соседнюю ночь." +
                    "\n\nAstronomy Engine · IMO, календарь 2027, табл. 5")
            },
            confirmButton = { AstroTextButton("Понятно", { showInfo = false }) })
    }
}

@Composable
private fun MonthHeader(month: YearMonth, location: String, page: Int, count: Int, go: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val sky = remember(colors) {
        Brush.linearGradient(listOf(lerp(colors.surface, colors.primary, .18f), lerp(colors.surface, colors.secondary, .08f), colors.surface))
    }
    val stars = remember(month) {
        val random = Random(month.monthValue)
        List(40) { Offset(random.nextFloat(), random.nextFloat()) }
    }
    Box(Modifier.fillMaxWidth().background(sky)) {
        Canvas(Modifier.matchParentSize()) {
            for ((i, p) in stars.withIndex()) {
                if (p.x in 0.28f..0.72f) continue
                drawCircle(colors.onSurface.copy(alpha = .24f + (i % 3) * .11f),
                    (.5f + i % 4 * .2f).dp.toPx(), Offset(size.width * p.x, size.height * p.y))
            }
            for (p in listOf(Offset(.23f, .32f), Offset(.77f, .68f), Offset(.84f, .26f))) {
                val end = Offset(p.x * size.width, p.y * size.height)
                val tail = end + Offset(29.dp.toPx(), -16.dp.toPx())
                drawLine(Brush.linearGradient(listOf(Color.Transparent, colors.secondary), tail, end), tail, end, 1.2.dp.toPx())
                drawCircle(colors.onSurface, 1.35.dp.toPx(), end)
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = 13.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ go(page - 1) }, enabled = page > 0, modifier = Modifier.testTag("calendar-previous")
                .semantics { contentDescription = "Предыдущий месяц" }) { AstroChevron(angle = 180f, tint = LocalContentColor.current) }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(month.format(monthTitle).replaceFirstChar { it.uppercase() }, Modifier.testTag("calendar-month"),
                    textAlign = TextAlign.Center, style = MaterialTheme.typography.titleLarge)
                Text(location, textAlign = TextAlign.Center, color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
            }
            IconButton({ go(page + 1) }, enabled = page < count - 1, modifier = Modifier.testTag("calendar-next")
                .semantics { contentDescription = "Следующий месяц" }) { AstroChevron(tint = LocalContentColor.current) }
        }
    }
}

@Composable
private fun MonthGrid(month: YearMonth, today: LocalDate, selected: LocalDate?, events: Map<Int, List<SkyEvent>>,
                      choose: (LocalDate) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val leading = month.atDay(1).dayOfWeek.value - 1
    val length = month.lengthOfMonth()
    Column(Modifier.fillMaxWidth().padding(horizontal = 6.dp).testTag("calendar-grid")) {
        Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp)) {
            listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс").forEachIndexed { index, label ->
                Text(label, Modifier.weight(1f), textAlign = TextAlign.Center,
                    color = if (index >= 5) colors.secondary else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium)
            }
        }
        repeat((leading + length + 6) / 7) { week ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                repeat(7) { dow ->
                    val day = 7 * week + dow + 1 - leading
                    if (day !in 1..length) Spacer(Modifier.weight(1f))
                    else {
                        val date = month.atDay(day)
                        val marked = events[day].orEmpty()
                        val active = selected == date
                        val now = date == today
                        val description = remember(date, marked, now) {
                            buildList {
                                if (now) add("Сегодня")
                                add(peakDate.format(date))
                                marked.forEach { add(it.title) }
                            }.joinToString(", ")
                        }
                        Box(Modifier.weight(1f).heightIn(min = 45.dp).testTag("calendar-day-$day")
                            .semantics { contentDescription = description }
                            .selectable(active, role = Role.Button) { choose(date) }, contentAlignment = Alignment.Center) {
                            val highlight = when {
                                active -> Modifier.background(colors.primary, CircleShape)
                                now -> Modifier.border(1.5.dp, colors.primary, CircleShape)
                                else -> Modifier
                            }
                            Box(Modifier.sizeIn(minWidth = 37.dp, minHeight = 37.dp).then(highlight),
                                contentAlignment = Alignment.Center) {
                                Text(day.toString(), Modifier.padding(vertical = 5.dp), style = MaterialTheme.typography.labelLarge,
                                    color = when {
                                        active -> colors.onPrimary
                                        now -> colors.primary
                                        marked.isNotEmpty() -> colors.eventColor(marked.first().type)
                                        else -> colors.onSurface
                                    }, maxLines = 1)
                                if (marked.isNotEmpty()) {
                                    Row(Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp),
                                        horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                        marked.take(3).forEach { event ->
                                            Box(Modifier.size(4.dp).background(if (active) colors.onPrimary else colors.eventColor(event.type), CircleShape))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EventFilters(filter: SkyEventType?, onSelect: (SkyEventType?) -> Unit) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 5.dp).selectableGroup()) {
        val scale = LocalDensity.current.fontScale
        val columns = when {
            maxWidth >= 310.dp * scale -> 4
            maxWidth >= 175.dp * scale -> 2
            else -> 1
        }
        FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = columns, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            (listOf(null) + SkyEventType.entries).forEach { kind ->
                val weight = when {
                    columns < 4 -> 1f
                    kind == null -> .68f
                    kind == SkyEventType.CONJUNCTION -> 1.4f
                    else -> 1.15f
                }
                val checked = filter == kind
                val accent = kind?.let { colors.eventColor(it) } ?: colors.primary
                Box(Modifier.weight(weight).heightIn(min = 48.dp).clip(MaterialTheme.shapes.medium)
                    .testTag("event-filter-${kind?.name ?: "ALL"}")
                    .selectable(checked, role = Role.RadioButton) { onSelect(kind) }, contentAlignment = Alignment.Center) {
                    Row(Modifier.fillMaxWidth().background(if (checked) accent.copy(alpha = .16f) else Color.Transparent, CircleShape)
                        .padding(vertical = 8.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                        if (kind != null) {
                            Box(Modifier.size(6.dp).background(accent, CircleShape))
                            Spacer(Modifier.width(5.dp))
                        }
                        Text(kind?.label ?: "Все", style = MaterialTheme.typography.labelMedium,
                            textAlign = TextAlign.Center, color = if (checked) accent else colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarEvent(event: SkyEvent, place: PlannerPlace, reminders: ReminderController?) {
    val colors = MaterialTheme.colorScheme
    val accent = colors.eventColor(event.type)
    val symbol = when (event.type) {
        SkyEventType.SHOWER -> SkySymbol.METEOR
        SkyEventType.ECLIPSE -> SkySymbol.ECLIPSE
        SkyEventType.CONJUNCTION -> SkySymbol.PAIR
    }
    val time = event.peak.atZone(place.zone)
    val stamp = if (event.approximate) "Около " + peakDate.format(time) else exactDate.format(time)
    var expanded by rememberSaveable { mutableStateOf(false) }
    val hasDetail = '\n' in event.detail
    val toggle = if (hasDetail) Modifier.semantics {
        stateDescription = if (expanded) "Развёрнуто" else "Свёрнуто"
    }.clickable(role = Role.Button, onClickLabel = if (expanded) "Скрыть подробности" else "Подробнее") {
        expanded = !expanded
    } else Modifier
    Column(Modifier.fillMaxWidth().testTag("event-${event.type.name}").clip(MaterialTheme.shapes.medium)
        .background(colors.surface).then(toggle).padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SkyGlyph(symbol, accent, Modifier.size(40.dp).background(accent.copy(alpha = .12f), CircleShape).padding(8.dp))
            Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                Text("${event.type.label} · $stamp", style = MaterialTheme.typography.labelMedium, color = accent)
                Text(event.title, style = MaterialTheme.typography.titleMedium)
            }
            if (reminders != null) event.showerObservation(place)?.let { ReminderBell(reminders, it) }
            if (hasDetail) AstroChevron(angle = if (expanded) -90f else 90f, tint = colors.onSurfaceVariant)
        }
        Text(if (expanded) event.detail else event.detail.substringAfter('\n'),
            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        if (event.solar) Text("Не смотрите прямо на Солнце. Для съёмки нужен специальный " +
            "солнечный фильтр перед объективом.", color = colors.error, style = MaterialTheme.typography.labelLarge)
    }
}
