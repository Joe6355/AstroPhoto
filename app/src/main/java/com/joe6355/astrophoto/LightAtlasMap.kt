package com.joe6355.astrophoto

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.joe6355.astrophoto.ui.theme.AstroColors
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.conflate
import kotlin.math.*

@Stable
internal class AtlasCamera(initial: AtlasView) {
    var view by mutableStateOf(initial)
        private set
    var settled by mutableStateOf(initial)
        private set
    var moving by mutableStateOf(false)
        private set

    fun move(next: AtlasView, dragging: Boolean = false) {
        view = next
        moving = dragging
        if (!dragging) settled = next
    }

    fun finishGesture() {
        if (moving) move(view)
    }
}

// A drag follows the point under the first finger. Summing only post-slop deltas
// drops a different distance at each sampling rate, especially at the last up.
private suspend fun PointerInputScope.trackAtlas(camera: AtlasCamera, move: (AtlasView) -> Unit) {
    awaitEachGesture {
        val first = awaitFirstDown(requireUnconsumed = false)
        val start = camera.view
        val width = size.width.toDouble()
        val halfHeight = size.height * .5
        var multiple = false
        try {
            do {
                val event = awaitPointerEvent()
                if (event.changes.any { it.isConsumed }) break
                val single = event.changes.singleOrNull()
                if (!multiple && single != null) {
                    val delta = single.position - first.position
                    if (camera.moving || delta.getDistance() > viewConfiguration.touchSlop) {
                        val next = start.transform(first.position.x / width - .5, (first.position.y - halfHeight) / width,
                            delta.x / width, delta.y / width, 1.0)
                        if (camera.view != next) move(next)
                        single.consume()
                    }
                } else {
                    // After a pinch the original finger may be gone. Follow the remaining pointers.
                    multiple = true
                    val pan = event.calculatePan()
                    val zoom = event.calculateZoom()
                    if (pan != Offset.Zero || zoom != 1f) {
                        val centre = event.calculateCentroid(useCurrent = false)
                        move(camera.view.transform(centre.x / width - .5, (centre.y - halfHeight) / width,
                            pan.x / width, pan.y / width, zoom.toDouble()))
                    }
                    event.changes.forEach { it.consume() }
                }
            } while (event.changes.any { it.pressed })
        } finally {
            camera.finishGesture()
        }
    }
}

internal class AtlasFrame(val grid: AtlasGrid, val image: ImageBitmap, val widthKm: Double, val roads: Boolean)

// Bake all geographic references into a single opaque texture off the UI thread.
// The source VIIRS grid remains unchanged and is the only input to point selection.
private fun AtlasGrid.withLandmarks(
    base: Bitmap, lines: AtlasLandmarks, aspect: Double, widthKm: Double, night: Boolean, check: () -> Unit
): Bitmap {
    val width = sqrt(1_200_000 / aspect).toInt().coerceIn(600, 1500)
    val height = (width * aspect).roundToInt()
    val roads = android.graphics.Path()
    val rivers = android.graphics.Path()
    val minor = android.graphics.Path()
    lines.visit(this, widthKm >= 300, check) { kind, x0, y0, x1, y1 ->
        val path = when (kind) {
            AtlasLandmarks.Kind.RIVER -> rivers
            AtlasLandmarks.Kind.HIGHWAY -> roads
            AtlasLandmarks.Kind.ROAD -> minor
        }
        path.moveTo(x0 * width, y0 * height)
        path.lineTo(x1 * width, y1 * height)
    }
    if (roads.isEmpty && rivers.isEmpty && minor.isEmpty) return base
    check()
    val result = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    result.setHasAlpha(false)
    val canvas = android.graphics.Canvas(result)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    canvas.drawBitmap(base, null, android.graphics.Rect(0, 0, width, height), paint)
    paint.style = Paint.Style.STROKE
    paint.strokeCap = Paint.Cap.ROUND
    fun trace(path: android.graphics.Path, weight: Float, color: Long, red: Long) {
        paint.color = (if (night) red else color).toInt()
        paint.strokeWidth = weight * width / 840f
        canvas.drawPath(path, paint)
    }
    trace(rivers, 3.2f, 0x7D06223C, 0xB0080000)
    trace(rivers, 1.8f, 0xC177E7FB, 0xDB863B39)
    trace(minor, 1.2f, 0x60FDF6D7, 0x62F08170)
    trace(roads, 3.1f, 0x620B202B, 0x940D0000)
    trace(roads, 1.65f, 0xBCFFF5D9, 0xC1F19D86)
    return result
}

@Composable
internal fun rememberAtlasFrame(
    atlas: LightAtlas?, camera: AtlasCamera, aspect: Double, palette: IntArray,
    roads: Boolean, night: Boolean, onError: () -> Unit
): State<AtlasFrame?> {
    val frame = remember(atlas, palette) { mutableStateOf<AtlasFrame?>(null) }
    LaunchedEffect(atlas, aspect, palette, roads) {
        if (atlas == null || aspect <= 0.0) return@LaunchedEffect
        try {
            // Complete each small raster, then catch up with the latest pan. The draw phase
            // can keep transforming the previous one without waiting for IO or city names.
            snapshotFlow {
                val cached = frame.value
                camera.view.takeUnless {
                    cached != null && cached.roads == roads && cached.grid.covers(it, aspect) &&
                        (!roads || cached.widthKm < it.widthKm * 1.7)
                }
            }.conflate().collect { view ->
                if (view == null) return@collect
                frame.value = withContext(Dispatchers.Default) {
                    val grid = atlas.grid(view, aspect) { ensureActive() }
                    val pixels = grid.colors(palette) { ensureActive() }
                    val base = Bitmap.createBitmap(pixels, grid.bitmapWidth, grid.bitmapHeight, Bitmap.Config.ARGB_8888)
                    base.setHasAlpha(false)
                    val bitmap = if (roads && atlas.landmarks != null) {
                        grid.withLandmarks(base, atlas.landmarks, aspect, view.widthKm, night) { ensureActive() }
                    } else base
                    bitmap.prepareToDraw()
                    AtlasFrame(grid, bitmap.asImageBitmap(), view.widthKm, roads)
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { onError() }
    }
    return frame
}

private class CityLabel(val place: PlannerPlace, val image: ImageBitmap)

// Rasterise outlined names once for the padded area. A pan then draws small sprites
// instead of measuring and stroking glyph paths on every frame.
private fun AtlasGrid.cityLabels(cities: List<PlannerCity>, text: Paint, halo: Paint, check: () -> Unit): List<CityLabel> {
    val used = BooleanArray(14 * 22)
    val pad = ceil(halo.strokeWidth).toInt()
    val baseline = pad - text.ascent()
    val h = ceil(baseline + text.descent()).toInt() + pad
    var bytes = 0
    return buildList {
        for (city in cities) {
            val p = city.place
            val y = (north - p.latitude) / latitudeSpan
            if (y < 0 || y >= 1) continue
            val x = (p.longitude - west).mod(360.0) / longitudeSpan
            if (x >= 1) continue
            val cell = (y * 22).toInt() * 14 + (x * 14).toInt()
            if (used[cell]) continue
            check()
            val w = ceil(text.measureText(p.name)).toInt() + pad * 2
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            canvas.drawText(p.name, pad.toFloat(), baseline, halo)
            canvas.drawText(p.name, pad.toFloat(), baseline, text)
            bitmap.prepareToDraw()
            used[cell] = true
            add(CityLabel(p, bitmap.asImageBitmap()))
            bytes += bitmap.allocationByteCount
            if (bytes >= 4 * 1024 * 1024) break
        }
    }
}

private fun DrawScope.drawRaster(frame: AtlasFrame, view: AtlasView) {
    val grid = frame.grid
    val left = center.x + size.width * view.x(grid.west).toFloat()
    val top = center.y + size.width * view.y(grid.north).toFloat()
    val sx = size.width * (grid.longitudeSpan / view.longitudeSpan).toFloat() / frame.image.width
    val sy = size.width * (grid.latitudeSpan / view.latitudeSpan).toFloat() / frame.image.height
    withTransform({ translate(left, top); scale(sx, sy, Offset.Zero) }) {
        drawImage(frame.image, dstSize = androidx.compose.ui.unit.IntSize(frame.image.width, frame.image.height),
            filterQuality = FilterQuality.Low)
    }
}

private fun DrawScope.drawCities(view: AtlasView, labels: List<CityLabel>, ink: Color) {
    val gap = 4.dp.toPx()
    val reserved = mutableListOf(
        Rect(center, 20.dp.toPx()),
        Rect(size.width - 66.dp.toPx(), 0f, size.width, 66.dp.toPx()),
        Rect(size.width - 66.dp.toPx(), size.height - 182.dp.toPx(), size.width, size.height),
        Rect(0f, size.height - 46.dp.toPx(), size.width * .42f, size.height)
    )
    for (city in labels) {
        val y = center.y + size.width * view.y(city.place.latitude).toFloat()
        if (y < 12.dp.toPx() || y > size.height - 12.dp.toPx()) continue
        val x = center.x + size.width * view.x(city.place.longitude).toFloat()
        if (x < gap || x > size.width - gap) continue
        val w = city.image.width
        val h = city.image.height
        val near = abs(x - center.x) < 20.dp.toPx() && abs(y - center.y) < 20.dp.toPx()
        val left = if (near) x - w / 2 else if (x + w + 2 * gap < size.width) x + gap else x - w - gap
        val top = if (near) center.y - 26.dp.toPx() - h else y - h / 2
        val box = Rect(left, top, left + w, top + h).inflate(gap)
        if (box.left < 0 || box.right > size.width || reserved.any { it.overlaps(box) }) continue
        if (!near) {
            drawCircle(Color.Black.copy(alpha = .8f), 3.dp.toPx(), Offset(x, y))
            drawCircle(ink, 1.65.dp.toPx(), Offset(x, y))
        }
        drawImage(city.image, Offset(left.roundToInt().toFloat(), top.roundToInt().toFloat()))
        reserved += box
        if (reserved.size >= 18) break
    }
}

@Composable
internal fun AtlasMap(
    camera: AtlasCamera, frame: AtlasFrame?, cities: List<PlannerCity>, origin: AtlasPoint,
    night: Boolean, modifier: Modifier, move: (AtlasView, Boolean) -> Unit, onRoute: (AtlasPoint) -> Unit
) {
    val onMove by rememberUpdatedState(move)
    val route by rememberUpdatedState(onRoute)
    val haptic = LocalHapticFeedback.current
    fun change(view: AtlasView) = onMove(view, false)
    val ink = if (night) AstroColors.RedNightPrimary else Color.White
    val density = LocalDensity.current
    val text = remember(ink, density) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = with(density) { 12.sp.toPx().coerceIn(11.dp.toPx(), 16.dp.toPx()) }
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            color = ink.toArgb()
        }
    }
    val halo = remember(text) {
        Paint(text).apply {
            color = Color.Black.copy(alpha = .7f).toArgb()
            strokeJoin = Paint.Join.ROUND
            style = Paint.Style.STROKE
            strokeWidth = with(density) { 2.8.dp.toPx() }
        }
    }
    val labels by produceState<List<CityLabel>>(emptyList(), cities, frame, text) {
        val grid = frame?.grid ?: return@produceState
        value = withContext(Dispatchers.Default) { grid.cityLabels(cities, Paint(text), Paint(halo)) { ensureActive() } }
    }
    val ready = frame != null
    Box(modifier.background(if (night) Color.Black else Color(0xFF0D172C))) {
        Canvas(Modifier.matchParentSize().graphicsLayer().testTag("light-map").semantics {
            val view = camera.settled
            contentDescription = "Карта ночных огней. Ширина ${view.widthKm.roundToInt()} км. Центр ${view.centre.coordinates()}."
        }.pointerInput(camera, ready, haptic) {
            if (!ready) return@pointerInput
            fun select(position: Offset): AtlasPoint {
                val view = camera.view
                val point = view.at(position.x / size.width.toDouble() - .5,
                    (position.y - size.height * .5) / size.width)
                change(view.copy(centre = point))
                return point
            }
            detectTapGestures(
                onDoubleTap = { p ->
                    change(camera.view.transform(p.x / size.width.toDouble() - .5,
                        (p.y - size.height * .5) / size.width, 0.0, 0.0, 2.0))
                },
                onTap = { select(it) },
                onLongPress = {
                    val destination = select(it)
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    route(destination)
                }
            )
        }.pointerInput(camera) {
            trackAtlas(camera) { onMove(it, true) }
        }) {
            if (frame == null) return@Canvas
            val view = camera.view
            drawRaster(frame, view)
            drawCities(view, labels, ink)
            val base = center + Offset(view.x(origin.lon).toFloat(), view.y(origin.lat).toFloat()) * size.width
            if ((base - center).getDistance() > 19.dp.toPx()) {
                drawCircle(Color.Black.copy(alpha = .45f), 9.dp.toPx(), base)
                drawCircle(ink, 6.dp.toPx(), base)
                drawCircle(if (night) Color.Black else AstroColors.PrimaryContainer, 4.dp.toPx(), base)
            }
        }
        val scaleKm by remember(camera) { derivedStateOf { camera.view.widthKm } }
        Canvas(Modifier.matchParentSize().graphicsLayer()) {
            drawFinderCrosshair(ink)
            val km = when {
                scaleKm >= 320 -> 100
                scaleKm >= 150 -> 50
                scaleKm >= 65 -> 20
                else -> 10
            }
            val anchor = Offset(16.dp.toPx(), size.height - 14.dp.toPx())
            val end = anchor + Offset(size.width * km / scaleKm.toFloat(), 0f)
            drawLine(Color.Black, anchor, end, 3.5.dp.toPx(), StrokeCap.Round)
            drawLine(ink, anchor, end, 1.8.dp.toPx(), StrokeCap.Round)
            val canvas = drawContext.canvas.nativeCanvas
            val label = "$km км"
            canvas.drawText(label, anchor.x, anchor.y - 6.dp.toPx(), halo)
            canvas.drawText(label, anchor.x, anchor.y - 6.dp.toPx(), text)
        }
        if (frame == null) {
            CircularProgressIndicator(Modifier.align(Alignment.Center))
        }
        val panel = if (night) AstroColors.RedNightSurface else Color(0xEA0C1C29)
        Surface(Modifier.align(Alignment.TopEnd).padding(10.dp).size(38.dp), color = panel, shape = CircleShape) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Text("С", style = MaterialTheme.typography.labelSmall, color = ink)
                Canvas(Modifier.size(14.dp)) {
                    drawLine(ink, Offset(0f, size.height), Offset(center.x, 0f), 2.dp.toPx())
                    drawLine(ink, Offset(size.width, size.height), Offset(center.x, 0f), 2.dp.toPx())
                }
            }
        }
        val canZoomIn by remember(camera) { derivedStateOf { camera.view.widthKm > 40.0 } }
        val canZoomOut by remember(camera) { derivedStateOf { camera.view.widthKm < 640.0 } }
        Column(Modifier.align(Alignment.BottomEnd).padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(shape = MaterialTheme.shapes.medium, color = panel, contentColor = ink) {
                Column {
                    IconButton(onClick = { change(camera.view.transform(.0, .0, .0, .0, 2.0)) },
                        enabled = canZoomIn, modifier = Modifier.semantics { contentDescription = "Приблизить" }) {
                        Text("+", style = MaterialTheme.typography.headlineSmall)
                    }
                    HorizontalDivider(Modifier.width(48.dp).padding(horizontal = 10.dp), color = ink.copy(alpha = .22f))
                    IconButton(onClick = { change(camera.view.transform(.0, .0, .0, .0, .5)) },
                        enabled = canZoomOut, modifier = Modifier.semantics { contentDescription = "Отдалить" }) {
                        Text("−", style = MaterialTheme.typography.headlineSmall)
                    }
                }
            }
            Surface(shape = CircleShape, color = panel) {
                IconButton(onClick = { change(AtlasView(origin, 160.0)) },
                    modifier = Modifier.semantics { contentDescription = "К исходной точке" }) {
                    Canvas(Modifier.size(22.dp)) {
                        drawCircle(ink, size.width * .34f, style = Stroke(1.7.dp.toPx()))
                        drawCircle(ink, size.width * .13f)
                        for (axis in listOf(Offset(1f, 0f), Offset(0f, 1f))) {
                            for (side in listOf(-1f, 1f)) {
                                val arm = axis * (side * center.x)
                                drawLine(ink, center + arm * .7f, center + arm, 1.7.dp.toPx(), StrokeCap.Round)
                            }
                        }
                    }
                }
            }
        }
    }
}
