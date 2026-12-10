package com.joe6355.astrophoto

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import kotlin.math.abs

/** A fitted image leaves one-finger drags for the pager. Zoom gestures stay anchored at the fingers. */
internal suspend fun PointerInputScope.detectGalleryTransforms(viewport: () -> PhotoViewport, apply: (PhotoViewport) -> Unit) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var panDistance = Offset.Zero
        var zoomFactor = 1f
        var transforming = false
        do {
            val event = awaitPointerEvent()
            if (event.changes.any { it.isConsumed && it.pressed && it.previousPressed }) break
            val current = viewport()
            if (transforming || current.zoom > 1f || event.changes.count { it.pressed } >= 2) {
                val pan = event.calculatePan()
                val zoom = event.calculateZoom()
                if (!transforming) {
                    panDistance += pan
                    zoomFactor *= zoom
                    val pinchDistance = abs(1 - zoomFactor) * event.calculateCentroidSize(useCurrent = false)
                    transforming = maxOf(panDistance.getDistance(), pinchDistance) > viewConfiguration.touchSlop
                }
                if (transforming && (zoom != 1f || pan != Offset.Zero)) {
                    apply(current.transform(event.calculateCentroid(useCurrent = false), pan, zoom))
                    event.changes.filter { it.positionChanged() }.forEach { it.consume() }
                }
            }
        } while (event.changes.any { it.pressed })
    }
}

@Composable
internal fun SavedPhotoGallery(photos: List<PhotoJournalMatch>, initialKey: String, target: PlannerTarget,
                              onSelection: (String) -> Unit, onDismiss: () -> Unit) {
    val initialIndex = photos.indexOfFirst { it.key == initialKey }.coerceAtLeast(0)
    val pager = rememberPagerState(initialPage = initialIndex) { photos.size }
    val scope = rememberCoroutineScope()
    val layers = rememberPhotoLayers(target, target)
    val exposure = rememberSaveable(target) { mutableFloatStateOf(0f) }
    val onSettled by rememberUpdatedState(onSelection)
    LaunchedEffect(photos) {
        if (pager.currentPage != initialIndex) pager.scrollToPage(initialIndex)
        snapshotFlow { pager.settledPage }.collect { onSettled(photos[it].key) }
    }
    val current = photos[pager.currentPage]
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = onDismiss, modifier = Modifier.testTag("gallery-back")) { Text("Мои кадры") }
                    Spacer(Modifier.weight(1f))
                    if (photos.size > 1) {
                        IconButton(onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage - 1) } },
                            enabled = pager.currentPage > 0 && !pager.isScrollInProgress,
                            modifier = Modifier.semantics { contentDescription = "Предыдущий кадр" }) { Text("‹", style = MaterialTheme.typography.headlineSmall) }
                        Text("${pager.currentPage + 1} / ${photos.size}", Modifier.testTag("gallery-position"),
                            style = MaterialTheme.typography.labelLarge)
                        IconButton(onClick = { scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } },
                            enabled = pager.currentPage < photos.lastIndex && !pager.isScrollInProgress,
                            modifier = Modifier.semantics { contentDescription = "Следующий кадр" }) { Text("›", style = MaterialTheme.typography.headlineSmall) }
                    }
                }
                Text(current.frameTitle, Modifier.testTag("gallery-title"), style = MaterialTheme.typography.titleLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(current.sessionTitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                HorizontalPager(state = pager, key = { photos[it].key }, modifier = Modifier.fillMaxWidth().weight(1f)
                    .padding(top = 6.dp).testTag("photo-gallery")) { page ->
                    val photo = photos[page].photo
                    PhotoViewer(photo, Modifier.fillMaxSize(), remember(photo) { PhotoViewState(exposure) },
                        annotateStars = true, initialTarget = target, layers = layers, inPager = photos.size > 1,
                        activePage = page == pager.settledPage)
                }
            }
        }
    }
}
