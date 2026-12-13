package com.joe6355.astrophoto

import android.graphics.Bitmap
import android.view.Gravity
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import com.joe6355.astrophoto.ui.AstroChevron
import com.joe6355.astrophoto.ui.theme.LocalTransitionsEnabled
import com.joe6355.astrophoto.ui.AstroTextButton

internal enum class AlbumPanel {
    MENU, INFO, CHECK, GRID, PROCESSING, SCAN, TIMELAPSE, EXPORT
}

private val folderDate = Regex("""^Session_(\d{8}_\d{6})(?:_|$)""")
private val stampFormat = DateTimeFormatter.ofPattern("uuuuMMdd_HHmmss")
    .withResolverStyle(java.time.format.ResolverStyle.STRICT)
private val dayFormat = DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.forLanguageTag("ru"))
private val timeFormat = DateTimeFormatter.ofPattern("HH:mm")

internal data class AlbumHeading(val date: String, val time: String?, val name: String?)

internal fun albumHeading(session: SessionSummary): AlbumHeading {
    // MediaStore dates can reflect an import. Our folder prefix records the original local time.
    val stamp = folderDate.find(session.folderName)?.groupValues?.get(1)
    val taken = stamp?.let { runCatching { LocalDateTime.parse(it, stampFormat) }.getOrNull() }
        ?: session.createdAtMillis.takeIf { it > 0 }?.let {
            LocalDateTime.ofInstant(Instant.ofEpochMilli(it), ZoneId.systemDefault())
        }
    val name = session.sessionName.removePrefix("Session_${stamp}_")
        .takeUnless { it.isBlank() || it == "Session_$stamp" }
        ?.replace('_', ' ')
    return AlbumHeading(taken?.format(dayFormat) ?: "Дата неизвестна", taken?.format(timeFormat), name)
}

internal fun albumFrameCount(n: Int): String = when {
    n % 100 in 11..14 -> "$n кадров"
    n % 10 == 1 -> "$n кадр"
    n % 10 in 2..4 -> "$n кадра"
    else -> "$n кадров"
}

@Composable
internal fun AlbumHeader(
    session: SessionSummary,
    cover: SessionFrame?,
    count: Int,
    size: String,
    active: Boolean,
    onBack: () -> Unit,
    onMenu: () -> Unit
) {
    val heading = remember(session.folderName, session.sessionName, session.createdAtMillis) { albumHeading(session) }
    val colors = MaterialTheme.colorScheme
    val accent = if (colors.background.luminance() > 0.5f) Color.White else colors.onBackground
    val details = listOfNotNull(heading.time, albumFrameCount(count), size)
        .joinToString("\u00a0· ") { it.replace(' ', '\u00a0') }
    val target = session.skyTarget?.label?.takeUnless { it.equals(heading.name, ignoreCase = true) }
    Box(Modifier.fillMaxWidth().heightIn(min = 192.dp)) {
        if (cover != null) {
            AlbumImage(cover, 960, Modifier.matchParentSize().testTag("album-cover"))
        } else {
            Box(Modifier.matchParentSize().background(colors.surfaceVariant))
        }
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(
            0f to Color.Black.copy(alpha = .16f),
            .33f to Color.Transparent,
            .7f to colors.background.copy(alpha = .84f),
            1f to colors.background
        )))
        Column(Modifier.fillMaxWidth().align(Alignment.BottomStart).padding(horizontal = 18.dp)
            .padding(top = 72.dp, bottom = 10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            val label = listOfNotNull(heading.name, target).joinToString(" · ")
            if (label.isNotBlank()) Text(label, color = colors.primary, maxLines = 2,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
            Text(heading.date, color = colors.onBackground, style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold)
            Text(details, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        }
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, modifier = Modifier.background(Color.Black.copy(.5f), CircleShape)) {
                Icon(painterResource(R.drawable.ic_photo_back), "Назад", tint = accent)
            }
            Spacer(Modifier.weight(1f))
            if (active) Text("Активная", style = MaterialTheme.typography.labelMedium, color = accent,
                modifier = Modifier.background(Color.Black.copy(.64f), CircleShape).padding(10.dp, 5.dp))
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onMenu, modifier = Modifier.background(Color.Black.copy(.5f), CircleShape)) {
                Icon(painterResource(R.drawable.ic_more_vert), "Меню сессии", tint = accent)
            }
        }
    }
}

private val albumDecoders = Semaphore(3)

// For near-black skies, lift luminance above the JPEG noise floor without amplifying chroma blocks.
// The original files, full-size viewer and processing pipeline keep the original exposure.
internal fun albumPreviewMatrix(skyLevel: Int): FloatArray? {
    if (skyLevel >= 60) return null
    val gain = (60f / skyLevel.coerceAtLeast(1)).coerceAtMost(14f)
    val chroma = ((skyLevel - 6) / 18f).coerceIn(0f, 1f)
    val neutral = gain * (1f - chroma)
    val color = gain * chroma
    val offset = -2f * neutral
    val r = .30f * neutral
    val g = .59f * neutral
    val b = .11f * neutral
    return floatArrayOf(
        r + color, g, b, 0f, offset,
        r, g + color, b, 0f, offset,
        r, g, b + color, 0f, offset,
        0f, 0f, 0f, 1f, 0f
    )
}

private fun previewSkyLevel(bitmap: Bitmap): Int {
    val sample = IntArray(16 * 16) { i ->
        pixelLuminance(bitmap.getPixel(i % 16 * bitmap.width / 16, i / 16 * bitmap.height / 16))
    }
    sample.sort()
    return sample[240]
}

@Composable
private fun AlbumImage(frame: SessionFrame, size: Int, modifier: Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val repository = remember(context) { CroppedFramesRepository(context) }
    val preview by produceState<Pair<Bitmap, Int>?>(null, frame, size) {
        value = null
        // MediaStore thumbnails can be smaller and much more compressed than the album cover.
        value = try {
            albumDecoders.withPermit {
                repository.loadEditorPreview(frame, size)?.let { image ->
                    image to withContext(Dispatchers.Default) { previewSkyLevel(image) }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        val loaded = preview
        if (loaded == null) {
            Icon(painterResource(R.drawable.ic_session_placeholder), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            val (bitmap, level) = loaded
            val filter = remember(level) {
                albumPreviewMatrix(level)?.let { ColorFilter.colorMatrix(ColorMatrix(it)) }
            }
            Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, colorFilter = filter)
            if (level < 24) {
                val colors = MaterialTheme.colorScheme
                Box(Modifier.matchParentSize().background(Brush.linearGradient(listOf(
                    colors.primary.copy(alpha = .14f), colors.surfaceVariant.copy(alpha = .5f)
                ))))
            }
        }
    }
}

@Composable
private fun AlbumThumbnail(
    frame: SessionFrame, index: Int, modifier: Modifier, remaining: Int = 0,
    previewSize: Int = 240, onClick: () -> Unit
) {
    val label = if (remaining > 0) "Ещё ${albumFrameCount(remaining)}" else "Кадр ${index + 1}, ${frame.fileName}"
    Box(modifier.clip(RoundedCornerShape(10.dp)).clickable(role = Role.Button, onClick = onClick)
        .semantics { contentDescription = label }.testTag("album-frame-$index"), contentAlignment = Alignment.Center) {
        AlbumImage(frame, previewSize, Modifier.matchParentSize())
        if (remaining > 0) {
            Box(Modifier.matchParentSize().background(Color.Black.copy(.56f)))
            Text("+$remaining", color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        } else {
            Text((index + 1).toString(), Modifier.align(Alignment.BottomStart).padding(5.dp)
                .background(Color.Black.copy(.48f), CircleShape).padding(horizontal = 6.dp, vertical = 1.dp),
                color = Color.White, style = MaterialTheme.typography.labelSmall)
        }
    }
}

// Keep the cover and the actions visible together when there is room. At a large
// font scale or on a short screen the surrounding LazyColumn can still scroll.
internal fun albumPreviewRows(viewportHeight: Dp, frameCount: Int): Int =
    if (viewportHeight >= 696.dp && frameCount > 3) 2 else 1

internal fun albumRemainingCount(frameCount: Int, slots: Int): Int =
    if (frameCount > slots) frameCount - slots + 1 else 0

@Composable
internal fun AlbumStrip(
    frames: List<SessionFrame>,
    loading: Boolean,
    viewportHeight: Dp,
    onAll: () -> Unit,
    onFrame: (SessionFrame) -> Unit
) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Кадры", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onBackground, fontWeight = FontWeight.SemiBold)
            AstroTextButton(onClick = onAll, modifier = Modifier.testTag("album-all"), contentPadding = PaddingValues(start = 10.dp)) {
                Text(if (frames.isEmpty()) "Все кадры" else "Все ${frames.size}")
                AstroChevron()
            }
        }
        if (frames.isEmpty()) {
            Text(
                if (loading) "Проверяем кадры…" else "Основных кадров пока нет",
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            val rows = albumPreviewRows(viewportHeight, frames.size)
            val columns = if (frames.size <= 2 || (rows == 2 && frames.size == 4)) 2 else 3
            val slots = rows * columns
            val gap = 7.dp
            // Reserve the normal header, title, action rows and their padding.
            val height = (viewportHeight - 512.dp).coerceIn(108.dp, if (rows == 2) 284.dp else 172.dp)
            Column(Modifier.fillMaxWidth().height(height),
                verticalArrangement = Arrangement.spacedBy(gap)) {
                repeat(rows) { row ->
                    Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                        repeat(columns) { column ->
                            val index = row * columns + column
                            val frame = frames.getOrNull(index)
                            if (frame == null) Spacer(Modifier.weight(1f))
                            else {
                                val more = if (index == slots - 1) albumRemainingCount(frames.size, slots) else 0
                                AlbumThumbnail(frame, index, Modifier.weight(1f).fillMaxHeight(), more, previewSize = 360) {
                                    if (more > 0) onAll() else onFrame(frame)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ColumnScope.AlbumGrid(frames: List<SessionFrame>, onFrame: (SessionFrame) -> Unit, onManage: () -> Unit) {
    LazyVerticalGrid(columns = GridCells.Adaptive(55.dp),
        modifier = Modifier.weight(1f, fill = false).fillMaxWidth().heightIn(max = 380.dp).testTag("album-grid"),
        horizontalArrangement = Arrangement.spacedBy(5.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        itemsIndexed(frames, key = { _, frame -> frame.key }) { index, frame ->
            AlbumThumbnail(frame, index, Modifier.aspectRatio(.8f)) { onFrame(frame) }
        }
    }
    AlbumAction(R.drawable.ic_album_sliders, "Отбор и обрезка", "Все категории и отметки", onClick = onManage)
}

@Composable
internal fun AlbumAction(
    @DrawableRes icon: Int, title: String, subtitle: String? = null,
    modifier: Modifier = Modifier, enabled: Boolean = true, destructive: Boolean = false, onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val tint = when {
        !enabled -> colors.onSurface.copy(alpha = .45f)
        destructive -> colors.error
        else -> colors.primary
    }
    Row(modifier.fillMaxWidth().heightIn(min = if (subtitle == null) 51.dp else 67.dp)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 3.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Icon(painterResource(icon), null, Modifier.size(22.dp), tint)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = if (destructive || !enabled) tint else colors.onSurface)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        if (enabled) AstroChevron(tint = colors.onSurfaceVariant)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SessionAlbumSheet(
    title: String,
    onDismiss: () -> Unit,
    dismissible: Boolean = true,
    scrollable: Boolean = true,
    content: @Composable ColumnScope.() -> Unit
) {
    val body: @Composable ColumnScope.() -> Unit = {
        Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold)
            if (dismissible) IconButton(onClick = onDismiss) {
                Icon(painterResource(R.drawable.ic_album_close), "Закрыть", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Column(Modifier.fillMaxWidth().weight(1f, fill = false)
            .then(if (scrollable) Modifier.verticalScroll(rememberScrollState()) else Modifier)
            .padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
    }
    // A Material sheet always animates its entrance. Keep the same content and
    // dismissal rules in an anchored dialog when the user requests instant changes.
    if (!LocalTransitionsEnabled.current) {
        Dialog(
            onDismissRequest = { if (dismissible) onDismiss() },
            properties = DialogProperties(
                dismissOnBackPress = dismissible,
                dismissOnClickOutside = dismissible,
                usePlatformDefaultWidth = false
            )
        ) {
            val window = (LocalView.current.parent as? DialogWindowProvider)?.window
            SideEffect {
                if (window != null) {
                    if (window.attributes.gravity != Gravity.BOTTOM) window.setGravity(Gravity.BOTTOM)
                    if (window.attributes.windowAnimations != 0) window.setWindowAnimations(0)
                }
            }
            Surface(
                modifier = Modifier.widthIn(max = 640.dp).fillMaxWidth(),
                shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
            ) {
                Column(Modifier.padding(top = 8.dp), content = body)
            }
        }
        return
    }
    val canClose by rememberUpdatedState(dismissible)
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true,
        confirmValueChange = { it != SheetValue.Hidden || canClose })
    ModalBottomSheet(onDismissRequest = { if (dismissible) onDismiss() }, sheetState = sheet,
        containerColor = MaterialTheme.colorScheme.surface, dragHandle = null,
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = dismissible)) {
        Box(Modifier.padding(top = 10.dp).size(36.dp, 4.dp).align(Alignment.CenterHorizontally)
            .background(MaterialTheme.colorScheme.outlineVariant, CircleShape))
        body()
    }
}
