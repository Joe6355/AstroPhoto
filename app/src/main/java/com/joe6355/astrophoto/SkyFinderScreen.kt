package com.joe6355.astrophoto

import android.hardware.SensorManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.joe6355.astrophoto.ui.*
import io.github.cosinekitty.astronomy.Topocentric
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.*
import kotlinx.coroutines.delay

private val finderClock = DateTimeFormatter.ofPattern("HH:mm")

@Composable
internal fun finderResumed(): Boolean {
    val context = LocalContext.current
    val lifecycle = remember(context) { context.findComponentActivity()?.lifecycle }
    var resumed by remember(lifecycle) { mutableStateOf(lifecycle?.currentState == Lifecycle.State.RESUMED) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ -> resumed = lifecycle?.currentState == Lifecycle.State.RESUMED }
        lifecycle?.addObserver(observer)
        onDispose { lifecycle?.removeObserver(observer) }
    }
    return resumed
}

private data class FinderAim(val position: Topocentric, val attitude: FinderAttitude, val projection: FinderProjection?,
                             val displayTurns: Int, val declination: Double) {
    val above get() = position.altitude >= 0
    val needsCalibration get() = projection == null && (attitude as? FinderAttitude.Reading)?.reliable == false
    val status get() = when {
        !above -> "Цель сейчас под горизонтом"
        attitude === FinderAttitude.Unavailable -> "Компас недоступен"
        needsCalibration -> "Откалибруйте компас"
        else -> projection?.instruction() ?: "Ждём компас…"
    }
}

@Composable
internal fun skyDeclination(place: PlannerPlace, now: Instant): Double = remember(place, now.atZone(place.zone).toLocalDate()) {
    finderDeclination(place, now)
}

@Composable
internal fun rememberFinderAttitude(active: Boolean, onReading: ((FinderAttitude.Reading) -> Unit)? = null): FinderAttitude {
    val context = LocalContext.current
    val currentOnReading by rememberUpdatedState(onReading)
    var attitude by remember(active) { mutableStateOf<FinderAttitude>(FinderAttitude.Waiting) }
    DisposableEffect(context, active) {
        val manager = context.getSystemService(SensorManager::class.java)
        val stop = if (active && manager != null) listenToFinder(manager) {
            attitude = it
            if (it is FinderAttitude.Reading) currentOnReading?.invoke(it)
        } else null
        if (manager == null) attitude = FinderAttitude.Unavailable
        onDispose { stop?.invoke() }
    }
    LaunchedEffect(active, attitude === FinderAttitude.Waiting) {
        if (active && attitude === FinderAttitude.Waiting) {
            delay(5_000)
            if (attitude === FinderAttitude.Waiting) attitude = FinderAttitude.Unavailable
        }
    }
    return attitude
}

@Composable
private fun finderAim(guide: SkyGuide, now: Instant, resumed: Boolean,
                      onReading: ((FinderAttitude.Reading) -> Unit)? = null): FinderAim {
    val (place, target, correction) = guide
    val position = remember(place, target, now) { targetPosition(target, place, now) }
    val declination = skyDeclination(place, now)
    val attitude = rememberFinderAttitude(resumed && position.altitude >= 0, onReading)
    val displayTurns = LocalView.current.display?.rotation ?: 0
    val projected = attitude.guideRotation(correction)?.let { rotation ->
        projectFinderTarget(position.azimuth, position.altitude, declination, rotation, displayTurns)
    }
    return FinderAim(position, attitude, projected, displayTurns, declination)
}

@Composable
internal fun SkyFinderDialog(guide: SkyGuide, now: Instant, cameraPermission: Boolean, requestCamera: () -> Unit,
                             onBack: () -> Unit, onCamera: () -> Unit, onCalibrationChanged: (FinderCorrection?) -> Unit): Unit = key(guide.target) {
    val context = LocalContext.current.applicationContext
    var expanded by rememberSaveable { mutableStateOf(false) }
    var photoKey by rememberSaveable { mutableStateOf<String?>(null) }
    var openGallery by remember { mutableStateOf<List<PhotoJournalMatch>?>(null) }
    val revision by PhotoFigureJournal.revision.collectAsState()
    val sessions by produceState<List<SessionSummary>?>(null, expanded) {
        if (expanded && value == null) value = try { SessionBrowserRepository(context).loadSessions() }
            catch (_: SecurityException) { emptyList() }
    }
    val photos by produceState<List<PhotoJournalMatch>?>(null, sessions, revision, expanded) {
        val available = sessions ?: return@produceState
        if (expanded) value = PhotoFigureJournal.matches(context, guide.target, available).asReversed()
    }
    val back = { if (expanded) expanded = false else onBack() }
    Dialog(onDismissRequest = back, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        SkyFinderScreen(guide, now, cameraPermission, requestCamera, back, onCamera, onCalibrationChanged,
            expanded, { expanded = it }, photos, { match ->
                openGallery = photos
                photoKey = match.key
            }, photoKey == null, onBack)
    }
    photoKey?.let { key ->
        val gallery = openGallery ?: photos
        if (gallery != null) {
            if (gallery.any { it.key == key }) {
                LaunchedEffect(gallery) { openGallery = gallery }
                SavedPhotoGallery(gallery, key, guide.target, onSelection = { photoKey = it }) {
                    photoKey = null
                    openGallery = null
                }
            } else LaunchedEffect(key) { photoKey = null; openGallery = null }
        }
    }
}

@Composable
private fun SkyFinderScreen(guide: SkyGuide, now: Instant, cameraPermission: Boolean,
                            requestCamera: () -> Unit, onBack: () -> Unit, onCamera: () -> Unit,
                            onCalibrationChanged: (FinderCorrection?) -> Unit, photosExpanded: Boolean,
                            onPhotosExpanded: (Boolean) -> Unit, photos: List<PhotoJournalMatch>?,
                            onOpenPhoto: (PhotoJournalMatch) -> Unit, visible: Boolean, onChooseTarget: () -> Unit) {
    val (place, target) = guide
    val resumed = finderResumed() && visible
    val aim = finderAim(guide, now, resumed)
    val daylight = remember(place, now) { sunAboveHorizon(place, now) }
    val above = aim.above
    val series by SeriesCaptureCoordinator.state.collectAsState()
    val busy = series?.running == true
    val canPreview = above && cameraPermission && resumed && !busy
    var attempt by remember { mutableIntStateOf(0) }
    var failed by remember(canPreview, attempt) { mutableStateOf(false) }
    var frame by remember(canPreview, attempt) { mutableStateOf<FinderFrame?>(null) }
    val streaming = frame != null
    var calibrating by remember { mutableStateOf(false) }
    var calibrationError by remember { mutableStateOf(false) }
    val moon = remember(place, now) { targetPosition(PlannerTarget.MOON, place, now) }
    val moonAbove = moon.altitude >= 0
    val canCalibrate = streaming && resumed && !failed && moonAbove && aim.attitude is FinderAttitude.Reading
    LaunchedEffect(moonAbove, canPreview) {
        if (!moonAbove || !canPreview) calibrating = false
    }
    LaunchedEffect(canPreview, streaming, attempt) {
        if (canPreview && !streaming) { delay(12_000); failed = true }
    }
    val help = when {
        !above -> "Выберите другой объект или посмотрите прогноз на семь ночей."
        aim.needsCalibration -> "Отойдите от металла и плавно опишите телефоном восьмёрку."
        aim.projection?.centered == true -> "Удерживайте телефон в этом положении."
        aim.projection != null -> "Поворачивайте телефон по стрелке. Совместите метку с перекрестием."
        else -> skyDirectionWords(aim.position.azimuth, aim.position.altitude) + "."
    }
    val viewer: @Composable (Modifier) -> Unit = { modifier ->
        Box(modifier.clipToBounds().background(Color(0xFF101C23)), contentAlignment = Alignment.Center) {
            if (canPreview && !failed) key(attempt) {
                AndroidView(factory = { base ->
                    CameraPreviewView(base, onCameraError = { failed = true }).apply {
                        setExposureAnalysisEnabled(false)
                        configureFinder(previewOnly = true) { frame = it }
                    }
                }, onRelease = CameraPreviewView::stopReportingFinderFrames, modifier = Modifier.fillMaxSize().testTag("finder-preview"))
            }
            val live = streaming && canPreview && !failed
            FinderReticle(aim.projection.takeUnless { calibrating }, if (live) frame?.optics else null, aim.displayTurns,
                Modifier.fillMaxSize().testTag("finder-reticle"))
            Text(when {
                live -> "Камера"
                busy -> "Компас · камера занята съёмкой"
                failed -> "Компас · камера недоступна"
                !cameraPermission -> "Компас · без доступа к камере"
                else -> "Открываем камеру…"
            }, Modifier.align(Alignment.TopStart).padding(12.dp)
                .background(Color.Black.copy(alpha = .72f), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 5.dp)
                .testTag("finder-feed"), color = Color.White, style = MaterialTheme.typography.labelMedium)
            if (photosExpanded) Text(aim.status, Modifier.align(Alignment.BottomCenter).padding(8.dp)
                .background(Color.Black.copy(alpha = .72f), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 3.dp),
                color = Color.White, style = MaterialTheme.typography.labelMedium)
        }
    }
    val instructions: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier.verticalScroll(rememberScrollState()).padding(horizontal = 18.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(if (calibrating) "Поправка по Луне" else aim.status, Modifier.testTag("finder-direction"),
                style = MaterialTheme.typography.titleLarge)
            Text(if (calibrating) "Наведите камеру на центр Луны и нажмите «Совпало»." else help,
                style = MaterialTheme.typography.bodyMedium)
            if (calibrating) {
                if (calibrationError) Text("Поправка больше 35°. Проверьте выбранное место и положение Луны.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                AstroPrimaryButton("Совпало", {
                    val reading = aim.attitude as? FinderAttitude.Reading ?: return@AstroPrimaryButton
                    val correction = FinderCorrection.fromMoon(reading.rotation, moon.azimuth, moon.altitude, aim.declination)
                    calibrationError = correction == null
                    if (correction != null) {
                        onCalibrationChanged(correction)
                        calibrating = false
                    }
                }, Modifier.fillMaxWidth(), enabled = canCalibrate)
                AstroTextButton("Отмена", { calibrating = false })
                return@Column
            }
            if (above && daylight && target != PlannerTarget.MOON) Text("Сейчас светло: слабые объекты могут быть не видны.",
                style = MaterialTheme.typography.bodySmall)
            if (above && !cameraPermission) AstroSecondaryButton("Включить камеру", requestCamera, Modifier.fillMaxWidth())
            if (above && failed) AstroTextButton("Повторить подключение камеры", { attempt++ })
            if (guide.correction != null) AstroTextButton("Поправка ${guide.correction.source.label} · Сбросить", { onCalibrationChanged(null) })
            else if (canCalibrate) AstroTextButton("Калибровать по Луне", { calibrating = true; calibrationError = false })
        }
    }
    val controls: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier) {
            if (calibrating || !photosExpanded) instructions(Modifier.fillMaxWidth().weight(1f, fill = false))
            if (!calibrating) {
                val trayModifier = if (photosExpanded) Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()) else Modifier
                FinderPhotoTray(photosExpanded, onPhotosExpanded, photos, target, onOpenPhoto, trayModifier)
                val action = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
                if (above) AstroPrimaryButton("К съёмке", onCamera, action, enabled = !busy)
                else AstroSecondaryButton("Выбрать другой объект", onChooseTarget, action)
            }
        }
    }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            AstroTopBar(target.label, onBack = onBack)
            Text("${place.name} · сейчас ${now.atZone(ZoneId.systemDefault()).format(finderClock)}",
                Modifier.padding(start = 18.dp, end = 18.dp, bottom = 8.dp), style = MaterialTheme.typography.bodyMedium)
            if (!above) controls(Modifier.fillMaxWidth().weight(1f, fill = false))
            else BoxWithConstraints(Modifier.fillMaxSize()) {
                val maxControlsHeight = maxHeight * .56f
                if (maxWidth > maxHeight * 1.3f) {
                    Row(Modifier.fillMaxSize()) {
                        viewer(Modifier.weight(1.45f).fillMaxHeight())
                        controls(Modifier.weight(1f).fillMaxHeight())
                    }
                } else {
                    Column(Modifier.fillMaxSize()) {
                        viewer(Modifier.fillMaxWidth().weight(1f))
                        controls(Modifier.fillMaxWidth().heightIn(max = maxControlsHeight))
                    }
                }
            }
        }
    }
}

@Composable
internal fun CaptureSkyMarker(guide: SkyGuide, frame: State<FinderFrame?>, modifier: Modifier = Modifier,
                              onReading: ((FinderAttitude.Reading) -> Unit)? = null,
                              motion: CaptureMotionPlan? = null) {
    val resumed = finderResumed()
    val now = plannerNow()
    val aim = finderAim(guide, now, resumed, onReading)
    if (!resumed) return
    val preview = frame.value
    Box(modifier) {
        if (aim.above && preview != null) {
            if (motion != null) {
                MotionOverlay(guide, now, motion, preview, aim.attitude.guideRotation(guide.correction),
                    aim.displayTurns, aim.declination)
            }
            FinderReticle(aim.projection, preview.optics, aim.displayTurns,
                Modifier.fillMaxSize().testTag("camera-guide-reticle"), keepArrowNearCenter = true)
        }
        val status = when {
            aim.above && preview == null -> "Ждём изображение…"
            guide.correction != null -> "${aim.status} · ${guide.correction.source.label}"
            else -> aim.status
        }
        Text(status, Modifier.align(Alignment.Center).offset(y = 34.dp).testTag("camera-guide-direction")
            .background(Color.Black.copy(alpha = .72f), RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 4.dp),
            color = Color.White, style = MaterialTheme.typography.labelMedium)
    }
}

internal fun DrawScope.drawFinderCrosshair(ink: Color) {
    val outline = Color.Black.copy(alpha = .85f)
    val gap = 6.dp.toPx()
    val arm = 16.dp.toPx()
    for (axis in listOf(Offset(1f, 0f), Offset(-1f, 0f), Offset(0f, 1f), Offset(0f, -1f))) {
        val start = center + axis * gap
        val end = center + axis * arm
        drawLine(outline, start, end, 4.dp.toPx(), StrokeCap.Round)
        drawLine(ink, start, end, 1.8.dp.toPx(), StrokeCap.Round)
    }
}

@Composable
private fun FinderReticle(target: FinderProjection?, optics: FinderOptics?, displayTurns: Int, modifier: Modifier,
                          keepArrowNearCenter: Boolean = false) {
    val accent = MaterialTheme.colorScheme.primary
    Canvas(modifier) {
        val dark = Color.Black.copy(alpha = .85f)
        val aligned = target?.centered == true
        drawFinderCrosshair(if (aligned) accent else Color.White)
        if (target == null) return@Canvas
        val margin = 24.dp.toPx()
        val limitX = center.x - margin
        val limitY = center.y - margin
        if (limitX <= 0 || limitY <= 0) return@Canvas
        val point = optics?.offset(target, size.width, size.height, displayTurns)
        if (if (point == null) aligned else abs(point.first) <= limitX && abs(point.second) <= limitY) {
            val marker = if (point == null) center else center + Offset(point.first, point.second)
            drawCircle(dark, 11.dp.toPx(), marker, style = Stroke(5.dp.toPx()))
            drawCircle(accent, 11.dp.toPx(), marker, style = Stroke(2.5.dp.toPx()))
        } else {
            val length = hypot(target.right, target.up)
            val direction = if (length < 1e-6) Offset(1f, 0f)
                else Offset((target.right / length).toFloat(), (-target.up / length).toFloat())
            val arrowX = if (keepArrowNearCenter) min(limitX, 136.dp.toPx()) else limitX
            val arrowY = if (keepArrowNearCenter) min(limitY, 92.dp.toPx()) else limitY
            val distance = min(arrowX / abs(direction.x), arrowY / abs(direction.y))
            val tip = center + direction * distance
            val base = tip - direction * 16.dp.toPx()
            val side = Offset(-direction.y, direction.x) * 8.dp.toPx()
            val arrow = Path().apply {
                moveTo(tip.x, tip.y); lineTo(base.x + side.x, base.y + side.y)
                lineTo(base.x - side.x, base.y - side.y); close()
            }
            drawPath(arrow, dark, style = Stroke(4.dp.toPx()))
            drawPath(arrow, accent)
        }
    }
}
