package com.joe6355.astrophoto

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.joe6355.astrophoto.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class CollectionFrame(val entry: PhotoFigureEntry, val match: PhotoJournalMatch)

internal data class CollectedObject(
    val id: String, val label: String, val target: PlannerTarget?, val frames: List<CollectionFrame>
) {
    val type = target?.journalCategory ?: JournalCategory.STARS
    // A projected centre alone isn't evidence that the object itself is visible.
    fun confirmed(frame: CollectionFrame) = target?.isDeepSky != true || target in frame.entry.confirmed
    val count = frames.count(::confirmed)
}

internal fun collectObjects(
    frames: List<CollectionFrame>, names: Map<Int, String>, stars: List<StarRay>
): List<CollectedObject> {
    val targets = mutableMapOf<PlannerTarget, MutableList<CollectionFrame>>()
    val extra = mutableMapOf<Int, MutableList<CollectionFrame>>()
    val identified = mutableMapOf<Int, PlannerTarget?>()
    for (frame in frames.distinctBy { it.match.key }.sortedByDescending { it.match.photo.displayName }) {
        val matched = frame.entry.catalogueMatches.filterTo(mutableSetOf()) { it.body == null }
        for (index in frame.entry.starIndices.distinct()) {
            if (index !in names || index !in stars.indices) continue
            // The same star may occur under a translated planner name and a HYG index.
            if (index !in identified) identified[index] = stars[index].catalogueTarget()
            val target = identified[index]
            if (target != null) matched.add(target)
            else extra.getOrPut(index) { mutableListOf() }.add(frame)
        }
        for (target in matched) targets.getOrPut(target) { mutableListOf() }.add(frame)
    }
    return (targets.map { (target, matches) ->
        CollectedObject(target.name, target.photoFigureLabel, target, matches)
    } + extra.map { (index, matches) ->
        CollectedObject("hyg-$index", names.getValue(index), null, matches)
    }).sortedWith(compareBy<CollectedObject> { it.label.startsWith("HIP ") }
        .thenBy { it.count == 0 }.thenByDescending { it.count }.thenBy { it.label })
}

private suspend fun loadCollection(context: Context, sessions: List<SessionSummary>,
    stars: Lazy<Pair<Map<Int, String>, List<StarRay>>>) = withContext(Dispatchers.IO) {
    val folders = sessions.associateBy { it.folderName }
    val frames = PhotoFigureJournal.entries(context, includeStars = true).mapNotNull { entry ->
        ensureActive()
        val resolved = try { PhotoFigureJournal.resolve(context, entry.photo) }
            catch (_: SecurityException) { null } ?: return@mapNotNull null
        val folder = photoFigureSessionFolder(resolved)
        CollectionFrame(entry, PhotoJournalMatch(resolved, folders[folder]?.sessionName ?: folder))
    }
    if (frames.none { it.entry.starIndices.isNotEmpty() }) return@withContext collectObjects(frames, emptyMap(), emptyList())
    val (names, directions) = stars.value
    collectObjects(frames, names, directions)
}

@Composable
internal fun SkyCollectionDialog(sessions: List<SessionSummary>, onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val stars = remember(context) {
        lazy {
            val directions = StarAlignmentCatalogue.read(context.assets.open(StarAlignmentCatalogue.ASSET)).equatorial
            photoStarNames(context.assets) to directions
        }
    }
    val revision by PhotoFigureJournal.revision.collectAsState()
    var retry by remember { mutableIntStateOf(0) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf<JournalCategory?>(null) }
    var error by remember { mutableStateOf(false) }
    val objects by produceState<List<CollectedObject>?>(null, sessions, revision, retry) {
        error = false
        try { value = loadCollection(context, sessions, stars) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { error = true }
    }
    val catalogue = objects.orEmpty()
    val selectedObject = remember(catalogue, selected) { catalogue.find { it.id == selected } }
    val scroll = rememberLazyListState()
    LaunchedEffect(query, category) { scroll.scrollToItem(0) }
    val back = { if (selectedObject == null) onDismiss() else selected = null }
    Dialog(onDismissRequest = back, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 12.dp)) {
                AstroTopBar(selectedObject?.label ?: "Моя коллекция", onBack = back, iconBack = true)
                when {
                    error -> {
                        Text("Не удалось открыть журнал")
                        AstroTextButton("Повторить", { retry++ })
                    }
                    objects == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    selectedObject != null -> CollectionFrames(selectedObject)
                    catalogue.isEmpty() -> {
                        Text("Здесь появятся объекты с ваших снимков", style = MaterialTheme.typography.titleMedium)
                        Text("В альбоме нажмите «Распознать объекты» или откройте JPEG и включите «Звёзды». " +
                            "Одного выбора цели на карте недостаточно.", Modifier.padding(top = 8.dp))
                    }
                    else -> {
                        val collected = remember(catalogue) { catalogue.count { it.count > 0 } }
                        val pending = catalogue.size - collected
                        val groups = remember(catalogue) {
                            catalogue.groupingBy { it.type }.eachCount().entries.sortedBy { it.key.ordinal }
                        }
                        val filtered = remember(query, category, catalogue) {
                            val term = journalSearchTerm(query)
                            catalogue.filter { obj -> (category == null || obj.type == category) &&
                                (obj.target?.matchesJournalTerm(term) ?: obj.label.contains(term, true)) }
                        }
                        LazyColumn(Modifier.fillMaxWidth().weight(1f).testTag("collection-list"), state = scroll,
                            verticalArrangement = Arrangement.spacedBy(7.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
                            item("summary") {
                                Text("В коллекции · $collected", style = MaterialTheme.typography.headlineSmall,
                                    color = MaterialTheme.colorScheme.primary, modifier = Modifier.testTag("collection-count"))
                                if (pending > 0) Text("Ещё $pending по координатам. Откройте объект и проверьте снимок.",
                                    style = MaterialTheme.typography.bodyMedium)
                            }
                            item("search") {
                                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().testTag("collection-search"),
                                    singleLine = true, label = { Text("Название, M82 или HIP") },
                                    trailingIcon = if (query.isBlank()) null else ({ AstroTextButton("Очистить", { query = "" }) }))
                            }
                            item("filters") {
                                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                    FilterChip(category == null, { category = null }, { Text("Все") })
                                    groups.forEach { (type, count) ->
                                        FilterChip(category == type, { category = if (category == type) null else type },
                                            { Text("${type.plural} · $count") })
                                    }
                                }
                            }
                            if (filtered.isEmpty()) item { Text("По этим фильтрам ничего не найдено") }
                            items(filtered, key = { it.id }) { obj ->
                                Surface(onClick = { selected = obj.id }, modifier = Modifier.testTag("collection-${obj.id}"),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .46f), shape = MaterialTheme.shapes.large) {
                                    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        Surface(shape = MaterialTheme.shapes.medium, color = if (obj.count > 0)
                                            MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface) {
                                            Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                                                Text(obj.type.symbol, style = MaterialTheme.typography.titleLarge)
                                            }
                                        }
                                        Column(Modifier.weight(1f)) {
                                            Text(obj.label, style = MaterialTheme.typography.titleMedium)
                                            val status = if (obj.count == 0) "Проверить кадры" else "Кадров · ${obj.count}"
                                            Text("${obj.type.singular}  ·  $status", style = MaterialTheme.typography.bodySmall)
                                        }
                                        AstroChevron()
                                    }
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
private fun CollectionFrames(obj: CollectedObject) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var gallery by remember { mutableStateOf<RelatedGallery?>(null) }
    var saveFailed by remember { mutableStateOf(false) }
    val deep = obj.target?.takeIf { it.isDeepSky }
    val photos = remember(obj) { obj.frames.map { it.match } }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
        item {
            Text("${obj.type.singular}  ·  Кадров в коллекции ${obj.count}", style = MaterialTheme.typography.titleMedium)
            if (deep != null) Text("На снимке отмечены координаты объекта. Увеличьте фото и отметьте только те кадры, " +
                "где его действительно видно.", style = MaterialTheme.typography.bodyMedium)
            if (saveFailed) Text("Не удалось сохранить отметку", color = MaterialTheme.colorScheme.error)
        }
        items(obj.frames, key = { it.match.key }) { frame ->
            Column {
                FinderPhotoCard(frame.match, onClick = {
                    gallery = RelatedGallery(photos, frame.match.key, obj.target)
                }, modifier = Modifier.fillMaxWidth())
                if (deep != null) {
                    val checked = obj.confirmed(frame)
                    FilterChip(checked, onClick = {
                        scope.launch {
                            saveFailed = !withContext(Dispatchers.IO) {
                                PhotoFigureJournal.confirm(context, frame.entry.photo, deep, !checked)
                            }
                        }
                    }, label = { Text(if (checked) "✓ В коллекции · убрать отметку" else "Вижу объект · добавить") })
                }
            }
        }
    }
    gallery?.let { current ->
        key(current) {
            SavedPhotoGallery(current.photos, current.initialKey, current.target, onSelection = {},
                onRelatedGallery = { gallery = it }, onDismiss = { gallery = null })
        }
    }
}
