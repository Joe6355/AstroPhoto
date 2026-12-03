package com.joe6355.astrophoto

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
private fun plannerNow(): Instant {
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
                                onBack: () -> Unit, onOpenCamera: () -> Unit) {
    var selectedPlace by remember(store) { mutableStateOf(store.manualOverride()) }
    var choosingPlace by rememberSaveable { mutableStateOf(false) }
    var finding by rememberSaveable { mutableStateOf(false) }
    var target by rememberSaveable { mutableStateOf(PlannerTarget.PLEIADES) }
    var forecast by rememberSaveable { mutableStateOf(false) }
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
    val localClock = now.atZone(ZoneId.systemDefault())
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        AstroTopBar("План съёмки", onBack = onBack)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Column {
                Text("Сейчас на небе", style = MaterialTheme.typography.headlineSmall)
                Text("${localClock.format(dayLabel)} · ${localClock.format(clockLabel)}", Modifier.testTag("planner-clock"),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            AstroSecondaryButton("${place.name}  ·  Сменить место", { choosingPlace = true }, Modifier.fillMaxWidth())
            AstroCard(Modifier.fillMaxWidth()) {
                Text("На что навестись", style = MaterialTheme.typography.titleMedium)
                PlannerTarget.entries.forEachIndexed { index, obj ->
                    val position = remember(now, place, obj) { targetPosition(obj, place, now) }
                    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { target = obj; finding = true }
                        .padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(obj.label, style = MaterialTheme.typography.titleMedium)
                            Text(skyDirectionWords(position.azimuth, position.altitude),
                                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        }
                        Text("›", Modifier.padding(start = 12.dp), color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.headlineSmall)
                    }
                    if (index < PlannerTarget.entries.lastIndex) HorizontalDivider()
                }
            }
            AstroTextButton(if (forecast) "Скрыть прогноз" else "Прогноз на 7 ночей", { forecast = !forecast })
            if (forecast) NightForecast(place, target, now) { target = it }
        }
    }
    if (finding) Dialog(onDismissRequest = { finding = false },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        SkyFinderScreen(place, target, now, cameraPermission, requestCamera, onBack = { finding = false },
            onCamera = { finding = false; onOpenCamera() })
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
private fun NightForecast(place: PlannerPlace, target: PlannerTarget, now: Instant, onTarget: (PlannerTarget) -> Unit) {
    val first = firstPlannerNight(now, place)
    AstroCard(Modifier.fillMaxWidth()) {
        Text("Безлунные окна", style = MaterialTheme.typography.titleMedium)
        Text("Когда темно и цель над горизонтом · ${place.zone.id}", style = MaterialTheme.typography.bodySmall)
        AstroSegmentedControl(PlannerTarget.entries, target, { it.label }, onTarget)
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
