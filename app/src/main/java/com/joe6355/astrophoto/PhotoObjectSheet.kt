package com.joe6355.astrophoto

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.joe6355.astrophoto.ui.AstroPrimaryButton
import com.joe6355.astrophoto.ui.AstroSecondaryButton
import com.joe6355.astrophoto.ui.AstroTextButton
import com.joe6355.astrophoto.ui.AstroTopBar
import kotlinx.coroutines.CancellationException
import java.io.IOException

internal data class RelatedGallery(val photos: List<PhotoJournalMatch>, val initialKey: String, val target: PlannerTarget?)

@Composable
internal fun PhotoObjectSheet(marker: PhotoMarker, source: ImageSourceReference, starDetails: ByteArray?,
                              onRelatedGallery: ((RelatedGallery) -> Unit)?, onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var showMap by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    var gallery by remember { mutableStateOf<RelatedGallery?>(null) }
    val info = remember(marker, starDetails) {
        when (marker) {
            is PhotoSkyObject -> deepSkyDetails[marker.target]
            is PhotoStarLabel -> starDetails?.let { bytes ->
                try { readStarDetails(bytes.inputStream(), marker.catalogueIndex) }
                catch (_: IOException) { null }
                catch (_: IllegalArgumentException) { null }
            }
        }
    }
    val revision by PhotoFigureJournal.revision.collectAsState()
    var searchError by remember { mutableStateOf(false) }
    val matches by produceState<List<PhotoJournalMatch>?>(null, searching, revision) {
        if (!searching) return@produceState
        searchError = false
        value = try {
            val sessions = try { SessionBrowserRepository(context).loadSessions() }
                catch (_: SecurityException) { emptyList() }
            PhotoFigureJournal.otherPhotos(context, marker, source, sessions)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { searchError = true; null }
    }

    // Replace a related gallery when following another star, rather than stacking decoders.
    gallery?.let { opened ->
        key(opened) {
            SavedPhotoGallery(opened.photos, opened.initialKey, opened.target, onSelection = {},
                onRelatedGallery = { gallery = it }, onDismiss = { gallery = null })
        }
        return
    }
    if (showMap) {
        PhotoObjectMap(marker) { showMap = false }
        return
    }
    val photos = matches
    SessionAlbumSheet(marker.title, onDismiss) {
        val colors = MaterialTheme.colorScheme
        if (info != null) {
            Text("${info.kind}  ·  ${info.constellation}", color = colors.primary,
                style = MaterialTheme.typography.titleSmall, modifier = Modifier.testTag("photo-object-kind"))
            (marker as? PhotoStarLabel)?.observingHint()?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium)
            }
            Text(info.description, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            Surface(Modifier.fillMaxWidth().padding(vertical = 6.dp), shape = MaterialTheme.shapes.large,
                color = colors.surfaceVariant.copy(alpha = .55f)) {
                Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    ObjectValue("Расстояние", info.distanceText, Modifier.weight(1.2f))
                    ObjectValue("Звёздная величина", info.magnitude, Modifier.weight(1f))
                }
            }
        } else {
            Text("Нет данных справочника", style = MaterialTheme.typography.bodySmall)
        }
        Text(if (marker is PhotoSkyObject)
            "Ромб отмечает место по карте. Сам объект может быть слишком слабым для этого снимка."
            else "Чем меньше звёздная величина, тем ярче звезда на небе.",
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        AstroPrimaryButton("Показать на карте неба", { showMap = true }, Modifier.fillMaxWidth().padding(top = 8.dp))
        if (!searching) {
            AstroSecondaryButton("Найти другие мои снимки", { searching = true }, Modifier.fillMaxWidth())
        } else if (searchError) {
            Text("Не удалось прочитать журнал", color = colors.error)
            AstroTextButton(onClick = { searching = false }) { Text("Вернуться") }
        } else if (photos == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else if (photos.isEmpty()) {
            Text("Других кадров пока нет", style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(top = 8.dp))
            Text("Откройте другую сессию и нажмите «Распознать объекты». Для старых серий повторите поиск один раз.",
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        } else {
            Text("Другие кадры · ${photos.size}", style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(top = 8.dp))
            LazyRow(Modifier.fillMaxWidth().testTag("photo-object-results"), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(photos, key = { it.key }) { match ->
                    FinderPhotoCard(match, onClick = {
                        val next = RelatedGallery(photos, match.key, marker.target)
                        if (onRelatedGallery != null) onRelatedGallery(next) else gallery = next
                    }, modifier = Modifier.width(150.dp))
                }
            }
        }
    }
}

@Composable
private fun ObjectValue(label: String, value: String, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun PhotoObjectMap(marker: PhotoMarker, onBack: () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { PlannerPlaceStore(context) }
    var place by remember { mutableStateOf(store.manualOverride()) }
    Dialog(onDismissRequest = onBack, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            val selected = place
            if (selected == null) {
                Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                    AstroTopBar("Место наблюдения", onBack = onBack, iconBack = true)
                    PlannerPlacePicker(store.savedPlace(), context.hasPlannerLocationPermission(), store) { choice, _ ->
                        place = choice
                    }
                }
            } else {
                SkyMapScreen(selected, plannerNow(), null, onBack = onBack, focus = marker)
            }
        }
    }
}
