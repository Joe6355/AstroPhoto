package com.joe6355.astrophoto.ui

import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.center
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas as BitmapCanvas
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random
import com.joe6355.astrophoto.AppScreen
import com.joe6355.astrophoto.ui.theme.AstroColors
import com.joe6355.astrophoto.ui.theme.LocalTransitionsEnabled

/** Decorative artwork, never a substitute for a session thumbnail or live preview. */
enum class OrbitScene(val label: String) {
    ORBITS("Орбиты"), MILKY_WAY("Млечный путь"), METEORS("Метеоры"),
    CONSTELLATIONS("Созвездия"), ECLIPSE("Затмение")
}

private val stars = Random(6355).let { random ->
    List(480) { Triple(random.nextFloat(), random.nextFloat(), random.nextFloat()) }
}

// A display list would replay every gradient and star on the GPU on each pulse.
// Rasterize once per size and palette, capped at 4 MiB and owned by this screen.
@Composable
private fun StaticSky(modifier: Modifier, milkyWay: Boolean, background: Color, accent: Color, starlight: Color) {
    val density = LocalDensity.current
    val direction = LocalLayoutDirection.current
    var bounds by remember { mutableStateOf(IntSize.Zero) }
    var sky by remember(background, accent, starlight) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(bounds, milkyWay, density, direction, background, accent, starlight) {
        val pixels = bounds
        if (pixels.width == 0 || pixels.height == 0) return@LaunchedEffect
        sky = withContext(Dispatchers.Default) {
            val scale = sqrt(1_048_576f / (pixels.width.toFloat() * pixels.height)).coerceAtMost(1f)
            val image = ImageBitmap((pixels.width * scale).toInt().coerceAtLeast(1),
                (pixels.height * scale).toInt().coerceAtLeast(1))
            CanvasDrawScope().draw(Density(density.density * scale), direction, BitmapCanvas(image),
                Size(image.width.toFloat(), image.height.toFloat())) {
                drawRect(Brush.linearGradient(listOf(background, lerp(background, accent, 0.16f), background)))
                // Keep atmospheric light behind crisp, pixel-scale star cores.
                val glow = size.width * if (milkyWay) 0.38f else 0.27f
                repeat(14) { index ->
                    val center = Offset(size.width * (0.26f + index * 0.045f), size.height * (1f - index * 0.072f))
                    drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = 0.025f), Color.Transparent),
                        center, glow), glow, center)
                }
                stars.forEachIndexed { index, (x, y, brightness) ->
                    val center = Offset(size.width * x, size.height * y)
                    val twinkle = 0.9f + 0.1f * kotlin.math.sin(index.toFloat())
                    if (index % 91 == 0) {
                        drawCircle(Brush.radialGradient(listOf(starlight.copy(alpha = 0.35f), Color.Transparent),
                            center, 2.5.dp.toPx()), 2.5.dp.toPx(), center)
                    }
                    drawCircle(starlight.copy(alpha = (0.38f + brightness * 0.62f) * twinkle),
                        (0.35f + brightness * 0.55f).dp.toPx(), center)
                }
                if (milkyWay) {
                    stars.take(240).forEach { (x, y, brightness) ->
                        val bandY = 0.93f - x * 0.9f + (y - 0.5f) * 0.22f
                        drawCircle(starlight.copy(alpha = 0.24f + brightness * 0.4f), 0.5.dp.toPx(),
                            Offset(size.width * x, size.height * bandY))
                    }
                }
            }
            image.prepareToDraw()
            image
        }
    }
    Canvas(modifier.onSizeChanged { bounds = it }.graphicsLayer()) {
        val image = sky
        if (image == null) drawRect(background)
        else drawImage(image, dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()))
    }
}

@Composable
fun OrbitArtwork(modifier: Modifier = Modifier, scene: OrbitScene = OrbitScene.METEORS, animated: Boolean = false) {
    val phase = remember { mutableFloatStateOf(0f) }
    val active = animated && LocalTransitionsEnabled.current
    LaunchedEffect(active, scene) {
        if (!active) {
            phase.floatValue = 0f
            return@LaunchedEffect
        }
        val motion = coroutineContext[MotionDurationScale]
        var previous = withInfiniteAnimationFrameMillis { it }
        while (true) {
            val scale = motion?.scaleFactor ?: 1f
            if (scale <= 0f) {
                phase.floatValue = 0f
                snapshotFlow { motion?.scaleFactor ?: 1f }.first { it > 0f }
                previous = withInfiniteAnimationFrameMillis { it }
                continue
            }
            val frame = withInfiniteAnimationFrameMillis { it }
            val time = (phase.floatValue + (frame - previous) / (40_000f * scale)) % 1f
            previous = frame
            phase.floatValue = time
            // Between meteors, let the frame clock sleep instead of sampling it at 120 Hz.
            if (scene != OrbitScene.ECLIPSE && (scene != OrbitScene.METEORS || time * 3f % 1f >= .18f)) {
                delay(90L)
            }
        }
    }
    val colors = MaterialTheme.colorScheme
    val light = colors.background.luminance() > 0.5f
    val background = if (light) AstroColors.Background else colors.background
    val accent = if (light) AstroColors.Secondary else colors.secondary
    val starlight = if (light) AstroColors.TextPrimary else colors.onBackground
    Box(modifier) {
        StaticSky(Modifier.matchParentSize(), scene == OrbitScene.MILKY_WAY, background, accent, starlight)
        Canvas(Modifier.matchParentSize().graphicsLayer()) {
            val time = phase.floatValue
            for (index in stars.indices step 23) {
                val (x, y, brightness) = stars[index]
                val pulse = 0.22f + 0.18f * kotlin.math.sin(time * 8f * kotlin.math.PI.toFloat() + index)
                drawCircle(starlight.copy(alpha = pulse), (0.65f + brightness * 0.55f).dp.toPx(),
                    Offset(size.width * x, size.height * y))
            }
            val radius = size.minDimension * 0.36f
            val center = Offset(size.width * 0.86f, size.height * 0.38f)
            if (scene == OrbitScene.ORBITS) {
                val pulse = 1f + kotlin.math.sin(time * 2f * kotlin.math.PI.toFloat()) * 0.035f
                drawCircle(accent.copy(alpha = 0.3f), radius * pulse, center, style = Stroke(0.65.dp.toPx()))
                drawCircle(accent.copy(alpha = 0.24f), radius * 0.67f * pulse, center, style = Stroke(0.65.dp.toPx()))
            }
            if (scene == OrbitScene.METEORS) {
                repeat(3) { index ->
                    // Three passes per 40-second cycle, with quiet gaps between them.
                    val progress = (time + index / 3f) % 1f
                    if (progress < 0.06f) {
                        val travel = progress / 0.06f
                        val head = Offset(size.width * (0.2f + travel * 0.7f), size.height * (0.08f + index * 0.11f + travel * 0.26f))
                        val tail = head - Offset(size.width * 0.17f, size.height * 0.084f)
                        val intensity = kotlin.math.sin(travel * kotlin.math.PI.toFloat())
                        drawLine(Brush.linearGradient(listOf(Color.Transparent, starlight.copy(alpha = intensity)), tail, head),
                            tail, head, 1.2.dp.toPx())
                        drawCircle(starlight.copy(alpha = intensity), 1.5.dp.toPx(), head)
                    }
                }
            }
            if (scene == OrbitScene.CONSTELLATIONS) {
                // A decorative asterism, not a labelled astronomical sky map.
                val points = listOf(.17f to .21f, .32f to .16f, .48f to .26f,
                    .64f to .23f, .81f to .31f, .71f to .45f, .53f to .4f)
                    .map { (x, y) -> Offset(size.width * x, size.height * y) }
                val pulse = .72f + .16f * kotlin.math.sin(time * 4f * kotlin.math.PI.toFloat())
                points.zipWithNext().forEach { (start, end) ->
                    drawLine(accent.copy(alpha = pulse * .6f), start, end, .8.dp.toPx())
                }
                drawLine(accent.copy(alpha = pulse * .6f), points.last(), points[2], .8.dp.toPx())
                points.forEach { point ->
                    drawCircle(Brush.radialGradient(listOf(accent.copy(alpha = .45f), Color.Transparent),
                        point, 6.dp.toPx()), 6.dp.toPx(), point)
                    drawCircle(starlight.copy(alpha = pulse), 1.8.dp.toPx(), point)
                }
            }
            if (scene == OrbitScene.ECLIPSE) {
                val eclipseCenter = Offset(size.width * .65f, size.height * .3f)
                val eclipseRadius = size.minDimension * .19f
                val pulse = 1f + .035f * kotlin.math.sin(time * 2f * kotlin.math.PI.toFloat())
                drawCircle(Brush.radialGradient(listOf(Color.Transparent, accent.copy(alpha = .28f),
                    Color.Transparent), eclipseCenter, eclipseRadius * 1.65f * pulse),
                    eclipseRadius * 1.65f * pulse, eclipseCenter)
                drawCircle(background, eclipseRadius, eclipseCenter)
                drawCircle(accent.copy(alpha = .9f), eclipseRadius, eclipseCenter, style = Stroke(1.dp.toPx()))
                drawArc(starlight.copy(alpha = .92f), 205f + time * 360f, 70f, false,
                    eclipseCenter - Offset(eclipseRadius, eclipseRadius),
                    Size(eclipseRadius * 2, eclipseRadius * 2), style = Stroke(1.8.dp.toPx()))
            }
        }
        Canvas(Modifier.matchParentSize().graphicsLayer()) {
            drawRect(Brush.verticalGradient(0f to Color.Transparent, .45f to Color.Transparent,
                1f to background.copy(alpha = 0.88f)))
            val horizon = Path().apply {
                moveTo(0f, size.height)
                repeat(46) { index ->
                    val x = index / 45f
                    lineTo(size.width * x, size.height * (0.975f - 0.012f * kotlin.math.sin(x * 17f) - stars[index].third * 0.01f))
                }
                lineTo(size.width, size.height); close()
            }
            drawPath(horizon, background)
        }
    }
}

enum class OrbitDestination(val label: String) {
    HOME("Главная"), CAMERA("Камера"), SESSIONS("Съёмки")
}

private const val TAB_DURATION = 260

/** Animate just the incoming layer. Never retain a second camera, pager or saveable provider. */
@Composable
internal fun Modifier.screenEntrance(destination: Any, tabDirection: Int = 0): Modifier {
    val enabled = LocalTransitionsEnabled.current
    val progress = remember(destination) { Animatable(if (enabled) 0f else 1f) }
    LaunchedEffect(progress, enabled) {
        if (!enabled) progress.snapTo(1f)
        else if (progress.value < 1f) {
            val duration = if (tabDirection == 0) 240 else TAB_DURATION
            progress.animateTo(1f, tween(duration, easing = FastOutSlowInEasing))
        }
    }
    if (!enabled) return this
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -tabDirection else tabDirection
    return graphicsLayer {
        // The entrance is drawn over the theme background. Avoid a full-screen
        // intermediate texture just to fade and translate the incoming content.
        compositingStrategy = CompositingStrategy.ModulateAlpha
        val remaining = 1f - progress.value
        val zoom = tabDirection == 0
        alpha = 1f - (if (zoom) 0.88f else 0.75f) * remaining
        scaleX = if (zoom) 1f - 0.09f * remaining else 1f
        scaleY = scaleX
        translationX = direction * size.width * 0.17f * remaining
    }
}

@Composable
internal fun OrbitAppLayout(
    screen: AppScreen,
    selected: OrbitDestination?,
    navigationEnabled: Boolean,
    fullWidth: Boolean,
    onSelected: (OrbitDestination) -> Unit,
    content: @Composable () -> Unit
) {
    // Session details keep the Sessions tab selected. Only a change of tab slides.
    var previousTab by remember { mutableStateOf(selected) }
    val direction = remember(screen) {
        val from = previousTab
        if (from != null && selected != null) selected.compareTo(from).coerceIn(-1, 1) else 0
    }
    SideEffect { previousTab = selected }
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val useRail = maxWidth >= 600.dp && maxHeight >= 280.dp
        Column(Modifier.fillMaxSize()) {
            Row(Modifier.weight(1f).fillMaxWidth()) {
                if (useRail && selected != null) {
                    OrbitNavigation(selected, onSelected, navigationEnabled, rail = true)
                    VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                }
                Box(Modifier.weight(1f).fillMaxHeight().clipToBounds(), contentAlignment = Alignment.TopCenter) {
                    val width = when {
                        fullWidth || !useRail -> Modifier
                        else -> when (screen) {
                            AppScreen.About, AppScreen.Settings, AppScreen.Privacy, AppScreen.Help,
                            AppScreen.DiagnosticsDetails, AppScreen.SelfCheck -> Modifier.widthIn(max = 720.dp)
                            else -> Modifier.widthIn(max = 1040.dp)
                        }
                    }
                    Box(width.fillMaxSize().screenEntrance(screen, direction)) { content() }
                }
            }
            if (!useRail && selected != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                OrbitNavigation(selected, onSelected, navigationEnabled, rail = false)
            }
        }
    }
}

@Composable
private fun OrbitNavigation(
    selected: OrbitDestination,
    onSelected: (OrbitDestination) -> Unit,
    enabled: Boolean,
    rail: Boolean
) {
    val colors = MaterialTheme.colorScheme
    // Measure real icon positions so the same highlight works with either layout and large fonts.
    val centers = remember { mutableStateMapOf<OrbitDestination, Offset>() }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val target = centers[selected]?.minus(origin)
    val animated = if (LocalTransitionsEnabled.current && target != null) {
        animateOffsetAsState(target, tween(TAB_DURATION, easing = FastOutSlowInEasing), label = "tab")
    } else null
    val indicator = Modifier.onGloballyPositioned { origin = it.positionInRoot() }.drawBehind {
        val center = animated?.value ?: target ?: return@drawBehind
        val pill = Size((if (rail) 56.dp else 64.dp).toPx(), 32.dp.toPx())
        drawRoundRect(colors.primaryContainer, center - pill.center, pill, CornerRadius(pill.height / 2))
    }
    val icon: @Composable (OrbitDestination) -> Unit = { destination ->
        OrbitNavigationIcon(destination, Modifier.onGloballyPositioned {
            centers[destination] = it.positionInRoot() + it.size.toSize().center
        })
    }
    val label: @Composable (OrbitDestination) -> Unit = {
        Text(it.label, style = MaterialTheme.typography.labelSmall)
    }
    val insets = WindowInsets(0, 0, 0, 0)
    if (rail) {
        NavigationRail(modifier = indicator, containerColor = Color.Transparent, windowInsets = insets) {
            val itemColors = NavigationRailItemDefaults.colors(
                selectedIconColor = colors.primary, selectedTextColor = colors.primary,
                indicatorColor = Color.Transparent, unselectedIconColor = colors.onSurfaceVariant,
                unselectedTextColor = colors.onSurfaceVariant
            )
            OrbitDestination.entries.forEach { destination ->
                NavigationRailItem(selected = destination == selected, onClick = { onSelected(destination) },
                    enabled = enabled, icon = { icon(destination) }, label = { label(destination) }, colors = itemColors)
            }
        }
    } else {
        NavigationBar(modifier = indicator, containerColor = Color.Transparent, tonalElevation = 0.dp, windowInsets = insets) {
            val itemColors = NavigationBarItemDefaults.colors(
                selectedIconColor = colors.primary, selectedTextColor = colors.primary,
                indicatorColor = Color.Transparent, unselectedIconColor = colors.onSurfaceVariant,
                unselectedTextColor = colors.onSurfaceVariant
            )
            OrbitDestination.entries.forEach { destination ->
                NavigationBarItem(selected = destination == selected, onClick = { onSelected(destination) },
                    enabled = enabled, icon = { icon(destination) }, label = { label(destination) }, colors = itemColors)
            }
        }
    }
}

@Composable
private fun OrbitNavigationIcon(destination: OrbitDestination, modifier: Modifier) {
    val color = LocalContentColor.current
    Canvas(modifier.size(22.dp)) {
        val w = size.width
        val stroke = Stroke(1.5.dp.toPx())
        when (destination) {
            OrbitDestination.HOME -> {
                val path = Path().apply {
                    moveTo(w * .12f, w * .43f); lineTo(w * .5f, w * .1f)
                    lineTo(w * .88f, w * .43f); lineTo(w * .88f, w * .9f)
                    lineTo(w * .6f, w * .9f); lineTo(w * .6f, w * .6f)
                    lineTo(w * .4f, w * .6f); lineTo(w * .4f, w * .9f)
                    lineTo(w * .12f, w * .9f); close()
                }
                drawPath(path, color, style = stroke)
            }
            OrbitDestination.CAMERA -> {
                drawRoundRect(color, Offset(w * .08f, w * .25f), Size(w * .84f, w * .6f), style = stroke)
                drawCircle(color, w * .17f, Offset(w * .5f, w * .55f), style = stroke)
                drawLine(color, Offset(w * .35f, w * .13f), Offset(w * .65f, w * .13f), stroke.width)
            }
            OrbitDestination.SESSIONS -> {
                drawRoundRect(color, Offset(w * .23f, w * .08f), Size(w * .67f, w * .67f), style = stroke)
                drawCircle(color, w * .055f, Offset(w * .67f, w * .28f))
                drawLine(color, Offset(w * .1f, w * .25f), Offset(w * .1f, w * .9f), stroke.width)
                drawLine(color, Offset(w * .1f, w * .9f), Offset(w * .75f, w * .9f), stroke.width)
            }
        }
    }
}
