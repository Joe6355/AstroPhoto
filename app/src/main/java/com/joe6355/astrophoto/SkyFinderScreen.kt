package com.joe6355.astrophoto

import android.hardware.GeomagneticField
import android.hardware.SensorManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import com.joe6355.astrophoto.ui.AstroPrimaryButton
import com.joe6355.astrophoto.ui.AstroTopBar
import java.time.Instant
import java.time.format.DateTimeFormatter
import kotlin.math.*
import kotlinx.coroutines.delay

private val finderClock = DateTimeFormatter.ofPattern("HH:mm")

@Composable
internal fun SkyFinderScreen(place: PlannerPlace, target: PlannerTarget, onBack: () -> Unit, onCamera: (() -> Unit)?) {
    val context = LocalContext.current
    val lifecycle = remember(context) { context.findComponentActivity()?.lifecycle }
    val now by produceState(Instant.now(), lifecycle) {
        lifecycle?.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) { value = Instant.now(); delay(5_000) }
        }
    }
    val position = remember(place, target, now) { targetPosition(target, place, now) }
    val daylight = remember(place, now) { sunAboveHorizon(place, now) }
    val declination = remember(place, now.atZone(place.zone).toLocalDate()) {
        GeomagneticField(place.latitude.toFloat(), place.longitude.toFloat(), 0f, now.toEpochMilli()).declination.toDouble()
    }
    val above = position.altitude >= 0
    var attitude by remember(above) { mutableStateOf<FinderAttitude>(FinderAttitude.Waiting) }
    DisposableEffect(context, lifecycle, above) {
        val manager = context.getSystemService(SensorManager::class.java)
        var stop: (() -> Unit)? = null
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> if (above && manager != null) {
                    stop = listenToFinder(manager) { attitude = it }
                }
                Lifecycle.Event.ON_PAUSE -> { stop?.invoke(); stop = null; attitude = FinderAttitude.Waiting }
                else -> Unit
            }
        }
        if (manager == null || lifecycle == null) attitude = FinderAttitude.Unavailable
        else lifecycle.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer); stop?.invoke() }
    }
    LaunchedEffect(above, attitude === FinderAttitude.Waiting) {
        if (above && attitude === FinderAttitude.Waiting) {
            delay(5_000); if (attitude === FinderAttitude.Waiting) attitude = FinderAttitude.Unavailable
        }
    }
    val reading = attitude as? FinderAttitude.Reading
    val display = LocalView.current.display?.rotation ?: 0
    val projected = reading?.let { projectFinderTarget(position.azimuth, position.altitude, declination, it.rotation, display) }
    val status = when {
        !above -> "Цель сейчас под горизонтом"
        attitude === FinderAttitude.Unavailable -> "Компас недоступен"
        reading == null || projected == null -> "Ждём показаний компаса…"
        !reading.reliable -> "Откалибруйте компас"
        else -> projected.instruction()
    }
    val help = when {
        !above -> "В плане можно выбрать другую цель или посмотреть, когда эта поднимется."
        reading != null && !reading.reliable -> "Вдали от металла плавно опишите телефоном восьмёрку."
        projected?.centered == true -> "Удерживайте телефон в этом положении."
        projected != null -> "Направьте заднюю сторону телефона к небу и совместите метку с центром."
        else -> skyDirectionWords(position.azimuth, position.altitude) + "."
    }
    val info: @Composable () -> Unit = {
        Text(target.label, style = MaterialTheme.typography.headlineSmall)
        Text("${place.name} · сейчас ${now.atZone(place.zone).format(finderClock)}", style = MaterialTheme.typography.bodyMedium)
    }
    val instructions: @Composable () -> Unit = {
        Text(status, Modifier.testTag("finder-direction"), style = MaterialTheme.typography.titleLarge)
        Text(help, style = MaterialTheme.typography.bodyMedium)
        if (reading != null && !reading.reliable && above)
            Text(skyDirectionWords(position.azimuth, position.altitude), style = MaterialTheme.typography.bodySmall)
        if (above && daylight) Text("Сейчас светло. Визуально найти цель проще после наступления темноты.",
            style = MaterialTheme.typography.bodySmall)
        if (onCamera != null && above) AstroPrimaryButton("Открыть камеру", onCamera, Modifier.fillMaxWidth().testTag("finder-open-camera"))
    }
    val dial: @Composable (Modifier) -> Unit = { modifier -> FinderDial(modifier, if (above) projected else null, reading?.reliable == true) }
    val showDial = above && attitude !== FinderAttitude.Unavailable
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            AstroTopBar("Наведение", onBack = onBack)
            BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 8.dp)) {
                if (showDial && maxWidth > maxHeight) {
                    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        dial(Modifier.weight(1f).fillMaxHeight())
                        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            info(); instructions()
                        }
                    }
                } else {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        info()
                        if (showDial) dial(Modifier.fillMaxWidth().heightIn(max = 350.dp).aspectRatio(1f))
                        instructions()
                    }
                }
            }
        }
    }
}

@Composable
private fun FinderDial(modifier: Modifier, target: FinderProjection?, reliable: Boolean) {
    val palette = MaterialTheme.colorScheme
    Canvas(modifier.testTag("finder-dial")) {
        val radius = size.minDimension * 0.43f
        if (radius <= 0f) return@Canvas
        val accent = if (reliable) palette.primary else palette.onSurfaceVariant
        drawCircle(Brush.radialGradient(listOf(palette.surfaceVariant, palette.surface), center, radius), radius, center)
        drawCircle(palette.outlineVariant, radius, center, style = Stroke(1.5.dp.toPx()))
        drawCircle(palette.outlineVariant.copy(alpha = .55f), radius * .55f, center, style = Stroke(1.dp.toPx()))
        for (i in 0 until 24) {
            val angle = i * PI / 12
            val unit = Offset(cos(angle).toFloat(), sin(angle).toFloat())
            val length = if (i % 6 == 0) 10.dp.toPx() else 4.dp.toPx()
            drawLine(palette.outline, center + unit * (radius - length), center + unit * radius, 1.dp.toPx())
        }
        val gap = 5.dp.toPx()
        val arm = 14.dp.toPx()
        for (axis in listOf(Offset(1f,0f), Offset(-1f,0f), Offset(0f,1f), Offset(0f,-1f)))
            drawLine(palette.onSurface, center + axis * gap, center + axis * arm, 1.5.dp.toPx(), StrokeCap.Round)
        if (target != null) {
            val norm = hypot(target.right, target.up)
            val unit = if (norm < 1e-6) Offset(1f,0f) else Offset((target.right / norm).toFloat(), (-target.up / norm).toFloat())
            val marker = center + unit * (radius * .84f * min(1.0, target.distance / 35).toFloat())
            if (target.distance > 35) {
                val side = Offset(-unit.y, unit.x) * 8.dp.toPx()
                val base = marker - unit * 15.dp.toPx()
                drawPath(Path().apply {
                    moveTo(marker.x, marker.y); lineTo(base.x + side.x, base.y + side.y)
                    lineTo(base.x - side.x, base.y - side.y); close()
                }, accent)
            } else drawCircle(accent, 6.dp.toPx(), marker)
            if (target.centered && reliable) drawCircle(accent, 20.dp.toPx(), center, style = Stroke(2.dp.toPx()))
        }
    }
}
