package com.joe6355.astrophoto

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.joe6355.astrophoto.ui.theme.AstroColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

private val journalTargetsById = PlannerTarget.entries.associateBy { it.name }
private val journalFiguresByName = PlannerTarget.entries.filter { it.pattern != null }.associateBy { it.photoFigureLabel }
private val messierSearch = Regex("[mм]\\s*\\d+")

internal data class PhotoFigureEntry(val photo: ImageSourceReference, val figures: Set<String>,
    val targets: Set<PlannerTarget> = emptySet()) {
    val catalogueMatches get() = targets + figures.mapNotNull { journalFiguresByName[it] }
}

internal data class PhotoJournalMatch(val photo: ImageSourceReference, val sessionName: String?, val fromSeries: Boolean = false) {
    val key: String get() = photo.journalKey() ?: photo.displayName
}

private fun ImageSourceReference.journalKey() = relativePath?.let { it + displayName } ?: providerUri ?: legacyFilePath

internal fun photoFigureSessionFolder(photo: ImageSourceReference): String? {
    val path = normalizeMediaStoreRelativePath(photo.relativePath)
        ?: photo.legacyFilePath?.replace('\\', '/')?.substringBeforeLast('/')?.substringAfter("/Pictures/", "")
            ?.takeIf { it.isNotBlank() }?.let { "Pictures/$it" }
    val parts = path?.split('/') ?: return null
    if (parts.size < 3 || parts[0] !in setOf("Pictures", "DCIM") || parts[1] != "AstroPhoto") return null
    return parts[2].takeIf { it.isNotBlank() }
}

internal object PhotoFigureJournal {
    private val changes = MutableStateFlow(0L)
    val revision = changes.asStateFlow()

    private fun preferences(context: Context) = context.getSharedPreferences("astrophoto_photo_figures", Context.MODE_PRIVATE)

    fun record(context: Context, photo: ImageSourceReference, figures: Set<String>, targets: Set<PlannerTarget> = emptySet()) {
        val reference = resolve(context, photo) ?: return
        val key = reference.journalKey() ?: return
        val prefs = preferences(context)
        if (figures.isEmpty() && targets.isEmpty()) {
            if (prefs.contains(key)) {
                prefs.edit().remove(key).apply()
                changes.update { it + 1 }
            }
            return
        }
        val uri = reference.providerUri?.let(Uri::parse)
        if (uri != null && uri.authority != "media" && reference.legacyFilePath == null) {
            val resolver = context.contentResolver
            if (resolver.persistedUriPermissions.none { it.uri == uri && it.isReadPermission } &&
                runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isFailure) return
        }
        val json = JSONObject().apply {
            put("name", reference.displayName)
            put("path", reference.relativePath)
            put("uri", reference.providerUri)
            put("file", reference.legacyFilePath)
            put("figures", JSONArray(figures.sorted()))
            put("targets", JSONArray(targets.map { it.name }.sorted()))
        }.toString()
        if (prefs.getString(key, null) != json) {
            prefs.edit().putString(key, json).apply()
            changes.update { it + 1 }
        }
    }

    fun entries(context: Context): List<PhotoFigureEntry> = preferences(context).all.values.mapNotNull { value ->
        runCatching {
            val item = JSONObject(value as String)
            val names = item.getJSONArray("figures")
            val targets = item.optJSONArray("targets") ?: JSONArray()
            PhotoFigureEntry(ImageSourceReference(item.getString("name"),
                item.optString("path").takeIf(String::isNotBlank), item.optString("uri").takeIf(String::isNotBlank),
                item.optString("file").takeIf(String::isNotBlank)),
                (0 until names.length()).map { names.getString(it) }.toSet(),
                (0 until targets.length()).mapNotNull { journalTargetsById[targets.optString(it)] }.toSet())
        }.getOrNull()
    }

    suspend fun matches(context: Context, target: PlannerTarget, sessions: List<SessionSummary>,
                        indexed: List<PhotoFigureEntry>? = null): List<PhotoJournalMatch> = withContext(Dispatchers.IO) {
        val byFolder = sessions.associateBy { it.folderName }
        val measured = (indexed ?: entries(context)).asSequence().filter { target in it.catalogueMatches }
            .mapNotNull { resolve(context, it.photo) }.map { photo ->
                val folder = photoFigureSessionFolder(photo)
                PhotoJournalMatch(photo, byFolder[folder]?.sessionName ?: folder)
            }.toList()
        val repository = SessionFramesRepository(context)
        val tagged = sessions.filter { it.lightFrames > 0 && it.skyTarget == target }.flatMap { session ->
            repository.loadFrames(session).filter { it.category == SessionFrameCategory.LIGHTS_JPEG }.map { frame ->
                val photo = imageSourceReference(frame.fileName, frame.displayPath, null, frame.contentUri, frame.filePath)
                PhotoJournalMatch(photo, session.sessionName, fromSeries = true)
            }
        }
        (measured + tagged).distinctBy { it.key }.sortedWith(compareBy({ it.photo.displayName }, { it.key }))
    }

    fun resolve(context: Context, photo: ImageSourceReference): ImageSourceReference? {
        val uri = photo.providerUri?.let(Uri::parse)
        val documentPath = uri?.takeIf { it.authority == "com.android.externalstorage.documents" }?.let {
            runCatching { DocumentsContract.getDocumentId(it) }.getOrNull()?.removePrefix("primary:")
                ?.takeIf { path -> !path.contains(':') && path.contains('/') && path.split('/').none { part -> part == ".." } }
        }
        val base = photo.copy(relativePath = photo.relativePath ?: documentPath?.substringBeforeLast('/')?.plus('/'))
        val mediaUri = if (Build.VERSION.SDK_INT >= 29 && uri != null && DocumentsContract.isDocumentUri(context, uri)) {
            runCatching { MediaStore.getMediaUri(context, uri) }.getOrNull()
        } else null
        val resolver = ProcessedImageSourceResolver(context)
        val resolved = mediaUri?.let { resolver.resolve(base.copy(providerUri = it.toString())) } ?: resolver.resolve(base)
        return when (resolved) {
            is ResolvedImageSource.Provider -> base.copy(
                displayName = resolved.record.displayName.ifBlank { base.displayName },
                relativePath = normalizeMediaStoreRelativePath(resolved.record.relativePath) ?: base.relativePath,
                providerUri = resolved.record.uri
            )
            is ResolvedImageSource.LegacyFile -> base.copy(legacyFilePath = resolved.absolutePath, providerUri = null)
            null -> null
        }
    }
}

@Composable
internal fun PhotoFigureJournalDialog(sessions: List<SessionSummary>?, onOpen: (ImageSourceReference, PlannerTarget) -> Unit,
    initialTarget: PlannerTarget? = null, onDismiss: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val revision by PhotoFigureJournal.revision.collectAsState()
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val selected = initialTarget ?: chosen?.let(journalTargetsById::get)
    val entries by produceState<List<PhotoFigureEntry>?>(null, revision) {
        value = withContext(Dispatchers.IO) { PhotoFigureJournal.entries(context) }
    }
    val sessionsByTarget = remember(sessions) { sessions.orEmpty().filter { it.lightFrames > 0 }.groupBy { it.skyTarget } }
    val matches by produceState<List<PhotoJournalMatch>?>(null, entries, selected, sessions) {
        value = null
        val selection = selected ?: return@produceState
        val indexed = entries ?: return@produceState
        if (sessions == null) return@produceState
        value = PhotoFigureJournal.matches(context, selection, sessions, indexed)
    }
    val available = remember(entries, sessionsByTarget) {
        entries.orEmpty().flatMap { it.catalogueMatches }.toSet() + sessionsByTarget.keys.filterNotNull()
    }
    val targets = remember(query, available) {
        val trimmed = query.trim().lowercase(Locale.ROOT)
        val filter = if (trimmed.matches(messierSearch)) trimmed.filterNot(Char::isWhitespace).replace('м', 'm') else trimmed
        PlannerTarget.entries.filter { it.label.contains(filter, ignoreCase = true) ||
            it.photoFigureLabel.contains(filter, ignoreCase = true) }.sortedWith(
            compareByDescending<PlannerTarget> { it.name.equals(filter, ignoreCase = true) }
                .thenByDescending { it in available }.thenBy { it.photoFigureLabel }
        )
    }
    val dismiss = { if (initialTarget != null || chosen == null) onDismiss() else chosen = null }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(AstroColors.Background).safeDrawingPadding().padding(16.dp)) {
            TextButton(onClick = dismiss) { Text("Назад") }
            Text(selected?.photoFigureLabel ?: "Объекты на фото", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(12.dp))
            if (selected == null) OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().testTag("photo-journal-search"),
                singleLine = true, label = { Text("Название объекта или M38") })
            when {
                entries == null || selected != null && matches == null -> CircularProgressIndicator()
                selected == null && targets.isEmpty() -> Text("Объект не найден")
                selected != null && matches.orEmpty().isEmpty() -> Text(if (selected.body == null)
                    "Кадров пока нет. Откройте JPEG и нажмите «Звёзды»." else
                    "Кадров пока нет. Здесь появятся кадры серий, снятых с этой целью на карте неба.")
                else -> LazyColumn {
                    if (selected == null) items(targets, key = { it.name }) { target ->
                        TextButton(onClick = { chosen = target.name }, modifier = Modifier.fillMaxWidth()) {
                            Text(target.photoFigureLabel)
                        }
                    } else items(matches.orEmpty(), key = { it.key }) { match ->
                        TextButton(onClick = { onOpen(match.photo, selected) }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                Text(match.photo.displayName)
                                Text(match.sessionName ?: "Вне сессии", style = MaterialTheme.typography.bodySmall)
                                if (match.fromSeries) Text("Цель съёмки", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}
