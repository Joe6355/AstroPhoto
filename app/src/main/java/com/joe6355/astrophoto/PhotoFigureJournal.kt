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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalFocusManager
import com.joe6355.astrophoto.ui.AstroChevron
import com.joe6355.astrophoto.ui.AstroTextButton
import com.joe6355.astrophoto.ui.AstroTopBar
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

internal fun journalSearchTerm(query: String): String {
    val trimmed = query.trim().lowercase(Locale.ROOT)
    return if (trimmed.matches(messierSearch)) trimmed.filterNot(Char::isWhitespace).replace('м', 'm') else trimmed
}

internal fun PlannerTarget.matchesJournalTerm(term: String): Boolean {
    val messier = when (this) {
        PlannerTarget.ANDROMEDA -> "M31"
        PlannerTarget.ORION -> "M42"
        PlannerTarget.PLEIADES -> "M45"
        else -> null
    }
    return label.contains(term, true) || photoFigureLabel.contains(term, true) || messier?.equals(term, true) == true
}

internal data class PhotoFigureEntry(val photo: ImageSourceReference, val figures: Set<String>,
    val targets: Set<PlannerTarget> = emptySet(), val starIndices: List<Int> = emptyList(),
    val confirmed: Set<PlannerTarget> = emptySet()) {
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
    // Positions refer to the pinned HYG 4.1 catalogue in brightness order.
    private const val STAR_INDEX = "hyg41"
    private const val CONFIRMED = "confirmedDeepSky"
    private val changes = MutableStateFlow(0L)
    val revision = changes.asStateFlow()

    private fun preferences(context: Context) = context.getSharedPreferences("astrophoto_photo_figures", Context.MODE_PRIVATE)

    fun isIndexed(context: Context, resolvedPhoto: ImageSourceReference): Boolean {
        val key = resolvedPhoto.journalKey() ?: return false
        val json = preferences(context).getString(key, null) ?: return false
        return runCatching { JSONObject(json).has(STAR_INDEX) }.getOrDefault(false)
    }

    fun recordRecognition(context: Context, photo: ImageSourceReference, solution: PhotoStarSolution): PhotoIndexResult {
        val figures = solution.figures.mapTo(mutableSetOf()) { it.name }
        val targets = solution.namedStars + solution.objects.map { it.target }
        val indices = solution.labels.map { it.catalogueIndex }
        if (figures.isEmpty() && targets.isEmpty() && indices.isEmpty()) return PhotoIndexResult.NO_OBJECTS
        return if (record(context, photo, figures, targets, indices)) PhotoIndexResult.INDEXED else PhotoIndexResult.UNAVAILABLE
    }

    fun record(context: Context, photo: ImageSourceReference, figures: Set<String>, targets: Set<PlannerTarget> = emptySet(),
               starIndices: List<Int> = emptyList()): Boolean {
        val reference = resolve(context, photo) ?: return false
        val key = reference.journalKey() ?: return false
        val prefs = preferences(context)
        if (figures.isEmpty() && targets.isEmpty() && starIndices.isEmpty()) {
            if (prefs.contains(key)) {
                prefs.edit().remove(key).apply()
                changes.update { it + 1 }
            }
            return false
        }
        val uri = reference.providerUri?.let(Uri::parse)
        if (uri != null && uri.authority != "media" && reference.legacyFilePath == null) {
            val resolver = context.contentResolver
            if (resolver.persistedUriPermissions.none { it.uri == uri && it.isReadPermission } &&
                runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isFailure) return false
        }
        return saveEntry(context, key, reference, figures, targets, starIndices)
    }

    @Synchronized
    private fun saveEntry(context: Context, key: String, reference: ImageSourceReference, figures: Set<String>,
                          targets: Set<PlannerTarget>, starIndices: List<Int>): Boolean {
        val prefs = preferences(context)
        val old = prefs.getString(key, null)
        val kept = old?.let { runCatching { JSONObject(it).targetSet(CONFIRMED) }.getOrNull() }
            .orEmpty().filter { it.isDeepSky && it in targets }
        val json = JSONObject().apply {
            put("name", reference.displayName)
            put("path", reference.relativePath)
            put("uri", reference.providerUri)
            put("file", reference.legacyFilePath)
            put("figures", JSONArray(figures.sorted()))
            put("targets", JSONArray(targets.map { it.name }.sorted()))
            put(STAR_INDEX, JSONArray(starIndices.sorted()))
            if (kept.isNotEmpty()) put(CONFIRMED, JSONArray(kept.map { it.name }.sorted()))
        }.toString()
        if (old != json) {
            prefs.edit().putString(key, json).apply()
            changes.update { it + 1 }
        }
        return true
    }

    private fun JSONObject.targetSet(field: String): Set<PlannerTarget> {
        val array = optJSONArray(field) ?: return emptySet()
        return (0 until array.length()).mapNotNull { journalTargetsById[array.optString(it)] }.toSet()
    }

    // Keep visual confirmations on the indexed source, separate from computed sky positions.
    @Synchronized
    fun confirm(context: Context, indexedPhoto: ImageSourceReference, target: PlannerTarget, visible: Boolean): Boolean {
        if (!target.isDeepSky) return false
        val key = indexedPhoto.journalKey() ?: return false
        val prefs = preferences(context)
        val item = prefs.getString(key, null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return false
        if (target !in item.targetSet("targets")) return false
        val confirmed = item.targetSet(CONFIRMED)
        val updated = if (visible) confirmed + target else confirmed - target
        if (updated.isEmpty()) item.remove(CONFIRMED)
        else item.put(CONFIRMED, JSONArray(updated.map { it.name }.sorted()))
        prefs.edit().putString(key, item.toString()).apply()
        changes.update { it + 1 }
        return true
    }

    fun entries(context: Context, requiredStar: Int? = null, includeStars: Boolean = false): List<PhotoFigureEntry> {
        return preferences(context).all.values.mapNotNull { value ->
            parseEntry(value, requiredStar, includeStars)
        }
    }

    private fun parseEntry(value: Any?, requiredStar: Int?, includeStars: Boolean): PhotoFigureEntry? =
        runCatching {
            val item = JSONObject(value as String)
            if (requiredStar != null) {
                val stars = item.optJSONArray(STAR_INDEX) ?: return@runCatching null
                if ((0 until stars.length()).none { stars.optInt(it, -1) == requiredStar }) return@runCatching null
            }
            val names = item.getJSONArray("figures")
            val indices = if (includeStars) item.optJSONArray(STAR_INDEX) else null
            PhotoFigureEntry(ImageSourceReference(item.getString("name"),
                item.optString("path").takeIf(String::isNotBlank), item.optString("uri").takeIf(String::isNotBlank),
                item.optString("file").takeIf(String::isNotBlank)),
                (0 until names.length()).map { names.getString(it) }.toSet(),
                item.targetSet("targets"), indices?.let { values ->
                    List(values.length()) { values.optInt(it, -1) }.filter { it >= 0 }
                }.orEmpty(), item.targetSet(CONFIRMED))
        }.getOrNull()

    private fun recognised(context: Context, indexed: List<PhotoFigureEntry>, target: PlannerTarget?,
                           sessions: List<SessionSummary>): List<PhotoJournalMatch> {
        val byFolder = sessions.associateBy { it.folderName }
        return indexed.asSequence().filter { target == null || target in it.catalogueMatches }
            .mapNotNull { resolve(context, it.photo) }.map { photo ->
                val folder = photoFigureSessionFolder(photo)
                PhotoJournalMatch(photo, byFolder[folder]?.sessionName ?: folder)
            }.toList()
    }

    suspend fun otherPhotos(context: Context, marker: PhotoMarker, current: ImageSourceReference,
                            sessions: List<SessionSummary>): List<PhotoJournalMatch> = withContext(Dispatchers.IO) {
        val reference = resolve(context, current) ?: current
        // Earlier journal entries already identify planner targets. A shooting intention alone
        // is not evidence that the object was in the frame.
        val index = (marker as? PhotoStarLabel)?.takeIf { it.target == null }?.catalogueIndex
        recognised(context, entries(context, index), marker.target, sessions)
            .filterNot { it.key == reference.journalKey() ||
                reference.providerUri != null && it.photo.providerUri == reference.providerUri ||
                reference.legacyFilePath != null && it.photo.legacyFilePath == reference.legacyFilePath }
            .distinctBy { it.key }.sortedByDescending { it.photo.displayName }
    }

    suspend fun matches(context: Context, target: PlannerTarget, sessions: List<SessionSummary>,
                        indexed: List<PhotoFigureEntry>? = null): List<PhotoJournalMatch> = withContext(Dispatchers.IO) {
        val measured = recognised(context, indexed ?: entries(context), target, sessions)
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

internal enum class JournalCategory(val plural: String, val singular: String, val symbol: String) {
    FIGURES("Созвездия и астеризмы", "Созвездие или астеризм", "✧"),
    STARS("Звёзды", "Звезда", "✦"),
    GALAXIES("Галактики", "Галактика", "◎"),
    CLUSTERS("Скопления", "Скопление", "⁙"),
    NEBULAE("Туманности", "Туманность", "☁︎"),
    SOLAR_SYSTEM("Солнечная система", "Солнечная система", "☾")
}

internal val PlannerTarget.journalCategory: JournalCategory get() = when (deepSkyKind) {
    DeepSkyKind.GALAXY -> JournalCategory.GALAXIES
    DeepSkyKind.CLUSTER -> JournalCategory.CLUSTERS
    DeepSkyKind.NEBULA -> JournalCategory.NEBULAE
    null -> when {
        pattern != null -> JournalCategory.FIGURES
        body != null -> JournalCategory.SOLAR_SYSTEM
        else -> JournalCategory.STARS
    }
}

@Composable
internal fun PhotoFigureJournalDialog(sessions: List<SessionSummary>?, onOpen: (ImageSourceReference, PlannerTarget) -> Unit,
    initialTarget: PlannerTarget? = null, onDismiss: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val revision by PhotoFigureJournal.revision.collectAsState()
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf<JournalCategory?>(null) }
    var onlyAvailable by rememberSaveable { mutableStateOf(false) }
    var pickingType by remember { mutableStateOf(false) }
    val catalogScroll = rememberLazyListState()
    LaunchedEffect(query, category, onlyAvailable) { catalogScroll.scrollToItem(0) }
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
    val targets = remember(query, available, category, onlyAvailable) {
        val filter = journalSearchTerm(query)
        PlannerTarget.entries.filter { target ->
            (category == null || target.journalCategory == category) && (!onlyAvailable || target in available) &&
                target.matchesJournalTerm(filter)
        }.sortedWith(
            compareByDescending<PlannerTarget> { it.name.equals(filter, ignoreCase = true) }
                .thenByDescending { it in available }.thenBy { it.photoFigureLabel }
        )
    }
    val dismiss = { if (initialTarget != null || chosen == null) onDismiss() else chosen = null }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val focus = LocalFocusManager.current
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface).safeDrawingPadding().imePadding()) {
            AstroTopBar(selected?.photoFigureLabel ?: "Объекты на фото", onBack = dismiss, iconBack = true)
            Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
                if (selected == null) {
                    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().testTag("photo-journal-search"),
                        singleLine = true, shape = MaterialTheme.shapes.large, label = { Text("Название объекта или M38") },
                        trailingIcon = if (query.isBlank()) null else ({ AstroTextButton(onClick = { query = "" }) { Text("Очистить") } }))
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box {
                            AssistChip(onClick = { focus.clearFocus(); pickingType = true },
                                label = { Text(category?.plural ?: "Все типы") }, trailingIcon = { AstroChevron(angle = 90f) })
                            DropdownMenu(pickingType, { pickingType = false }) {
                                DropdownMenuItem(text = { Text("Все типы") }, onClick = { category = null; pickingType = false })
                                JournalCategory.entries.forEach { type ->
                                    DropdownMenuItem(text = { Text(type.plural) }, onClick = { category = type; pickingType = false })
                                }
                            }
                        }
                        FilterChip(onlyAvailable, { focus.clearFocus(); onlyAvailable = !onlyAvailable },
                            label = { Text("С кадрами") })
                    }
                }
                when {
                    entries == null || sessions == null || selected != null && matches == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    selected == null && targets.isEmpty() -> {
                        Text("По этим фильтрам ничего не найдено", Modifier.padding(top = 24.dp))
                        AstroTextButton(onClick = { query = ""; category = null; onlyAvailable = false }) { Text("Сбросить фильтры") }
                    }
                    selected != null && matches.orEmpty().isEmpty() -> Text(if (selected.body == null)
                        "Кадров пока нет. Откройте JPEG и нажмите «Звёзды»." else
                        "Кадров пока нет. Здесь появятся кадры серий, снятых с этой целью на карте неба.")
                    selected == null -> LazyColumn(state = catalogScroll, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(targets, key = { it.name }) { target ->
                            val type = target.journalCategory
                            Surface(onClick = { focus.clearFocus(); chosen = target.name }, shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.48f)) {
                                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer) {
                                        Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) {
                                            Text(type.symbol, style = MaterialTheme.typography.titleLarge)
                                        }
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text(target.photoFigureLabel, style = MaterialTheme.typography.titleMedium)
                                        Text(if (target in available) type.singular + " · Есть кадры" else type.singular,
                                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    AstroChevron()
                                }
                            }
                        }
                    }
                    else -> LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(matches.orEmpty(), key = { it.key }) { match ->
                            Surface(onClick = { onOpen(match.photo, selected) }, shape = MaterialTheme.shapes.medium,
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.48f)) {
                                Column(Modifier.fillMaxWidth().padding(14.dp)) {
                                    Text(match.photo.displayName, style = MaterialTheme.typography.titleSmall)
                                    Text(match.sessionName ?: "Вне сессии", style = MaterialTheme.typography.bodySmall)
                                    if (match.fromSeries) Text("Цель съёмки", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
