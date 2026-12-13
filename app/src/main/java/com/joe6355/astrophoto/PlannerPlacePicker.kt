package com.joe6355.astrophoto

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.joe6355.astrophoto.ui.AstroPrimaryButton
import com.joe6355.astrophoto.ui.AstroTextButton
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun PlannerPlacePicker(current: PlannerPlace?, autoStart: Boolean, store: PlannerPlaceStore, onSelect: (PlannerPlace, Boolean) -> Unit) {
    val context = LocalContext.current
    var query by rememberSaveable { mutableStateOf("") }
    var manual by rememberSaveable { mutableStateOf(false) }
    var locating by rememberSaveable { mutableStateOf(autoStart && context.hasPlannerLocationPermission()) }
    var requesting by rememberSaveable { mutableStateOf(false) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    val select by rememberUpdatedState(onSelect)
    var finished by remember { mutableStateOf(false) }
    fun finish(place: PlannerPlace, device: Boolean) {
        if (finished) return
        finished = true
        locating = false
        select(place, device)
    }
    fun permissionResult() {
        requesting = false
        locating = context.hasPlannerLocationPermission()
        store.recordPermission(granted = locating)
        if (!locating) message = "Доступ к местоположению выключен. Можно найти город по названию."
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { permissionResult() }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { permissionResult() }
    fun requestPlace() {
        message = null
        when {
            context.hasPlannerLocationPermission() -> locating = true
            requesting -> return
            store.permissionDenied && context.findComponentActivity()
                ?.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_COARSE_LOCATION) == false ->
                settings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
            else -> {
                requesting = true
                permission.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
            }
        }
    }
    LaunchedEffect(Unit) {
        if (autoStart && !context.hasPlannerLocationPermission() && !store.permissionDenied) requestPlace()
    }
    LaunchedEffect(locating) {
        if (locating) {
            context.findComponentActivity()?.lifecycle?.repeatOnLifecycle(Lifecycle.State.STARTED) {
                val fix = try { context.locatePlannerPlace() } catch (_: SecurityException) { null }
                locating = false
                if (fix != null) finish(fix, true)
                else message = "Телефон не определил место. Выберите город или повторите на открытом воздухе."
            }
        }
    }
    Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AstroPrimaryButton(if (locating) "Определяем место…" else "Моё местоположение", ::requestPlace,
            Modifier.fillMaxWidth(), enabled = !locating)
        if (locating) LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        OutlinedTextField(query, { query = it; locating = false }, label = { Text("Найти город") }, singleLine = true,
            modifier = Modifier.fillMaxWidth())
        if (query.isBlank()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                (listOfNotNull(current) + plannerCities).distinct().forEach { city ->
                    FilterChip(selected = current == city, onClick = { finish(city, false) }, label = { Text(city.name) })
                }
            }
        } else {
            val catalogue by produceState<List<PlannerCity>?>(initialValue = null) {
                value = withContext(Dispatchers.IO) { readPlannerCities(context.assets.open("planner-cities.gzip")) }
            }
            key(query, catalogue) {
                val matches by produceState<List<PlannerCity>?>(initialValue = null) {
                    catalogue?.let { cities -> value = withContext(Dispatchers.Default) { searchPlannerCities(cities, query) } }
                }
                val results = matches
                when {
                    results == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    results.isEmpty() -> Text("Такого города нет в справочнике. Попробуйте ближайший город или «Моё местоположение».")
                    else -> results.forEach { result ->
                        Column(Modifier.fillMaxWidth().clickable(role = Role.Button) { finish(result.place, false) }
                            .padding(vertical = 7.dp)) {
                            Text(result.place.name, style = MaterialTheme.typography.titleMedium)
                            Text(result.area, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        }
        AstroTextButton("Указать координаты вручную", { manual = true; locating = false })
    }
    if (manual) ManualPlaceDialog(current, { manual = false }) { finish(it, false) }
}

@Composable
private fun ManualPlaceDialog(current: PlannerPlace?, dismiss: () -> Unit, select: (PlannerPlace) -> Unit) {
    var latitude by rememberSaveable { mutableStateOf(current?.latitude?.toString().orEmpty()) }
    var longitude by rememberSaveable { mutableStateOf(current?.longitude?.toString().orEmpty()) }
    val place = customPlannerPlace(latitude, longitude, ZoneId.systemDefault().id)
    AlertDialog(onDismissRequest = dismiss, title = { Text("Точка съёмки") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(latitude, { latitude = it }, label = { Text("Широта от −90 до 90") }, singleLine = true)
            OutlinedTextField(longitude, { longitude = it }, label = { Text("Долгота от −180 до 180") }, singleLine = true)
        }
    }, confirmButton = { AstroTextButton(onClick = { place?.let(select) }, enabled = place != null) { Text("Выбрать точку") } },
        dismissButton = { AstroTextButton(onClick = dismiss) { Text("Назад") } })
}
