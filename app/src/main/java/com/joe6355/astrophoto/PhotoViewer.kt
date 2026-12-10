package com.joe6355.astrophoto

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import java.util.Locale
import kotlin.math.pow

internal class PhotoViewState(exposureState: MutableFloatState = mutableFloatStateOf(0f)) {
    var zoom by mutableFloatStateOf(1f)
    var focus by mutableStateOf(Offset(0.5f, 0.5f))
    var exposure by exposureState
    fun reset() { zoom = 1f; focus = Offset(0.5f, 0.5f) }
    fun apply(viewport: PhotoViewport) { zoom = viewport.zoom; focus = viewport.boundedFocus }
}

internal class PhotoLayers(val enabled: MutableState<Boolean>, val names: MutableState<Boolean>,
                          val lines: MutableState<Boolean>, val objects: MutableState<Boolean>)

@Composable
internal fun rememberPhotoLayers(owner: Any, target: PlannerTarget?): PhotoLayers {
    val enabled = rememberSaveable(owner, target) { mutableStateOf(target != null && target.body == null) }
    val names = rememberSaveable(owner, target) { mutableStateOf(true) }
    val lines = rememberSaveable(owner, target) { mutableStateOf(true) }
    val objects = rememberSaveable(owner, target) { mutableStateOf(target?.isDeepSky == true) }
    return remember(enabled, names, lines, objects) { PhotoLayers(enabled, names, lines, objects) }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun PhotoViewControls(state: PhotoViewState, modifier: Modifier = Modifier,
    onNativeSize: (() -> Unit)? = null, compact: Boolean = false,
    starControl: (@Composable () -> Unit)? = null) {
    Column(modifier) {
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = state::reset, modifier = Modifier.align(Alignment.CenterVertically)) { Text("Вписать") }
            if (onNativeSize != null) TextButton(onClick = onNativeSize,
                modifier = Modifier.align(Alignment.CenterVertically)) { Text("1:1") }
            FilterChip(selected = state.exposure > 0f, modifier = Modifier.align(Alignment.CenterVertically),
                onClick = { state.exposure = if (state.exposure > 0f) 0f else 3f }, label = { Text("Подсветка") })
            if (starControl != null) Box(Modifier.align(Alignment.CenterVertically)) { starControl() }
        }
        if (state.exposure > 0f) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(String.format(Locale.US, "+%.1f EV", state.exposure),
                    style = MaterialTheme.typography.labelSmall)
                Slider(value = state.exposure, onValueChange = { state.exposure = it },
                    valueRange = 0.1f..6f, modifier = Modifier.weight(1f).testTag("photo-exposure"))
            }
            Text(if (compact) "Файл не меняется" else "Подсветка только для просмотра — файл не меняется",
                style = MaterialTheme.typography.labelSmall)
        }
    }
}

private sealed interface PhotoStarStatus {
    data class Identified(val solution: PhotoStarSolution) : PhotoStarStatus
    data object Unconfirmed : PhotoStarStatus
    data object Unavailable : PhotoStarStatus
}

/** Decodes the visible area again as zoom changes, rather than enlarging a thumbnail. */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun PhotoViewer(source: ImageSourceReference, modifier: Modifier = Modifier,
    state: PhotoViewState = remember(source) { PhotoViewState() }, showControls: Boolean = true,
    gesturesEnabled: Boolean = true, annotateStars: Boolean = false, initialTarget: PlannerTarget? = null,
    layers: PhotoLayers = rememberPhotoLayers(source, initialTarget), inPager: Boolean = false, activePage: Boolean = true) {
    val context = LocalContext.current
    var decoder by remember(source) { mutableStateOf<PhotoRegionSource?>(null) }
    var overview by remember(source) { mutableStateOf<PhotoTile?>(null) }
    var tile by remember(source) { mutableStateOf<PhotoTile?>(null) }
    var error by remember(source) { mutableStateOf<String?>(null) }
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    val initialFigure = initialTarget?.takeIf { it.pattern != null }?.photoFigureLabel
    var showStars by layers.enabled
    var selectedFigure by remember(source, initialFigure) { mutableStateOf(initialFigure) }
    var showStarNames by layers.names
    var showFigureLines by layers.lines
    var showObjects by layers.objects
    var starStatus by remember(source) { mutableStateOf<PhotoStarStatus?>(null) }
    val annotations = (starStatus as? PhotoStarStatus.Identified)?.solution?.takeIf { showStars }
    val hasFigures = !annotations?.figures.isNullOrEmpty()
    val hasObjects = !annotations?.objects.isNullOrEmpty()
    val annotationsVisible by rememberUpdatedState(annotations != null)
    val starOverlay = remember { PhotoStarOverlay() }
    val dimensions = decoder?.orientedSize ?: IntSize(1, 1)
    val viewport = PhotoViewport(dimensions, viewportSize, state.zoom, state.focus)

    LaunchedEffect(source) {
        var opened: PhotoRegionSource? = null
        try {
            val initial = withContext(Dispatchers.IO) {
                PhotoRegionSource.open(context, source).also { opened = it }.let { it to it.overview() }
            }
            decoder = initial.first
            overview = initial.second
            awaitCancellation()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: OutOfMemoryError) { error = "Недостаточно памяти для просмотра изображения" }
        catch (failure: Exception) { error = "Не удалось открыть изображение. Файл недоступен или повреждён." }
        finally { withContext(NonCancellable + Dispatchers.IO) { opened?.close() } }
    }
    val request = if (decoder != null && viewportSize.width > 0 && viewportSize.height > 0)
        decoder?.request(viewport) else null
    LaunchedEffect(decoder, request) {
        val current = decoder ?: return@LaunchedEffect
        val region = request ?: return@LaunchedEffect
        delay(60) // Coalesce pointer events; keep the overview visible while decoding.
        try {
            tile = withContext(Dispatchers.IO) { current.decode(region) }
            error = null
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: OutOfMemoryError) { error = "Недостаточно памяти для детализации" }
        catch (failure: Exception) { error = "Не удалось прочитать этот участок изображения" }
    }
    LaunchedEffect(decoder, annotateStars, showStars, activePage) {
        val current = decoder ?: return@LaunchedEffect
        if (!activePage || !annotateStars || !showStars || starStatus != null) return@LaunchedEffect
        starStatus = try {
            val recognized = recognizePhotoStars(context.assets, current)
            if (recognized == null) PhotoStarStatus.Unconfirmed else {
                withContext(Dispatchers.IO) {
                    runCatching {
                        val targets = recognized.namedStars + recognized.objects.map { it.target }
                        PhotoFigureJournal.record(context, source, recognized.figures.map { it.name }.toSet(), targets)
                    }
                }
                PhotoStarStatus.Identified(recognized)
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: OutOfMemoryError) { PhotoStarStatus.Unavailable }
        catch (_: Exception) { PhotoStarStatus.Unavailable }
    }
    val currentViewport by rememberUpdatedState(viewport)
    val gain = 2.0.pow(state.exposure.toDouble()).toFloat()
    val paint = remember(gain) { Paint().apply {
        colorFilter = if (gain == 1f) null else ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
            gain, 0f, 0f, 0f, 0f, 0f, gain, 0f, 0f, 0f,
            0f, 0f, gain, 0f, 0f, 0f, 0f, 0f, 1f, 0f)))
    } }
    Column(modifier) {
        Box(Modifier.fillMaxWidth().weight(1f).background(Color.Black).clipToBounds()
            .onSizeChanged { newSize ->
                // Expanding the display-light controls must not change a chosen 1:1 view.
                if (showControls && decoder != null && viewportSize.width > 0 &&
                    viewportSize.height > 0 && state.zoom > 1f) {
                    val nextFit = PhotoViewport(dimensions, newSize).fitScale
                    state.zoom = maxOf(1f, viewport.scale / nextFit)
                }
                viewportSize = newSize
            }
            .testTag("photo-viewport")
            .semantics {
                val figures = annotations?.figures.orEmpty().map { it.name }
                val stars = if (showStarNames) annotations?.labels.orEmpty().filterNot { it.name.startsWith("HIP ") }
                    .take(20).map { it.name } else emptyList()
                val objects = if (showObjects) annotations?.objects.orEmpty().map { it.target.label } else emptyList()
                contentDescription = (listOf("Фотография ${source.displayName}") + figures + stars + objects).joinToString(". ")
                selectedFigure?.takeIf { it in figures }?.let { stateDescription = "Выделено: $it" }
                customActions = figures.map { name ->
                    CustomAccessibilityAction(if (selectedFigure == name) "Снять выделение: $name" else "Выделить: $name") {
                        selectedFigure = name.takeUnless { it == selectedFigure }
                        true
                    }
                }
            }
            .then(if (gesturesEnabled) Modifier.pointerInput(state, source) {
                detectTapGestures(onTap = { point ->
                    if (annotationsVisible) {
                        selectedFigure = starOverlay.figureAt(point.x, point.y).takeUnless { it == selectedFigure }
                    }
                }, onDoubleTap = { point ->
                    val current = currentViewport
                    if (state.zoom > 1.01f) state.reset()
                    else state.apply(current.transform(point, Offset.Zero,
                        maxOf(3f, 1f / current.fitScale)))
                })
            }
            .pointerInput(state, source, inPager) {
                if (inPager) detectGalleryTransforms({ currentViewport }, state::apply)
                else detectTransformGestures { centroid, pan, zoom, _ ->
                    state.apply(currentViewport.transform(centroid, pan, zoom))
                }
            } else Modifier), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                val current = decoder ?: return@Canvas
                val canvas = drawContext.canvas.nativeCanvas
                canvas.save()
                canvas.translate(viewport.translation.x, viewport.translation.y)
                canvas.scale(viewport.scale, viewport.scale)
                canvas.concat(current.orientationMatrix)
                for (part in listOfNotNull(overview, tile)) {
                    // At 1:1 and beyond retain the actual pixels; downscaling uses filtering.
                    paint.isFilterBitmap = viewport.scale * part.sample < 1f
                    canvas.drawBitmap(part.bitmap, null, RectF(part.region), paint)
                }
                canvas.restore()
                annotations?.let {
                    starOverlay.draw(canvas, it, current, viewport, size.width, size.height, 1.dp.toPx(), 12.sp.toPx(),
                        selectedFigure = selectedFigure, includeStars = showStarNames, includeLines = showFigureLines,
                        includeObjects = showObjects)
                }
            }
            if (overview == null && error == null) CircularProgressIndicator()
            error?.let { Text(it, color = MaterialTheme.colorScheme.error,
                modifier = Modifier.align(Alignment.Center).background(Color.Black).padding(12.dp)) }
            if (decoder != null) Text(
                "${dimensions.width}×${dimensions.height} · ${String.format(Locale.US, "%.0f", viewport.scale * 100)}%",
                color = Color.White, style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.align(Alignment.BottomStart).background(Color.Black.copy(alpha = 0.7f)).padding(6.dp)
                    .testTag("photo-resolution").semantics {
                        stateDescription = if (tile != null && request != null &&
                            tile?.sample == request.sample &&
                            tile?.region == android.graphics.Rect(request.left, request.top, request.right, request.bottom))
                            "Детали загружены" else "Загрузка деталей"
                    })
            if (tile != null && request != null && tile!!.sample > request.sample) Text(
                "Детализация снижена: недостаточно памяти", color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier.align(Alignment.TopCenter).background(Color.Black).padding(6.dp))
        }
        if (showControls) {
            PhotoViewControls(state, onNativeSize = if (decoder == null) null else ({
                state.zoom = maxOf(1f, 1f / viewport.fitScale)
            }), starControl = if (annotateStars) ({
                FilterChip(selected = showStars, enabled = decoder != null, onClick = {
                    showStars = !showStars
                    if (!showStars) selectedFigure = null
                },
                    modifier = Modifier.testTag("photo-stars"), label = { Text("Звёзды") })
            }) else null)
            if (annotateStars && showStars) Text(when (val status = starStatus) {
                null -> "Ищем звёзды…"
                PhotoStarStatus.Unconfirmed -> "Не удалось подтвердить звёзды на снимке"
                PhotoStarStatus.Unavailable -> "Не удалось проанализировать фото"
                is PhotoStarStatus.Identified -> "Распознано звёзд: ${status.solution.matchedStars}"
            }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp).testTag("photo-stars-status")
                .semantics { liveRegion = LiveRegionMode.Polite })
            if (annotateStars) key(source) {
                var layersOpen by rememberSaveable { mutableStateOf(false) }
                val hasNames = !annotations?.labels.isNullOrEmpty()
                FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (hasNames || hasFigures || hasObjects) {
                        OutlinedButton(onClick = { layersOpen = true }) { Text("Слои") }
                    }
                    PhotoAnnotationActions(source, annotations?.takeIf { hasNames || hasFigures || (showObjects && hasObjects) },
                        showStarNames, showFigureLines, showObjects)
                }
                if (layersOpen) AlertDialog(onDismissRequest = { layersOpen = false },
                    title = { Text("Слои на фото") }, text = {
                        Column {
                            PhotoLayerSwitch("Имена звёзд", "photo-star-names", hasNames, showStarNames) { showStarNames = it }
                            PhotoLayerSwitch("Линии созвездий", "photo-figure-lines", hasFigures, showFigureLines) { showFigureLines = it }
                            PhotoLayerSwitch("Объекты дальнего космоса", "photo-sky-objects", hasObjects, showObjects) { showObjects = it }
                        }
                    }, confirmButton = { TextButton(onClick = { layersOpen = false }) { Text("Готово") } })
            }
        }
    }
}

@Composable
private fun PhotoLayerSwitch(label: String, tag: String, available: Boolean, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag(tag)
        .toggleable(value = available && checked, enabled = available, role = Role.Switch, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (!available) Text("Нет на этом кадре", style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = available && checked, enabled = available, onCheckedChange = null)
    }
}
