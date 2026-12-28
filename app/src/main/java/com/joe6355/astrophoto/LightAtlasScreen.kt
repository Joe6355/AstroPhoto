package com.joe6355.astrophoto

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.joe6355.astrophoto.ui.*
import com.joe6355.astrophoto.ui.theme.AstroColors
import kotlinx.coroutines.*
import java.time.ZoneId
import kotlin.math.*

private val lightNames = listOf("Вода", "Мало огней", "Слабая засветка", "Умеренная засветка",
    "Заметная засветка", "Сильная засветка", "Очень ярко", "Нет данных")
private val atlasColors = listOf(0xFF091728, 0xFF1E2C56, 0xFF245781, 0xFF248B91, 0xFF73BCA4, 0xFFEE935E, 0xFFFFDF94, 0xFF3B444F)
private val atlasNight = listOf(0xFF090000, 0xFF270302, 0xFF450504, 0xFF620805, 0xFF850F08, 0xFFB91C11, 0xFFEA422D, 0xFF392121)

private val atlasViewSaver = listSaver<AtlasCamera, Double>(
    save = { listOf(it.settled.centre.lat, it.settled.centre.lon, it.settled.widthKm) },
    restore = { AtlasCamera(AtlasView(AtlasPoint(it[0], it[1]), it[2])) }
)

private fun nearestZone(point: AtlasPoint, place: PlannerPlace, cities: List<PlannerCity>): ZoneId {
    var zone = place.zone
    var best = point.distanceTo(AtlasPoint(place.latitude, place.longitude))
    for (city in cities) {
        val candidate = city.place
        if (abs(candidate.latitude - point.lat) * 111.0 >= best) continue
        val distance = point.distanceTo(AtlasPoint(candidate.latitude, candidate.longitude))
        if (distance < best) {
            best = distance
            zone = candidate.zone
        }
    }
    return zone
}

@Composable
internal fun LightAtlasScreen(place: PlannerPlace, onBack: () -> Unit, onSelect: (PlannerPlace) -> Unit) {
    val activity = LocalContext.current
    val context = activity.applicationContext
    val origin = remember(place) { AtlasPoint(place.latitude, place.longitude) }
    val camera = rememberSaveable(origin, saver = atlasViewSaver) { AtlasCamera(AtlasView(origin, 160.0)) }
    val night = MaterialTheme.colorScheme.primary == AstroColors.RedNightPrimary
    val palette = remember(night) { (if (night) atlasNight else atlasColors).map { it.toInt() }.toIntArray() }
    var failed by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirming by rememberSaveable { mutableStateOf(false) }
    var roads by rememberSaveable { mutableStateOf(true) }
    var explaining by rememberSaveable { mutableStateOf(false) }
    var search by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    val atlas by produceState<LightAtlas?>(null) {
        try {
            value = withContext(Dispatchers.IO) {
                val lines = try { AtlasLandmarks(context.assets.open("atlas-landmarks.bin")) }
                    catch (_: java.io.IOException) { null }
                LightAtlas(context.assets.open("night-lights.bin"), lines)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    val cities by produceState<List<PlannerCity>?>(null) {
        try {
            value = withContext(Dispatchers.IO) { context.plannerCitiesFromAssets() }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { value = emptyList() }
    }
    fun move(view: AtlasView, dragging: Boolean) {
        if (!camera.moving) {
            search?.cancel()
            search = null
            message = null
        }
        camera.move(view, dragging)
    }
    fun darker() {
        val data = atlas ?: return
        message = null
        search = scope.launch {
            try {
                val point = withContext(Dispatchers.Default) { data.darkerNear(origin) { ensureActive() } }
                if (point == null) message = "В 5–80 км нет мест с меньшей засветкой."
                else {
                    camera.move(AtlasView(point, maxOf(80.0, origin.distanceTo(point) * 2.5)))
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = "Не удалось выполнить поиск." }
            finally { if (isActive) search = null }
        }
    }
    fun route(point: AtlasPoint) {
        if (!point.openDirections { activity.startActivity(it) }) {
            Toast.makeText(context, "Нет навигатора или браузера. Нажмите на координаты, чтобы скопировать.",
                Toast.LENGTH_LONG).show()
        }
    }
    BackHandler { onBack() }
    AstroScaffold("Карта засветки", onBack = onBack, actions = {
        IconToggleButton(checked = roads, enabled = atlas?.landmarks != null, onCheckedChange = { roads = it }) {
            Icon(painterResource(R.drawable.ic_album_layers), "Дороги и реки")
        }
        IconButton(onClick = { explaining = true }) {
            Icon(painterResource(R.drawable.ic_album_info), "О карте и данных", tint = MaterialTheme.colorScheme.primary)
        }
    }) {
        if (failed) {
            Text("Не удалось прочитать карту. Откройте её ещё раз.", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.error)
            return@AstroScaffold
        }
        BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 14.dp)) {
            // Use the same constraints for the raster and its display. No state writes
            // during layout and no second pass just to discover the map aspect ratio.
            val wide = maxWidth > 600.dp && maxWidth > maxHeight
            val panelWidth = 310.dp
            val spacing = 14.dp
            val bottom = 10.dp
            val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val height = if (wide) maxHeight - bottom
                else (maxHeight - 202.dp * fontScale).coerceIn(224.dp, maxOf(224.dp, maxWidth * 2.5f))
            val aspect = with(LocalDensity.current) {
                val widthPx = if (wide) constraints.maxWidth - panelWidth.roundToPx() - spacing.roundToPx()
                    else constraints.maxWidth
                (height.roundToPx().toDouble() / widthPx.coerceAtLeast(1)).coerceIn(.1, 3.0)
            }
            val frame by rememberAtlasFrame(atlas, camera, aspect, palette, roads && atlas?.landmarks != null, night) {
                failed = true
            }
            val map: @Composable (Modifier) -> Unit = { modifier ->
                AtlasMap(camera, frame, cities.orEmpty(), origin, night, modifier.clip(MaterialTheme.shapes.large),
                    ::move, ::route)
            }
            val panel: @Composable () -> Unit = {
                AtlasPanel(camera, frame?.grid, origin, place.name, palette, message, search != null,
                    canSearch = atlas != null, onDarker = ::darker, onConfirm = { confirming = true }, onRoute = ::route)
            }
            if (wide) {
                Row(Modifier.fillMaxSize().padding(bottom = bottom), horizontalArrangement = Arrangement.spacedBy(spacing)) {
                    map(Modifier.weight(1f).fillMaxHeight())
                    Column(Modifier.width(panelWidth).verticalScroll(rememberScrollState())) { panel() }
                }
            } else {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    map(Modifier.fillMaxWidth().height(height))
                    panel()
                }
            }
            if (confirming) {
                val point = camera.settled.centre
                val valid = frame?.grid?.level(point) in 1..6 && origin.distanceTo(point) > .05
                AtlasConfirmation(point, place, cities, valid, { confirming = false }, onSelect)
            }
        }
    }
    if (explaining) AtlasHelp { explaining = false }
}

@Composable
private fun AtlasConfirmation(
    point: AtlasPoint, place: PlannerPlace, cities: List<PlannerCity>?, valid: Boolean,
    dismiss: () -> Unit, onSelect: (PlannerPlace) -> Unit
) {
    val zone by produceState<ZoneId?>(null, point, cities) {
        val catalogue = cities ?: return@produceState
        if (catalogue.isNotEmpty()) value = withContext(Dispatchers.Default) { nearestZone(point, place, catalogue) }
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text("Заменить место в плане?") },
        text = {
            Text(when {
                cities?.isEmpty() == true -> "Не удалось определить часовой пояс."
                zone == null -> "Определяем часовой пояс…"
                else -> "${point.coordinates()}\nПроверьте часовой пояс · ${zone?.id}"
            })
        },
        confirmButton = { AstroTextButton("Выбрать", {
            zone?.let { onSelect(PlannerPlace("Своя точка", point.lat, point.lon, it)) }
        }, enabled = valid && zone != null) }, dismissButton = { AstroTextButton("Отмена", dismiss) })
}

@Composable
private fun AtlasPanel(
    camera: AtlasCamera, grid: AtlasGrid?, origin: AtlasPoint, placeName: String, palette: IntArray,
    message: String?, searching: Boolean, canSearch: Boolean, onDarker: () -> Unit, onConfirm: () -> Unit,
    onRoute: (AtlasPoint) -> Unit
) {
    val point = camera.settled.centre
    val settled = !camera.moving
    val level = grid?.level(point)
    val distance = origin.distanceTo(point)
    val scale = remember(palette) { Brush.horizontalGradient((1..6).map { Color(palette[it]) }) }
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Text("Темнее", style = MaterialTheme.typography.labelSmall, color = muted)
        Box(Modifier.weight(1f).height(7.dp).background(scale, CircleShape))
        Text("Ярче", style = MaterialTheme.typography.labelSmall, color = muted)
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (level != null) {
            Box(Modifier.size(12.dp).background(Color(palette[level]), CircleShape))
            Spacer(Modifier.width(8.dp))
        }
        Text(level?.let(lightNames::get) ?: "…", Modifier.weight(1f).testTag("atlas-level"),
            style = MaterialTheme.typography.titleMedium)
        Text("VIIRS · 2024", style = MaterialTheme.typography.labelMedium, color = muted)
    }
    val hint = message ?: when {
        level == 0 -> "Для плана выберите точку на суше"
        level == 7 -> "За пределами карты засветки"
        distance <= .05 -> "Удерживайте точку на карте для маршрута"
        distance < 1.0 -> "${(distance * 1000).roundToInt()} м от «$placeName»"
        else -> "${distance.roundToInt()} км от «$placeName» · ${origin.directionTo(point)}"
    }
    Text(hint, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.bodySmall, color = muted)
    val coordinates = remember(point) { point.coordinates() }
    val context = LocalContext.current
    val enabled = settled && grid != null && !searching
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Row(Modifier.clip(MaterialTheme.shapes.small)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = "Скопировать координаты") {
                val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return@clickable
                clipboard.setPrimaryClip(ClipData.newPlainText("Координаты", coordinates))
                if (Build.VERSION.SDK_INT < 33) Toast.makeText(context, "Координаты скопированы", Toast.LENGTH_SHORT).show()
            }.heightIn(min = 48.dp).padding(end = 8.dp).testTag("atlas-coordinates"),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            Icon(painterResource(R.drawable.ic_album_copy), null, Modifier.size(17.dp), tint = muted)
            Text(coordinates, style = MaterialTheme.typography.titleMedium)
        }
        AstroTextButton({ onRoute(point) }, Modifier.testTag("atlas-route"), enabled,
            contentPadding = PaddingValues(horizontal = 4.dp)) {
            Icon(painterResource(R.drawable.ic_album_route), null, Modifier.size(19.dp))
            Spacer(Modifier.width(5.dp))
            Text("Маршрут")
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 10.dp).height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AstroPrimaryButton(onDarker, Modifier.weight(.9f).fillMaxHeight().testTag("atlas-darker"),
            enabled = settled && canSearch && !searching,
            colors = ButtonDefaults.filledTonalButtonColors(),
            contentPadding = PaddingValues(8.dp)) { Text(if (searching) "Ищем…" else "Темнее рядом") }
        AstroPrimaryButton(onConfirm, Modifier.weight(1.1f).fillMaxHeight().testTag("atlas-use"),
            enabled = settled && level in 1..6 && !searching && distance > .05,
            contentPadding = PaddingValues(8.dp)) { Text("Выбрать для плана") }
    }
}

@Composable
private fun AtlasHelp(close: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text("Как читать карту") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Коснитесь места или сдвиньте карту под прицел. Двойное касание приближает карту. Нажмите на координаты, чтобы их скопировать.")
                Text("Удерживайте точку или нажмите «Маршрут». Навигатору или браузеру передаются координаты выбранной точки. Дороги показаны схематично, проверьте подъезд.")
                Text("«Темнее рядом» ищет сушу в 5–80 км от исходной точки. Мишень возвращает к ней.")
                Text("Ночные огни VIIRS за 2024 год, шаг около 3 км. Цвета сглажены, оценка под прицелом взята из исходных данных. Погода и новые огни не учтены.")
                Text("VIIRS · EOG, T. Hengl (2025) · CC BY 4.0\nАдаптация AstroPhoto · doi.org/10.5281/zenodo.17294744\nNatural Earth · дороги и реки 1:10 млн · GeoNames",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }, confirmButton = { AstroTextButton("Понятно", close) })
}
