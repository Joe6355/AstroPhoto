package com.joe6355.astrophoto

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.util.Size
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import com.joe6355.astrophoto.ui.AstroChevron
import com.joe6355.astrophoto.ui.theme.LocalTransitionsEnabled

private val seriesFrame = Regex("""AstroSeries_\d{8}_\d{6}_(\d+)\.jpe?g""", RegexOption.IGNORE_CASE)
private val sessionPrefix = Regex("""^Session_\d{8}_\d{6}_""")

internal fun frameDisplayTitle(fileName: String) = seriesFrame.matchEntire(fileName)
    ?.let { "Кадр " + it.groupValues[1] } ?: fileName
internal val PhotoJournalMatch.frameTitle: String get() = frameDisplayTitle(photo.displayName)
internal val PhotoJournalMatch.sessionTitle: String get() = sessionName?.let {
    if (sessionPrefix.containsMatchIn(it)) it.replaceFirst(sessionPrefix, "").replace('_', ' ') else it
}?.takeIf { it.isNotBlank() } ?: "Вне сессии"

private data class FinderPhotoPreview(val bitmap: Bitmap?, val time: String?)

private fun loadFinderPreview(context: Context, photo: ImageSourceReference): FinderPhotoPreview? {
    val resolved = ProcessedImageSourceResolver(context).resolve(photo) ?: return null
    val uri = (resolved as? ResolvedImageSource.Provider)?.record?.uri?.toUri()
    fun open() = when (resolved) {
        is ResolvedImageSource.Provider -> context.contentResolver.openInputStream(resolved.record.uri.toUri())
        is ResolvedImageSource.LegacyFile -> File(resolved.absolutePath).inputStream()
    }
    val time = runCatching { open()?.use { ExifInterface(it).getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) }
        ?.takeIf { it.length >= 16 }?.substring(11, 16) }.getOrNull()
    val systemPreview = if (Build.VERSION.SDK_INT >= 29 && uri != null) runCatching {
        context.contentResolver.loadThumbnail(uri, Size(320, 320), null)
    }.getOrNull() else null
    val bitmap = systemPreview ?: decodeSampledOrientedJpeg(::open) { header ->
        Integer.highestOneBit((maxOf(header.width, header.height) / 320).coerceAtLeast(1))
    }
    return FinderPhotoPreview(bitmap, time)
}

@Composable
internal fun FinderPhotoTray(expanded: Boolean, onExpandedChange: (Boolean) -> Unit, photos: List<PhotoJournalMatch>?,
                            target: PlannerTarget, onOpen: (PhotoJournalMatch) -> Unit, modifier: Modifier = Modifier) {
    val scroll = rememberLazyListState()
    var distance by remember { mutableFloatStateOf(0f) }
    val threshold = with(LocalDensity.current) { 28.dp.toPx() }
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
        color = MaterialTheme.colorScheme.surfaceVariant) {
        Column {
            Column(Modifier.fillMaxWidth().testTag("finder-photo-tray")
                .draggable(rememberDraggableState { distance += it }, Orientation.Vertical,
                    onDragStarted = { distance = 0f }, onDragStopped = {
                        if (distance < -threshold) onExpandedChange(true)
                        if (distance > threshold) onExpandedChange(false)
                    })
                .clickable(role = Role.Button) { onExpandedChange(!expanded) }
                .semantics { stateDescription = if (expanded) "Развёрнуто" else "Свёрнуто" }
                .padding(horizontal = 16.dp, vertical = 6.dp)) {
                Spacer(Modifier.align(Alignment.CenterHorizontally).size(30.dp, 3.dp)
                    .background(MaterialTheme.colorScheme.outline, RoundedCornerShape(2.dp)))
                Row(Modifier.fillMaxWidth().heightIn(min = 36.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Мои кадры", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    photos?.let { Text("Кадров: " + it.size, style = MaterialTheme.typography.labelMedium) }
                    AstroChevron(Modifier.padding(start = 10.dp), angle = if (expanded) 90f else -90f)
                }
            }
            val animated = LocalTransitionsEnabled.current
            AnimatedVisibility(expanded,
                enter = if (animated) expandVertically() else EnterTransition.None,
                exit = if (animated) shrinkVertically() else ExitTransition.None
            ) {
                when {
                    photos == null -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                    photos.isEmpty() -> Text(if (target.body == null) "Кадров пока нет. Откройте JPEG и нажмите «Звёзды»."
                        else "Кадров пока нет. Здесь появятся кадры серий с этой целью.",
                        Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp).testTag("finder-photo-empty"),
                        style = MaterialTheme.typography.bodyMedium)
                    else -> BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                        val cardWidth = ((maxWidth - 8.dp) / 2).coerceAtMost(190.dp)
                        LazyRow(Modifier.testTag("finder-photo-list"), state = scroll,
                            horizontalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(bottom = 8.dp)) {
                            items(photos, key = { it.key }) { match -> FinderPhotoCard(match, { onOpen(match) }, Modifier.width(cardWidth)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun FinderPhotoCard(match: PhotoJournalMatch, onClick: () -> Unit, modifier: Modifier) {
    val context = LocalContext.current.applicationContext
    val preview by produceState<FinderPhotoPreview?>(null, match.photo) {
        value = withContext(Dispatchers.IO) { try { loadFinderPreview(context, match.photo) }
            catch (_: Exception) { null } catch (_: OutOfMemoryError) { null } }
    }
    Card(onClick = onClick, modifier = modifier.testTag("finder-frame-" + match.photo.displayName),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Box(Modifier.fillMaxWidth().height(58.dp).background(MaterialTheme.colorScheme.surfaceContainerLowest),
            contentAlignment = Alignment.Center) {
            val bitmap = preview?.bitmap
            if (bitmap != null) Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Text("JPEG", style = MaterialTheme.typography.labelSmall)
        }
        Column(Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
            Text(match.frameTitle, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
            Text(listOfNotNull(preview?.time, match.sessionTitle).joinToString(" · "), maxLines = 1,
                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
        }
    }
}
