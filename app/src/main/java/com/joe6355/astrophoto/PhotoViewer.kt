package com.joe6355.astrophoto

import android.content.res.AssetManager
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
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
import java.io.IOException
import java.util.Locale
import kotlin.math.pow
import com.joe6355.astrophoto.ui.AstroSecondaryButton
import com.joe6355.astrophoto.ui.AstroTextButton

internal class PhotoViewState(exposureState: MutableFloatState = mutableFloatStateOf(0f)) {
    var zoom by mutableFloatStateOf(1f)
    var focus by mutableStateOf(Offset(0.5f, 0.5f))
    var exposure by exposureState
    fun reset() { zoom = 1f; focus = Offset(0.5f, 0.5f) }
    fun apply(viewport: PhotoViewport) { zoom = viewport.zoom; focus = viewport.boundedFocus }
}

internal class PhotoLayers(val enabled: MutableState<Boolean>, val names: MutableState<Boolean>,
                          val lines: MutableState<Boolean>, val objects: MutableState<Boolean>,
                          assets: AssetManager) {
    val recognizer = PhotoStarRecognizer(assets)

    // One small side table per gallery. The viewer warms it on IO only for recognised photos.
    val starDetails by lazy {
        try { assets.open(STAR_DETAILS_ASSET).use { it.readBytes() } }
        catch (_: IOException) { null }
        catch (_: OutOfMemoryError) { null }
    }
}

@Composable
internal fun rememberPhotoLayers(owner: Any, target: PlannerTarget?, startEnabled: Boolean = target != null && target.body == null): PhotoLayers {
    val enabled = rememberSaveable(owner, target) { mutableStateOf(startEnabled) }
    val names = rememberSaveable(owner, target) { mutableStateOf(true) }
    val lines = rememberSaveable(owner, target) { mutableStateOf(true) }
    val objects = rememberSaveable(owner, target) { mutableStateOf(target?.isDeepSky == true) }
    val assets = LocalContext.current.assets
    return remember(enabled, names, lines, objects, assets) {
        PhotoLayers(enabled, names, lines, objects, assets)
    }
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun PhotoViewControls(state: PhotoViewState, modifier: Modifier = Modifier,
    onNativeSize: (() -> Unit)? = null, compact: Boolean = false,
    starControl: (@Composable () -> Unit)? = null) {
    Column(modifier) {
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            maxItemsInEachRow = if (starControl != null && LocalDensity.current.fontScale > 1.15f) 2 else 4
        ) {
            AstroTextButton(onClick = state::reset, modifier = Modifier.align(Alignment.CenterVertically)) { Text("Вписать") }
            if (onNativeSize != null) AstroTextButton(onClick = onNativeSize,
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
    data class Identified(val solution: PhotoStarSolution, val starDetails: ByteArray?) : PhotoStarStatus
    data object Unconfirmed : PhotoStarStatus
    data object Unavailable : PhotoStarStatus
}

/** Decodes the visible area again as zoom changes, rather than enlarging a thumbnail. */
@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun PhotoViewer(source: ImageSourceReference, modifier: Modifier = Modifier,
    state: PhotoViewState = remember(source) { PhotoViewState() }, showControls: Boolean = true,
    gesturesEnabled: Boolean = true, annotateStars: Boolean = false, initialTarget: PlannerTarget? = null,
    layers: PhotoLayers = rememberPhotoLayers(source, initialTarget), inPager: Boolean = false, activePage: Boolean = true,
    onRelatedGallery: ((RelatedGallery) -> Unit)? = null) {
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
    val annotationsVisible by rememberUpdatedState(annotations != null && activePage)
    val starOverlay = remember(source) { PhotoStarOverlay() }
    var selectedMarker by remember(source, activePage, showStars) { mutableStateOf<PhotoMarker?>(null) }
    val openMarker by rememberUpdatedState<(PhotoMarker) -> Unit>({ selectedMarker = it })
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
        val preview = overview
        if (preview != null && preview.sample == region.sample &&
            preview.region.left == region.left && preview.region.top == region.top &&
            preview.region.right == region.right && preview.region.bottom == region.bottom) {
            tile = preview
            error = null
            return@LaunchedEffect
        }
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
            val recognized = layers.recognizer.recognize(current, overview?.bitmap)
            if (recognized == null) PhotoStarStatus.Unconfirmed else {
                withContext(Dispatchers.IO) {
                    runCatching { PhotoFigureJournal.recordRecognition(context, source, recognized) }
                    val details = if (recognized.labels.isEmpty()) null else layers.starDetails
                    PhotoStarStatus.Identified(recognized, details)
                }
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
                val markers = buildList<PhotoMarker> {
                    if (activePage && showObjects) addAll(annotations?.objects.orEmpty())
                    if (activePage && showStarNames && annotations != null) {
                        val numbers = annotations.showCatalogueNumbers(viewport.zoom)
                        addAll(annotations.labels.take(16).filter { numbers || !it.name.startsWith("HIP ") })
                    }
                }
                customActions = (figures.map { name ->
                    CustomAccessibilityAction(if (selectedFigure == name) "Снять выделение: $name" else "Выделить: $name") {
                        selectedFigure = name.takeUnless { it == selectedFigure }
                        true
                    }
                } + markers.map { marker ->
                    CustomAccessibilityAction("Об объекте: ${marker.title}") { openMarker(marker); true }
                }).take(30)
            }
            .then(if (gesturesEnabled) Modifier.pointerInput(state, source) {
                detectTapGestures(onTap = { point ->
                    if (annotationsVisible) {
                        val marker = starOverlay.markerAt(point.x, point.y)
                        if (marker != null) openMarker(marker)
                        else selectedFigure = starOverlay.figureAt(point.x, point.y).takeUnless { it == selectedFigure }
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
                fun drawPart(part: PhotoTile) {
                    // At 1:1 and beyond retain the actual pixels; downscaling uses filtering.
                    paint.isFilterBitmap = viewport.scale * part.sample < 1f
                    canvas.drawBitmap(part.bitmap, null, RectF(part.region), paint)
                }
                overview?.let { drawPart(it) }
                tile?.takeUnless { it === overview }?.let { drawPart(it) }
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
            // Keep the photo visible even when labels wrap or the exposure slider is open.
            Column(Modifier.fillMaxWidth().layout { measurable, constraints ->
                val max = if (constraints.hasBoundedHeight) {
                    maxOf(constraints.minHeight, constraints.maxHeight * 3 / 5)
                } else constraints.maxHeight
                val controls = measurable.measure(constraints.copy(maxHeight = max))
                layout(controls.width, controls.height) { controls.placeRelative(0, 0) }
            }.verticalScroll(rememberScrollState()).testTag("photo-controls")) {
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
                    is PhotoStarStatus.Identified -> "Распознано звёзд: ${status.solution.matchedStars}" +
                        if (showStarNames && status.solution.labels.isNotEmpty() || showObjects && hasObjects)
                            " · Нажмите на метку" else ""
                }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp).testTag("photo-stars-status")
                    .semantics { liveRegion = LiveRegionMode.Polite })
                if (annotateStars) key(source) {
                    var layersOpen by rememberSaveable { mutableStateOf(false) }
                    val hasNames = !annotations?.labels.isNullOrEmpty()
                    // Reserve the action row while solving so the first tap stays over the same star.
                    val recognizing = showStars && starStatus == null && error == null
                    FlowRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (recognizing || hasNames || hasFigures || hasObjects) {
                            AstroSecondaryButton("Слои", { layersOpen = true }, enabled = !recognizing)
                        }
                        PhotoAnnotationActions(source, annotations?.takeIf { hasNames || hasFigures || (showObjects && hasObjects) },
                            showStarNames, showFigureLines, showObjects, recognizing)
                    }
                    if (layersOpen) AlertDialog(onDismissRequest = { layersOpen = false },
                        title = { Text("Слои на фото") }, text = {
                            Column {
                                PhotoLayerSwitch("Имена звёзд", "photo-star-names", hasNames, showStarNames) { showStarNames = it }
                                PhotoLayerSwitch("Линии созвездий", "photo-figure-lines", hasFigures, showFigureLines) { showFigureLines = it }
                                PhotoLayerSwitch("Объекты дальнего космоса", "photo-sky-objects", hasObjects, showObjects) { showObjects = it }
                            }
                        }, confirmButton = { AstroTextButton(onClick = { layersOpen = false }) { Text("Готово") } })
                }
            }
        }
    }
    selectedMarker?.let { marker ->
        PhotoObjectSheet(marker, source, (starStatus as? PhotoStarStatus.Identified)?.starDetails,
            onRelatedGallery) { selectedMarker = null }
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
