package com.joe6355.astrophoto

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.joe6355.astrophoto.ui.*
import com.joe6355.astrophoto.ui.theme.warning
import io.github.cosinekitty.astronomy.Topocentric
import kotlin.math.roundToInt
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private val plannerLocale = Locale.forLanguageTag("ru")
internal val dayLabel = DateTimeFormatter.ofPattern("EEE, d MMM", plannerLocale)
private val clockLabel = DateTimeFormatter.ofPattern("HH:mm", plannerLocale)
private val nightStart = DateTimeFormatter.ofPattern("EEE, d", plannerLocale)
private val nightEnd = DateTimeFormatter.ofPattern("d MMM", plannerLocale)

internal fun plannerClockText(now: Instant, site: ZoneId, device: ZoneId): String {
    val local = now.atZone(site)
    val phone = now.atZone(device)
    val stamp = "${local.format(dayLabel)} · ${local.format(clockLabel)}"
    if (local.offset == phone.offset) return stamp
    val date = if (phone.toLocalDate() != local.toLocalDate()) "${phone.format(nightEnd)} · " else ""
    return "$stamp\nНа телефоне · $date${phone.format(clockLabel)}"
}

internal fun nightLabel(date: LocalDate): String {
    val next = date.plusDays(1)
    return if (date.month == next.month) "${date.format(nightStart)}–${next.format(nightEnd)}"
        else "${date.format(nightEnd)} – ${next.format(nightEnd)}"
}

@Composable
internal fun plannerNow(periodMillis: Long = 2_000L): Instant {
    val lifecycle = LocalContext.current.findComponentActivity()?.lifecycle
    val now by produceState(remember { Instant.now() }, lifecycle, periodMillis) {
        lifecycle?.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val instant = Instant.now()
                if (value.toEpochMilli() / periodMillis != instant.toEpochMilli() / periodMillis) value = instant
                delay(periodMillis - instant.toEpochMilli().mod(periodMillis))
            }
        }
    }
    return now
}

@Composable
internal fun NightPlannerScreen(store: PlannerPlaceStore, cameraPermission: Boolean, requestCamera: () -> Unit,
                                onBack: () -> Unit, onOpenCamera: (SkyGuide) -> Unit,
                                fromReminder: Boolean = false) {
    val reminders = rememberReminderController()
    var selectedPlace by remember(store) { mutableStateOf(store.manualOverride()) }
    var choosingPlace by rememberSaveable { mutableStateOf(false) }
    var finding by rememberSaveable { mutableStateOf(false) }
    var showingMap by rememberSaveable { mutableStateOf(false) }
    var showingCalendar by rememberSaveable { mutableStateOf(false) }
    var showingLights by rememberSaveable { mutableStateOf(false) }
    var target by rememberSaveable { mutableStateOf(PlannerTarget.PLEIADES) }
    var forecast by rememberSaveable { mutableStateOf(false) }
    var showBelowHorizon by rememberSaveable { mutableStateOf(false) }
    fun choose(place: PlannerPlace, device: Boolean) {
        store.select(place, device)
        selectedPlace = place
        choosingPlace = false
    }
    val place = selectedPlace
    if (place == null) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            AstroTopBar("Место наблюдения", onBack = onBack) { ReminderBell(reminders) }
            // A one-time GPS grant can have expired since the reminder was set.
            PlannerPlacePicker(store.savedPlace(), !fromReminder, store, ::choose)
        }
        return
    }
    var calibration by remember(place) { mutableStateOf<FinderCorrection?>(null) }
    val mapState = rememberSaveableStateHolder()
    val plannerScroll = rememberLazyListState()
    if (showingLights) {
        LightAtlasScreen(place, onBack = { showingLights = false }, onSelect = {
            choose(it, false)
            showingLights = false
        })
        return
    }
    if (showingCalendar) {
        SkyCalendarScreen(place, plannerNow(60_000L).atZone(place.zone).toLocalDate(), reminders) { showingCalendar = false }
        return
    }
    val aimAt = { selected: PlannerTarget ->
        target = selected
        finding = true
    }
    if (showingMap && !finding) {
        mapState.SaveableStateProvider("sky-map") {
            SkyMapScreen(place, plannerNow(), calibration, onBack = { showingMap = false }, onAim = aimAt)
        }
        BackHandler { showingMap = false }
        return
    }
    val now = plannerNow(60_000L)
    val clock = plannerClockText(now, place.zone, ZoneId.systemDefault())
    val largeText = LocalDensity.current.fontScale >= 1.3f
    val sky by key(place) {
        produceState<Pair<List<TargetEntry>, List<TargetEntry>>?>(null, now) {
            value = withContext(Dispatchers.Default) {
                plannerPositions(place, now).partition { (_, position) -> position.altitude >= 0 }
            }
        }
    }
    AstroScaffold("План съёмки", onBack = onBack, actions = { ReminderBell(reminders) }) {
        LazyColumn(Modifier.fillMaxSize().testTag("planner-list"), state = plannerScroll,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
            item("planner-tools") {
                val colors = MaterialTheme.colorScheme
                Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                    .clickable(role = Role.Button, onClickLabel = "Сменить место") { choosingPlace = true }
                    .testTag("planner-place").padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    SkyGlyph(SkySymbol.LOCATION, colors.primary, Modifier.size(26.dp))
                    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                        Text(place.name, style = MaterialTheme.typography.titleMedium)
                        Text(clock, Modifier.testTag("planner-clock"),
                            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    }
                    if (!largeText) Text("Сменить", style = MaterialTheme.typography.labelLarge, color = colors.primary)
                    AstroChevron(Modifier.padding(start = 2.dp))
                }
                BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    val stacked = maxWidth < 265.dp * LocalDensity.current.fontScale
                    val tools: @Composable (Modifier) -> Unit = { slot ->
                        PlannerTool("Карта неба", SkySymbol.SKY, colors.primary, slot.testTag("open-sky-map"), stacked) { showingMap = true }
                        PlannerTool("Календарь", SkySymbol.CALENDAR, colors.secondary, slot.testTag("open-sky-calendar"), stacked) { showingCalendar = true }
                        PlannerTool("Засветка", SkySymbol.LIGHTS, colors.warning, slot.testTag("open-light-atlas"), stacked) { showingLights = true }
                    }
                    if (stacked) Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        tools(Modifier.fillMaxWidth())
                    } else Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                        horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        tools(Modifier.weight(1f).fillMaxHeight())
                    }
                }
                Row(Modifier.fillMaxWidth().padding(top = 4.dp).heightIn(min = 50.dp)
                    .clip(MaterialTheme.shapes.medium).clickable(role = Role.Button) { forecast = !forecast }
                    .padding(horizontal = 6.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    SkyGlyph(SkySymbol.MOON, colors.primary, Modifier.size(21.dp))
                    Text(if (forecast) "Скрыть прогноз" else "Прогноз на 7 ночей", Modifier.weight(1f).padding(horizontal = 10.dp),
                        style = MaterialTheme.typography.labelLarge, color = colors.primary)
                    AstroChevron(angle = if (forecast) -90f else 90f)
                }
            }
            if (forecast) item("forecast") {
                NightForecast(place, target, now, reminders = reminders) { target = it }
                Spacer(Modifier.height(10.dp))
            }
            val partition = sky
            if (partition == null) {
                item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            } else {
                val (above, below) = partition
                item("horizon") {
                    FlowRow(Modifier.fillMaxWidth().selectableGroup(), maxItemsInEachRow = if (largeText) 1 else 2) {
                        HorizonTab("Над горизонтом · ${above.size}", !showBelowHorizon, Modifier.weight(1f)) { showBelowHorizon = false }
                        HorizonTab("Под горизонтом · ${below.size}", showBelowHorizon, Modifier.weight(1f)) { showBelowHorizon = true }
                    }
                    Spacer(Modifier.height(8.dp))
                }
                val entries = if (showBelowHorizon) below else above
                itemsIndexed(entries, key = { _, entry -> entry.first.name }, contentType = { _, _ -> "sky-target" }) { index, entry ->
                    PlannerTargetRow(entry.first, entry.second, index == 0, index == entries.lastIndex, largeText, aimAt)
                }
            }
        }
    }
    if (finding) {
        val guide = SkyGuide(place, target, calibration)
        SkyFinderDialog(guide, plannerNow(), cameraPermission, requestCamera, onBack = { finding = false },
            onCamera = {
                finding = false
                onOpenCamera(guide)
            }, onCalibrationChanged = { calibration = it })
    }
    if (choosingPlace) Dialog(onDismissRequest = { choosingPlace = false }) {
        Surface(shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp) {
            Column(Modifier.fillMaxWidth().heightIn(max = 680.dp)) {
                AstroTopBar("Место наблюдения", onBack = { choosingPlace = false })
                PlannerPlacePicker(store.savedPlace(), false, store, ::choose)
            }
        }
    }
}

private typealias TargetEntry = Pair<PlannerTarget, Topocentric>

@Composable
private fun PlannerTool(label: String, symbol: SkySymbol, accent: Color, modifier: Modifier, stacked: Boolean,
                        onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val gradient = remember(accent, colors.surface) {
        Brush.linearGradient(listOf(lerp(colors.surface, accent, .13f), colors.surface))
    }
    val button = modifier.clip(MaterialTheme.shapes.medium).background(gradient)
        .clickable(role = Role.Button, onClick = onClick)
    if (stacked) Row(button.heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        SkyGlyph(symbol, accent, Modifier.size(24.dp))
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
        AstroChevron(tint = accent)
    } else Column(button.padding(horizontal = 4.dp, vertical = 13.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(7.dp)) {
        SkyGlyph(symbol, accent, Modifier.size(30.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
    }
}

@Composable
private fun HorizonTab(label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.heightIn(min = 48.dp).selectable(selected, role = Role.Tab, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Text(label, Modifier.padding(vertical = 10.dp), style = MaterialTheme.typography.labelLarge,
            color = if (selected) colors.primary else colors.onSurfaceVariant, textAlign = TextAlign.Center)
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp)
            .background(if (selected) colors.primary else colors.outlineVariant.copy(alpha = .4f)))
    }
}

@Composable
private fun PlannerTargetRow(target: PlannerTarget, position: Topocentric, first: Boolean, last: Boolean,
                             largeText: Boolean, onClick: (PlannerTarget) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val symbol = when {
        target == PlannerTarget.MOON -> SkySymbol.MOON
        target.body != null -> SkySymbol.PLANET
        target.pattern != null -> SkySymbol.SKY
        target.deepSkyKind == DeepSkyKind.CLUSTER -> SkySymbol.CLUSTER
        target.deepSkyKind == DeepSkyKind.GALAXY -> SkySymbol.GALAXY
        target.deepSkyKind == DeepSkyKind.NEBULA -> SkySymbol.NEBULA
        else -> SkySymbol.STAR
    }
    val tint = when (symbol) {
        SkySymbol.MOON, SkySymbol.PLANET -> colors.warning
        SkySymbol.CLUSTER, SkySymbol.GALAXY, SkySymbol.NEBULA -> colors.secondary
        else -> colors.primary
    }
    val top = if (first) 20.dp else 0.dp
    val bottom = if (last) 20.dp else 0.dp
    val corners = if (first || last) Modifier.clip(RoundedCornerShape(top, top, bottom, bottom)) else Modifier
    Row(Modifier.fillMaxWidth().then(corners).background(colors.surface)
        .heightIn(min = 60.dp).testTag("planner-target-${target.name}")
        .semantics { stateDescription = skyDirectionWords(position.azimuth, position.altitude) }
        .clickable(role = Role.Button) { onClick(target) }.padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically) {
        SkyGlyph(symbol, tint, Modifier.size(36.dp).background(tint.copy(alpha = .09f), CircleShape).padding(7.dp))
        val direction = "${compassDirection(position.azimuth)}  ${position.altitude.roundToInt()}°"
        val name = Modifier.weight(1f).padding(horizontal = 10.dp)
        if (largeText) {
            Column(name) {
                Text(target.label, style = MaterialTheme.typography.titleSmall)
                Text(direction, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        } else {
            Text(target.label, name, style = MaterialTheme.typography.titleSmall)
            Text(direction, style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
        }
        AstroChevron(Modifier.padding(start = 6.dp), tint = colors.onSurfaceVariant.copy(alpha = .7f))
    }
}

@Composable
internal fun NightForecast(
    place: PlannerPlace, target: PlannerTarget, now: Instant, source: CloudSource? = null,
    reminders: ReminderController? = null,
    onTarget: (PlannerTarget) -> Unit
) {
    val context = LocalContext.current.applicationContext
    val weather = source ?: remember(context) { MetCloudSource(context) }
    val first = remember(place, now) { firstPlannerNight(now, place) }
    AstroCard(Modifier.fillMaxWidth()) {
        Text(target.timing.title, style = MaterialTheme.typography.titleMedium)
        Text(target.timing.description, style = MaterialTheme.typography.bodySmall)
        Box {
            var choosingTarget by remember { mutableStateOf(false) }
            AstroSecondaryButton("${target.label} ▾", { choosingTarget = true }, Modifier.fillMaxWidth())
            DropdownMenu(choosingTarget, { choosingTarget = false }, Modifier.heightIn(max = 380.dp)) {
                PlannerTarget.entries.forEach { item ->
                    DropdownMenuItem(text = { Text(item.label) }, modifier = Modifier.testTag("forecast-target-${item.name}"), onClick = {
                        choosingTarget = false
                        onTarget(item)
                    })
                }
            }
        }
        val week by key(first, place, target) {
            produceState<List<PlannerNight?>?>(null) {
                value = withContext(Dispatchers.Default) {
                    (0L..6L).map { offset ->
                        ensureActive()
                        try { calculatePlannerNight(first.plusDays(offset), place, target) }
                        catch (error: io.github.cosinekitty.astronomy.InternalError) {
                            android.util.Log.w("NightPlanner", "Could not calculate a night", error)
                            null
                        }
                    }
                }
            }
        }
        CloudPanel(place, now, weather, week) { index, night, clouds ->
            key(first, target, index) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        ForecastNightRow(nightLabel(first.plusDays(index.toLong())), place.zone, night, clouds, now)
                    }
                    if (reminders != null) night?.observationFor(place, target, clouds, now)?.let {
                        ReminderBell(reminders, it)
                    }
                }
            }
        }
    }
}
