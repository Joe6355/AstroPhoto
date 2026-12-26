package com.joe6355.astrophoto

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.joe6355.astrophoto.ui.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private val plannerLocale = Locale.forLanguageTag("ru")
private val dayLabel = DateTimeFormatter.ofPattern("EEE, d MMM", plannerLocale)
private val clockLabel = DateTimeFormatter.ofPattern("HH:mm", plannerLocale)

@Composable
internal fun plannerNow(): Instant {
    val lifecycle = LocalContext.current.findComponentActivity()?.lifecycle
    val now by produceState(Instant.now(), lifecycle) {
        lifecycle?.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                value = Instant.now()
                delay(2_000)
            }
        }
    }
    return now
}

@Composable
internal fun NightPlannerScreen(store: PlannerPlaceStore, cameraPermission: Boolean, requestCamera: () -> Unit,
                                onBack: () -> Unit, onOpenCamera: (SkyGuide) -> Unit) {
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
            AstroTopBar("Место наблюдения", onBack = onBack)
            PlannerPlacePicker(store.savedPlace(), true, store, ::choose)
        }
        return
    }
    val now = plannerNow()
    var calibration by remember(place) { mutableStateOf<FinderCorrection?>(null) }
    val mapState = rememberSaveableStateHolder()
    val plannerScroll = rememberScrollState()
    if (showingLights) {
        LightAtlasScreen(place, onBack = { showingLights = false }, onSelect = {
            choose(it, false)
            showingLights = false
        })
        return
    }
    if (showingCalendar) {
        SkyCalendarScreen(place, now.atZone(place.zone).toLocalDate()) { showingCalendar = false }
        return
    }
    val aimAt = { selected: PlannerTarget ->
        target = selected
        finding = true
    }
    if (showingMap && !finding) {
        mapState.SaveableStateProvider("sky-map") {
            SkyMapScreen(place, now, calibration, onBack = { showingMap = false }, onAim = aimAt)
        }
        BackHandler { showingMap = false }
        return
    }
    val localClock = now.atZone(ZoneId.systemDefault())
    val (above, below) = remember(place, now) {
        plannerPositions(place, now).partition { (_, position) -> position.altitude >= 0 }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        AstroTopBar("План съёмки", onBack = onBack)
        Column(Modifier.fillMaxSize().verticalScroll(plannerScroll).padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column {
                Text("Сейчас на небе", style = MaterialTheme.typography.headlineSmall)
                Text("${localClock.format(dayLabel)} · ${localClock.format(clockLabel)}", Modifier.testTag("planner-clock"),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            AstroSecondaryButton("${place.name}  ·  Сменить место", { choosingPlace = true }, Modifier.fillMaxWidth())
            AstroSecondaryButton("Карта неба", { showingMap = true }, Modifier.fillMaxWidth())
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AstroSecondaryButton("Календарь событий", { showingCalendar = true },
                    Modifier.weight(1f).fillMaxHeight().testTag("open-sky-calendar"))
                AstroSecondaryButton("Карта засветки", { showingLights = true },
                    Modifier.weight(1f).fillMaxHeight().testTag("open-light-atlas"))
            }
            AstroTextButton(if (forecast) "Скрыть прогноз" else "Прогноз на 7 ночей", { forecast = !forecast })
            if (forecast) NightForecast(place, target, now) { target = it }
            if (above.isNotEmpty()) {
                AstroCard(Modifier.fillMaxWidth()) {
                    Text("Над горизонтом", style = MaterialTheme.typography.titleMedium)
                    above.forEachIndexed { index, (obj, position) ->
                        if (index > 0) HorizontalDivider()
                        PlannerTargetRow(obj, skyDirectionWords(position.azimuth, position.altitude), aimAt)
                    }
                }
            }
            if (below.isNotEmpty()) {
                AstroTextButton(if (showBelowHorizon) "Скрыть цели под горизонтом" else "Под горизонтом · ${below.size}",
                    { showBelowHorizon = !showBelowHorizon })
                if (showBelowHorizon) AstroCard(Modifier.fillMaxWidth()) {
                    below.forEachIndexed { index, (obj, _) ->
                        if (index > 0) HorizontalDivider()
                        PlannerTargetRow(obj, null, aimAt)
                    }
                }
            }
        }
    }
    if (finding) {
        val guide = SkyGuide(place, target, calibration)
        SkyFinderDialog(guide, now, cameraPermission, requestCamera, onBack = { finding = false },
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

@Composable
internal fun PlannerTargetRow(target: PlannerTarget, hint: String?, onClick: (PlannerTarget) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("planner-target-${target.name}").clickable(role = Role.Button) { onClick(target) }
        .padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(target.label, style = MaterialTheme.typography.titleMedium)
            if (hint != null) Text(hint, color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall)
        }
        AstroChevron(Modifier.padding(start = 12.dp))
    }
}

@Composable
private fun NightForecast(place: PlannerPlace, target: PlannerTarget, now: Instant, onTarget: (PlannerTarget) -> Unit) {
    val first = firstPlannerNight(now, place)
    AstroCard(Modifier.fillMaxWidth()) {
        Text(target.timing.title, style = MaterialTheme.typography.titleMedium)
        Text("${target.timing.description} · ${place.zone.id}", style = MaterialTheme.typography.bodySmall)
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
        key(first, place, target) {
            val week by produceState<List<PlannerNight?>?>(null) {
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
            if (week == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            week?.forEachIndexed { index, night ->
                Text(first.plusDays(index.toLong()).format(dayLabel), style = MaterialTheme.typography.labelLarge)
                Text(night?.windows?.takeIf { it.isNotEmpty() }?.joinToString(" · ") {
                    fun time(at: Instant): String {
                        val local = at.plusSeconds(30).atZone(place.zone)
                        val clock = local.format(clockLabel)
                        return if (place.zone.rules.getValidOffsets(local.toLocalDateTime()).size > 1) "$clock (${local.offset})" else clock
                    }
                    "${time(it.start)} – ${time(it.end)}"
                } ?: night?.emptyReason ?: "Расчёт недоступен", style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}
