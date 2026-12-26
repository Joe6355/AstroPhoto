package com.joe6355.astrophoto

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.joe6355.astrophoto.ui.*
import com.joe6355.astrophoto.ui.theme.AstroColors
import kotlinx.coroutines.*
import java.time.ZoneId
import java.util.Locale
import kotlin.math.*

private val lightNames = listOf("Вода", "Мало огней", "Слабая засветка", "Умеренная засветка",
    "Заметная засветка", "Сильная засветка", "Очень ярко", "Нет данных")
private val atlasColors = listOf(0xFF0A1423, 0xFF243459, 0xFF245989, 0xFF248585, 0xFFA1944B, 0xFFDC763D, 0xFFFFCF84, 0xFF424752)
private val atlasNight = listOf(0xFF090000, 0xFF270302, 0xFF450504, 0xFF620805, 0xFF850F08, 0xFFB91C11, 0xFFEA422D, 0xFF392121)

private data class CityDot(val title: String, val x: Float, val y: Float)
private data class AtlasImage(val view: AtlasView, val image: ImageBitmap, val level: Int,
                              val labels: List<CityDot>, val zone: ZoneId)

private class AtlasData(val atlas: LightAtlas, val cities: List<PlannerCity>) {
    suspend fun render(view: AtlasView, size: IntSize, palette: IntArray, origin: PlannerPlace): AtlasImage =
        withContext(Dispatchers.Default) {
            val width = minOf(460, size.width)
            val height = (width * size.height.toDouble() / size.width).roundToInt().coerceIn(1, 960)
            val pixels = atlas.render(view, width, height, palette) { ensureActive() }
            val candidates = mutableListOf<CityDot>()
            var zone = origin.zone
            var best = view.centre.distanceTo(AtlasPoint(origin.latitude, origin.longitude))
            for (city in cities) {
                val point = city.place
                // Zooming the same selected coordinates must not change their time zone.
                if (abs(point.latitude - view.centre.lat) * 111.0 < best) {
                    val distance = view.centre.distanceTo(AtlasPoint(point.latitude, point.longitude))
                    if (distance < best) {
                        best = distance
                        zone = point.zone
                    }
                }
                if (candidates.size >= 120) continue
                val y = view.y(point.latitude)
                if (abs(y) > height * .5 / width) continue
                val x = view.x(point.longitude)
                if (abs(x) <= .5) candidates += CityDot(point.name, x.toFloat(), y.toFloat())
            }
            AtlasImage(view, Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888).asImageBitmap(),
                atlas.level(view.centre), candidates, zone)
        }
}

@Composable
internal fun LightAtlasScreen(place: PlannerPlace, onBack: () -> Unit, onSelect: (PlannerPlace) -> Unit) {
    val context = LocalContext.current.applicationContext
    val origin = remember(place) { AtlasPoint(place.latitude, place.longitude) }
    var lat by rememberSaveable { mutableDoubleStateOf(origin.lat) }
    var lon by rememberSaveable { mutableDoubleStateOf(origin.lon) }
    var km by rememberSaveable { mutableDoubleStateOf(160.0) }
    val view = AtlasView(AtlasPoint(lat, lon), km)
    var size by remember { mutableStateOf(IntSize.Zero) }
    val night = MaterialTheme.colorScheme.primary == AstroColors.RedNightPrimary
    val palette = remember(night) { (if (night) atlasNight else atlasColors).map { it.toInt() }.toIntArray() }
    var failed by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var confirming by rememberSaveable { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val data by produceState<AtlasData?>(null) {
        try {
            value = withContext(Dispatchers.IO) {
                AtlasData(LightAtlas(context.assets.open("night-lights.bin")), context.plannerCitiesFromAssets())
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    val rendered by produceState<AtlasImage?>(null, view, size, data, palette) {
        if (size.width <= 0 || size.height <= 0) return@produceState
        try { value = data?.render(view, size, palette, place) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    val current = rendered?.takeIf { it.view == view && !failed }
    val level = current?.level
    val distance = origin.distanceTo(view.centre)
    val coords = String.format(Locale.ROOT, "%.3f°, %.3f°", lat, lon)
    fun move(point: AtlasPoint, width: Double) {
        lat = point.lat
        lon = point.lon
        km = width.coerceIn(40.0, 640.0)
        message = null
    }
    BackHandler { onBack() }
    AstroScaffold("Карта засветки", onBack = onBack) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)) {
            if (failed) {
                Text("Не удалось прочитать карту. Откройте её ещё раз.", color = MaterialTheme.colorScheme.error)
                return@Column
            }
            Text("Ночные огни · VIIRS, 2024", style = MaterialTheme.typography.labelLarge)
            AtlasCanvas(rendered, view, origin, night, Modifier.fillMaxWidth().height(278.dp).onSizeChanged { size = it }
                .clip(MaterialTheme.shapes.medium).testTag("light-map").semantics {
                    contentDescription = "Карта ночных огней. Ширина ${km.roundToInt()} км. Центр $coords."
                }, ::move)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Темнее", style = MaterialTheme.typography.labelSmall)
                for (i in 1..6) Box(Modifier.weight(1f).padding(horizontal = 2.dp).height(10.dp).background(Color(palette[i])))
                Text("Ярче", style = MaterialTheme.typography.labelSmall)
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(level?.let(lightNames::get) ?: "Загрузка…", style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.testTag("atlas-level"))
                    Text(coords, style = MaterialTheme.typography.bodyMedium)
                }
                IconButton({ move(view.centre, km * 2) }, enabled = km < 640, modifier = Modifier.semantics {
                    contentDescription = "Отдалить" }) { Text("−", style = MaterialTheme.typography.headlineSmall) }
                IconButton({ move(view.centre, km / 2) }, enabled = km > 40, modifier = Modifier.semantics {
                    contentDescription = "Приблизить" }) { Text("+", style = MaterialTheme.typography.headlineSmall) }
            }
            Text(if (distance < .5) "Центр · ${place.name}" else
                "${distance.roundToInt()} км на ${origin.directionTo(view.centre)} от точки «${place.name}»",
                style = MaterialTheme.typography.bodyMedium)
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AstroSecondaryButton("К исходной точке", { move(origin, 160.0) }, Modifier.weight(1f).fillMaxHeight())
                AstroSecondaryButton(if (searching) "Ищем…" else "Темнее рядом", {
                    val atlas = data?.atlas ?: return@AstroSecondaryButton
                    searching = true
                    scope.launch {
                        try {
                            val point = withContext(Dispatchers.Default) { atlas.darkerNear(origin) { ensureActive() } }
                            if (point == null) message = "В радиусе 5–80 км от исходной точки не нашли сушу с меньшей засветкой."
                            else {
                                move(point, maxOf(80.0, origin.distanceTo(point) * 2.5))
                                message = "Пример более тёмного района. Проверьте доступность и маршрут самостоятельно."
                            }
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { message = "Не удалось выполнить поиск." }
                        finally { searching = false }
                    }
                }, Modifier.weight(1f).fillMaxHeight().testTag("atlas-darker"), data != null && !searching)
            }
            message?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium) }
            AstroPrimaryButton("Выбрать для плана", { confirming = true }, Modifier.fillMaxWidth().testTag("atlas-use"),
                enabled = level != null && level in 1..6 && !searching && distance > .05)
            Text("Переместите карту или коснитесь точки. Крест показывает выбранное место. " +
                "Оценка по огням на земле и вокруг, шаг около 3 км. Это ориентир по архиву, " +
                "без учёта погоды и новых источников света. Вода и полярные области исключены из поиска.",
                style = MaterialTheme.typography.bodySmall)
            Text("VIIRS · EOG, T. Hengl (2025) · CC BY 4.0\nАдаптация AstroPhoto · doi.org/10.5281/zenodo.17294744\nNatural Earth · GeoNames",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (confirming && current != null) {
        AlertDialog(onDismissRequest = { confirming = false }, title = { Text("Сохранить точку?") },
            text = { Text("$coords\nЧасовой пояс по ближайшему городу или исходной точке · ${current.zone.id}. " +
                "Проверьте его, если рядом граница. Эта точка заменит выбранное место в планировщике.") },
            confirmButton = { AstroTextButton("Выбрать", {
                onSelect(PlannerPlace("Своя точка", lat, lon, current.zone))
            }) }, dismissButton = { AstroTextButton("Отмена", { confirming = false }) })
    }
}

@Composable
private fun AtlasCanvas(frame: AtlasImage?, view: AtlasView, origin: AtlasPoint, night: Boolean, modifier: Modifier,
                        move: (AtlasPoint, Double) -> Unit) {
    val latest by rememberUpdatedState(view)
    val change by rememberUpdatedState(move)
    val ink = if (night) AstroColors.RedNightPrimary else Color.White
    val style = MaterialTheme.typography.labelSmall.copy(color = ink, shadow = Shadow(Color.Black, Offset(1f, 1f), 3f))
    val measurer = rememberTextMeasurer(cacheSize = 32)
    Canvas(modifier.background(Color.Black).pointerInput(Unit) {
        detectTapGestures { point ->
            val t = latest
            change(t.at(point.x / size.width.toDouble() - .5, (point.y - size.height * .5) / size.width), t.widthKm)
        }
    }.pointerInput(Unit) {
        detectTransformGestures { centre, pan, zoom, _ ->
            val t = latest
            val width = (t.widthKm / zoom).coerceIn(40.0, 640.0)
            val scale = 1 - width / t.widthKm
            val x = ((centre.x - size.width * .5) * scale - pan.x) / size.width
            val y = ((centre.y - size.height * .5) * scale - pan.y) / size.width
            change(t.at(x, y), width)
        }
    }) {
        if (frame == null) return@Canvas
        drawImage(frame.image, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
            filterQuality = FilterQuality.None)
        val occupied = mutableListOf(Rect(center, 16.dp.toPx()))
        for (city in frame.labels) {
            val dot = center + Offset(city.x, city.y) * size.width
            val name = measurer.measure(city.title, style, maxLines = 1)
            val top = dot + Offset(5.dp.toPx(), -name.size.height / 2f)
            val bounds = Rect(top, Size(name.size.width.toFloat(), name.size.height.toFloat())).inflate(5.dp.toPx())
            if (bounds.left < 0 || bounds.top < 0 || bounds.right > size.width || bounds.bottom > size.height - 34.dp.toPx()
                || occupied.any { it.overlaps(bounds) }) continue
            drawCircle(Color.Black, 3.dp.toPx(), dot)
            drawCircle(ink, 1.7.dp.toPx(), dot)
            drawRoundRect(Color.Black.copy(alpha = .53f), bounds.topLeft, bounds.size)
            drawText(name, topLeft = top)
            occupied += bounds
            if (occupied.size == 9) break
        }
        val t = frame.view
        val base = center + Offset(t.x(origin.lon).toFloat(), t.y(origin.lat).toFloat()) * size.width
        drawCircle(ink, 6.dp.toPx(), base, style = Stroke(1.5.dp.toPx()))
        drawFinderCrosshair(ink)
        val distance = listOf(5, 10, 20, 50, 100).last { it < t.widthKm / 3 }
        val anchor = Offset(14.dp.toPx(), size.height - 11.dp.toPx())
        val end = anchor + Offset(size.width * distance / t.widthKm.toFloat(), 0f)
        drawLine(Color.Black, anchor, end, 5.dp.toPx())
        drawLine(ink, anchor, end, 2.dp.toPx())
        drawText(measurer, "$distance км", anchor - Offset(0f, 21.dp.toPx()), style)
        drawText(measurer, "С ↑", Offset(size.width - 42.dp.toPx(), size.height - 28.dp.toPx()), style)
    }
}
