package com.joe6355.astrophoto

import androidx.activity.compose.BackHandler
import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.net.toUri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import com.joe6355.astrophoto.ui.AstroChevron
import com.joe6355.astrophoto.ui.AstroTextButton
import com.joe6355.astrophoto.ui.AstroTopBar
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import com.joe6355.astrophoto.ui.AstroEmptyState
import com.joe6355.astrophoto.ui.AstroLoadingState
import com.joe6355.astrophoto.ui.AstroScaffold
import com.joe6355.astrophoto.ui.AstroSecondaryButton
import com.joe6355.astrophoto.ui.AstroSpacing
import com.joe6355.astrophoto.ui.AstroTabRow
import com.joe6355.astrophoto.ui.AstroTestTags
import com.joe6355.astrophoto.ui.AstroPagerButton
import com.joe6355.astrophoto.ui.screenEntrance
import com.joe6355.astrophoto.ui.theme.AstroColors
import com.joe6355.astrophoto.ui.theme.statusColor
import com.joe6355.astrophoto.ui.theme.warning
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class SessionFrameCategory(val title: String) {
    LIGHTS_JPEG("Lights JPEG"),
    CROPPED_JPEG("Cropped"),
    DARKS_JPEG("Darks JPEG")
}

data class SessionFrame(
    val key: String,
    val fileName: String,
    val category: SessionFrameCategory,
    val sizeBytes: Long,
    val createdAtMillis: Long,
    val displayPath: String,
    val contentUri: String?,
    val filePath: String?,
    val originalKey: String? = null
) {
    val isJpeg: Boolean
        get() = category == SessionFrameCategory.LIGHTS_JPEG ||
            category == SessionFrameCategory.DARKS_JPEG ||
            category == SessionFrameCategory.CROPPED_JPEG

    val markKey: String
        get() = originalKey ?: key
}

data class FrameMarks(
    val bad: Set<String> = emptySet(),
    val favorite: Set<String> = emptySet(),
    val autoBad: Set<String> = emptySet()
) {
    fun toggleBad(key: String): FrameMarks =
        if (key in bad) {
            copy(bad = bad - key, autoBad = autoBad - key)
        } else {
            copy(
                bad = bad + key,
                favorite = favorite - key,
                autoBad = autoBad - key
            )
        }

    fun toggleFavorite(key: String): FrameMarks =
        if (key in favorite) {
            copy(favorite = favorite - key)
        } else {
            copy(
                favorite = favorite + key,
                bad = bad - key,
                autoBad = autoBad - key
            )
        }
}

class SessionFramesRepository(private val context: Context) {
    suspend fun loadFrames(session: SessionSummary): List<SessionFrame> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    loadMediaStoreFrames(session)
                } else {
                    loadFileFrames(session)
                }
            }.getOrDefault(emptyList())
        }

    suspend fun loadCover(session: SessionSummary, maxSize: Int): Bitmap? = withContext(Dispatchers.IO) {
        val frame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            session.coverImageId?.let { id ->
                val uri = ContentUris.withAppendedId(processedImagesCollection(), id)
                loadContentThumbnail(uri, maxSize)?.let { return@withContext it }
            }
            // Media may have changed since the list was read. Keep the folder lookup as fallback.
            runCatching { loadMediaStoreFrames(session, coverOnly = true).firstOrNull() }.getOrNull()
        } else {
            loadFrames(session).firstOrNull { it.category == SessionFrameCategory.LIGHTS_JPEG }
        }
        frame?.let { loadPreview(it, maxSize) }
    }

    suspend fun loadPreview(frame: SessionFrame, maxSize: Int): Bitmap? =
        withContext(Dispatchers.IO) {
            if (!frame.isJpeg) return@withContext null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                frame.contentUri != null
            ) {
                loadContentThumbnail(frame.contentUri.toUri(), maxSize)
            } else {
                frame.filePath?.let { decodeSampledBitmap(it, maxSize) }
            }
        }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private fun loadContentThumbnail(uri: Uri, maxSize: Int): Bitmap? = runCatching {
        context.contentResolver.loadThumbnail(uri, Size(maxSize, maxSize), null)
    }.getOrNull()

    private fun loadMediaStoreFrames(session: SessionSummary, coverOnly: Boolean = false): List<SessionFrame> {
        val resolver = context.contentResolver
        val collection = processedImagesCollection()
        val basePath =
            "${Environment.DIRECTORY_PICTURES}/AstroPhoto/${session.folderName}/"
        val frames = mutableListOf<SessionFrame>()

        resolver.query(
            collection,
            arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.RELATIVE_PATH,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.DATE_ADDED
            ),
            "${MediaStore.Images.Media.RELATIVE_PATH} LIKE ?",
            arrayOf("$basePath%"),
            "${MediaStore.Images.Media.DATE_ADDED} ASC"
        )?.use { cursor ->
            val idIndex = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameIndex = cursor.getColumnIndexOrThrow(
                MediaStore.Images.Media.DISPLAY_NAME
            )
            val pathIndex = cursor.getColumnIndexOrThrow(
                MediaStore.Images.Media.RELATIVE_PATH
            )
            val sizeIndex = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            val dateIndex = cursor.getColumnIndexOrThrow(
                MediaStore.Images.Media.DATE_ADDED
            )

            while (cursor.moveToNext()) {
                val path = cursor.getString(pathIndex).orEmpty()
                if (!path.startsWith(basePath)) continue
                val category = frameCategory(path) ?: continue
                if (coverOnly && category != SessionFrameCategory.LIGHTS_JPEG) continue
                val name = cursor.getString(nameIndex).orEmpty()
                if (name.isBlank()) continue
                if (category == SessionFrameCategory.CROPPED_JPEG && !name.isJpegFileName()) continue
                val relative = "${path.removePrefix(basePath)}$name"
                val uri = ContentUris.withAppendedId(collection, cursor.getLong(idIndex))
                frames += SessionFrame(
                    key = relative,
                    fileName = name,
                    category = category,
                    sizeBytes = cursor.getLong(sizeIndex).coerceAtLeast(0L),
                    createdAtMillis = cursor.getLong(dateIndex).coerceAtLeast(0L) * 1_000L,
                    displayPath = "Pictures/AstroPhoto/${session.folderName}/$relative",
                    contentUri = uri.toString(),
                    filePath = null
                )
                if (coverOnly) break
            }
        }
        return frames
    }

    @Suppress("DEPRECATION")
    private fun loadFileFrames(session: SessionSummary): List<SessionFrame> {
        val pictures = Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_PICTURES
        )
        val root = File(pictures, "AstroPhoto/${session.folderName}")
        if (!root.exists()) return emptyList()

        return root.walkTopDown()
            .filter { it.isFile }
            .mapNotNull { file ->
                val relative = file.relativeTo(root).path.replace('\\', '/')
                val category = frameCategory(relative) ?: return@mapNotNull null
                if (category == SessionFrameCategory.CROPPED_JPEG && !file.name.isJpegFileName()) {
                    return@mapNotNull null
                }
                SessionFrame(
                    key = relative,
                    fileName = file.name,
                    category = category,
                    sizeBytes = file.length(),
                    createdAtMillis = file.lastModified(),
                    displayPath = file.absolutePath,
                    contentUri = null,
                    filePath = file.absolutePath
                )
            }
            .toList()
    }

    private fun frameCategory(path: String): SessionFrameCategory? {
        val normalized = path.replace('\\', '/')
        return when {
            normalized.contains("Lights/Cropped") -> SessionFrameCategory.CROPPED_JPEG
            normalized.contains("Lights/JPEG") -> SessionFrameCategory.LIGHTS_JPEG
            normalized.contains("Darks/JPEG") -> SessionFrameCategory.DARKS_JPEG
            else -> null
        }
    }

    private fun decodeSampledBitmap(path: String, maxSize: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        var sampleSize = 1
        while (bounds.outWidth / sampleSize > maxSize ||
            bounds.outHeight / sampleSize > maxSize
        ) {
            sampleSize *= 2
        }
        return BitmapFactory.decodeFile(
            path,
            BitmapFactory.Options().apply { inSampleSize = sampleSize }
        )
    }
}

internal fun String.isJpegFileName(): Boolean {
    val extension = substringAfterLast('.', "").lowercase(Locale.US)
    return extension == "jpg" || extension == "jpeg"
}

class FrameMarksStore(private val context: Context) {
    private val files = SessionSidecarFiles(File(context.filesDir, "frame-marks"), "json", ::readLegacyContent)

    suspend fun loadOrCreate(session: SessionSummary): FrameMarks =
        withContext(Dispatchers.IO) {
            runCatching {
                val content = readContent(session)
                if (content == null) {
                    val empty = FrameMarks()
                    saveInternal(session, empty)
                    empty
                } else {
                    parse(content)
                }
            }.getOrDefault(FrameMarks())
        }

    suspend fun save(session: SessionSummary, marks: FrameMarks): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching { saveInternal(session, marks) }
        }

    internal fun prepareRename(oldFolder: String, newFolder: String) {
        if (oldFolder != newFolder) files.prepareRename(oldFolder, newFolder)
    }

    internal fun delete(folder: String): Boolean = files.delete(folder)

    internal fun readForExport(session: SessionSummary): String? = readContent(session)

    private fun parse(content: String): FrameMarks = runCatching {
        val json = JSONObject(content)
        val bad = json.optJSONArray("bad").toStringSet()
        FrameMarks(
            bad = bad,
            favorite = json.optJSONArray("favorite").toStringSet() - bad,
            autoBad = json.optJSONArray("autoBad").toStringSet().intersect(bad)
        )
    }.getOrDefault(FrameMarks())

    private fun encode(marks: FrameMarks): String = JSONObject().apply {
        put("bad", JSONArray(marks.bad.sorted()))
        put("favorite", JSONArray((marks.favorite - marks.bad).sorted()))
        put("autoBad", JSONArray(marks.autoBad.intersect(marks.bad).sorted()))
    }.toString(2)

    private fun readContent(session: SessionSummary): String? = files.read(session.folderName)

    private fun saveInternal(session: SessionSummary, marks: FrameMarks) {
        files.write(session.folderName, encode(marks))
    }

    private fun readLegacyContent(folder: String): String? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val uri = findMediaStoreUri(folder) ?: return@runCatching null
            context.contentResolver.openInputStream(uri)
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
        } else {
            legacyFile(folder).takeIf { it.isFile }?.readText(Charsets.UTF_8)
        }
    }.getOrNull()

    private fun findMediaStoreUri(folder: String): Uri? {
        val resolver = context.contentResolver
        val collection = MediaStore.Files.getContentUri("external")
        val relativePath =
            "${Environment.DIRECTORY_PICTURES}/AstroPhoto/$folder/"
        return resolver.query(
            collection,
            arrayOf(MediaStore.Files.FileColumns._ID),
            "${MediaStore.Files.FileColumns.DISPLAY_NAME}=? AND " +
                "${MediaStore.Files.FileColumns.RELATIVE_PATH}=?",
            arrayOf("frame_marks.json", relativePath),
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                ContentUris.withAppendedId(collection, cursor.getLong(0))
            } else {
                null
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun legacyFile(folder: String): File {
        val pictures = Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_PICTURES
        )
        return File(
            pictures,
            "AstroPhoto/$folder/frame_marks.json"
        )
    }

    private fun JSONArray?.toStringSet(): Set<String> {
        if (this == null) return emptySet()
        return buildSet {
            for (index in 0 until length()) {
                optString(index).takeIf { it.isNotBlank() }?.let(::add)
            }
        }
    }
}

// A fast fling must not queue a thumbnail decode for every card the user passes.
private val coverSlots = Semaphore(2)

/** The bounded preview loader is shared by home and session cards. */
@Composable
internal fun SessionCover(session: SessionSummary, modifier: Modifier = Modifier, maxSize: Int = 640,
                          cache: LruCache<SessionSummary, Bitmap>? = null) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val repository = remember(context) { SessionFramesRepository(context.applicationContext) }
    var thumbnail by remember(session, maxSize, cache) { mutableStateOf(cache?.get(session)) }
    LaunchedEffect(session, maxSize, cache) {
        if (thumbnail == null && session.lightsJpeg > 0) {
            thumbnail = coverSlots.withPermit { repository.loadCover(session, maxSize) }
            thumbnail?.let { cache?.put(session, it) }
        }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
        val bitmap = thumbnail
        if (bitmap != null) {
            Image(bitmap.asImageBitmap(), contentDescription = "Кадр съёмки ${session.sessionName}",
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            Icon(
                painter = painterResource(R.drawable.ic_session_placeholder),
                contentDescription = "Обложка не загружена",
                modifier = Modifier.size(32.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun SessionFramesScreen(
    session: SessionSummary,
    initialFrameKey: String? = null,
    onBack: () -> Unit
) {
    val framesListState = rememberLazyListState()
    BackHandler(onBack = onBack)
    val context = androidx.compose.ui.platform.LocalContext.current
    val repository = remember { SessionFramesRepository(context.applicationContext) }
    val cropsRepository = remember { CroppedFramesRepository(context.applicationContext) }
    val marksStore = remember { FrameMarksStore(context.applicationContext) }
    val coroutineScope = rememberCoroutineScope()
    var frames by remember { mutableStateOf<List<SessionFrame>>(emptyList()) }
    var marks by remember { mutableStateOf(FrameMarks()) }
    var savingMarks by remember { mutableStateOf(false) }
    var markSaveError by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    var selectedCategory by remember { mutableStateOf(SessionFrameCategory.LIGHTS_JPEG) }
    var selectedFrame by remember { mutableStateOf<SessionFrame?>(null) }
    var openedFromAlbum by remember { mutableStateOf(initialFrameKey != null) }
    var cropManifest by remember { mutableStateOf(CropManifest()) }
    var cropOriginal by remember { mutableStateOf<SessionFrame?>(null) }
    var cropMessage by remember { mutableStateOf<String?>(null) }
    var showingAutoSelection by remember { mutableStateOf(false) }
    var refreshKey by remember { androidx.compose.runtime.mutableIntStateOf(0) }

    LaunchedEffect(session.folderName, refreshKey) {
        loading = true
        frames = repository.loadFrames(session)
        cropManifest = cropsRepository.loadManifest(session)
        marks = marksStore.loadOrCreate(session)
        val existingKeys = frames.mapTo(mutableSetOf()) { it.key }
        marks = FrameMarks(
            bad = marks.bad.intersect(existingKeys),
            favorite = marks.favorite.intersect(existingKeys),
            autoBad = marks.autoBad.intersect(existingKeys)
        )
        if (frames.none { it.category == selectedCategory }) {
            frames.firstOrNull()?.let { selectedCategory = it.category }
        }
        if (openedFromAlbum && refreshKey == 0) {
            selectedFrame = frames.firstOrNull { it.key == initialFrameKey }
            if (selectedFrame == null) {
                openedFromAlbum = false
                cropMessage = "Кадр больше недоступен"
            }
        }
        loading = false
    }

    if (showingAutoSelection) {
        JpegAutoSelectionScreen(
            session = session,
            onBack = { showingAutoSelection = false },
            onApplied = {
                showingAutoSelection = false
                refreshKey++
            }
        )
        return
    }

    fun updateMarks(updated: FrameMarks) {
        if (savingMarks) return
        savingMarks = true
        markSaveError = null
        coroutineScope.launch {
            try {
                marksStore.save(session, updated)
                    .onSuccess { marks = updated }
                    .onFailure { markSaveError = "Не удалось сохранить отметку. Повтори попытку." }
            } finally {
                savingMarks = false
            }
        }
    }

    val cropRecords = cropsRepository.records(cropManifest, frames)
    val originalLights = frames.filter { it.category == SessionFrameCategory.LIGHTS_JPEG }
    val originalsByKey = originalLights.associateBy { it.key }
    val visibleFrames = if (selectedCategory == SessionFrameCategory.CROPPED_JPEG) {
        cropRecords.map { it.frame }
    } else {
        frames.filter { it.category == selectedCategory }
    }

    fun categoryCount(category: SessionFrameCategory): Int =
        if (category == SessionFrameCategory.CROPPED_JPEG) {
            cropRecords.size
        } else {
            frames.count { it.category == category }
        }
    val availableCategories = SessionFrameCategory.entries.filter {
        categoryCount(it) > 0
    }

    if (openedFromAlbum && loading) AstroLoadingState(message = "Открываем кадр…", modifier = Modifier.fillMaxSize())
    if (!openedFromAlbum) AstroScaffold(title = "Кадры сессии", modifier = Modifier.screenEntrance("frames"), onBack = onBack) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = AstroSpacing.Lg)
        ) {
        AstroSecondaryButton(
            text = "Автоотбор JPEG",
            onClick = { showingAutoSelection = true },
            enabled = !loading && !savingMarks,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = AstroSpacing.Sm)
        )
        if (availableCategories.isNotEmpty()) {
            AstroTabRow(
                tabs = availableCategories,
                selected = selectedCategory,
                label = { "${it.title} (${categoryCount(it)})" },
                onSelected = { selectedCategory = it }
            )
        }
        cropMessage?.let {
            Text(
                it,
                modifier = Modifier.padding(top = AstroSpacing.Sm),
                color = MaterialTheme.colorScheme.warning,
                style = MaterialTheme.typography.bodySmall
            )
        }
        markSaveError?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = AstroSpacing.Sm))
        }

        when {
            loading -> {
                AstroLoadingState(
                    message = "Загружаем кадры…",
                    modifier = Modifier.weight(1f)
                )
            }
            visibleFrames.isEmpty() -> {
                AstroEmptyState(
                    title = "Кадров нет",
                    message = "В выбранной категории пока нет файлов",
                    modifier = Modifier.weight(1f)
                )
            }
            else -> {
                LazyColumn(
                    state = framesListState,
                    modifier = Modifier.fillMaxSize().testTag("session-frames-list"),
                    contentPadding = PaddingValues(top = 10.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(visibleFrames, key = { it.key }) { frame ->
                        val cropEntry = if (frame.category == SessionFrameCategory.CROPPED_JPEG) {
                            cropManifest.entries.firstOrNull { it.croppedFileName == frame.fileName }
                        } else {
                            cropManifest.find(frame.key)
                        }
                        val original = cropEntry?.let { originalsByKey[it.originalKey] }
                            ?: frame.takeIf { it.category == SessionFrameCategory.LIGHTS_JPEG }
                        SessionFrameCard(
                            frame = frame,
                            marks = marks,
                            markingEnabled = !savingMarks,
                            repository = repository,
                            cropEntry = cropEntry,
                            onClick = { selectedFrame = frame },
                            onToggleBad = { updateMarks(marks.toggleBad(frame.markKey)) },
                            onToggleFavorite = {
                                updateMarks(marks.toggleFavorite(frame.markKey))
                            },
                            onCrop = { original?.let { cropOriginal = it } },
                            onDeleteCrop = {
                                cropEntry?.let { entry ->
                                    coroutineScope.launch {
                                        cropsRepository.deleteCrop(session, entry)
                                            .onSuccess {
                                                cropMessage = "Обрезка удалена; оригинал сохранён"
                                                refreshKey++
                                            }
                                            .onFailure { cropMessage = it.message }
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
        }
    }

    selectedFrame?.let { initial ->
        val categoryFrames = remember(frames, initial.category) { frames.filter { it.category == initial.category } }
        val index = categoryFrames.indexOfFirst { it.key == initial.key }
        if (index < 0) return@let
        val pager = rememberPagerState(initialPage = index) { categoryFrames.size }
        val frame = categoryFrames[pager.currentPage]
        val cropEntry = if (frame.category == SessionFrameCategory.CROPPED_JPEG) {
            cropManifest.entries.firstOrNull { it.croppedFileName == frame.fileName }
        } else {
            cropManifest.find(frame.key)
        }
        val cropSource = cropEntry?.let { originalsByKey[it.originalKey] }
            ?: frame.takeIf { it.category == SessionFrameCategory.LIGHTS_JPEG }
        FrameViewerDialog(
            frames = categoryFrames,
            pager = pager,
            marks = marks,
            markingEnabled = !savingMarks && !pager.isScrollInProgress,
            markSaveError = markSaveError,
            cropEntry = cropEntry,
            onToggleBad = { updateMarks(marks.toggleBad(frame.markKey)) },
            onToggleFavorite = { updateMarks(marks.toggleFavorite(frame.markKey)) },
            onCrop = {
                openedFromAlbum = false
                selectedFrame = null
                cropSource?.let { cropOriginal = it }
            },
            onDeleteCrop = {
                cropEntry?.let { entry ->
                    coroutineScope.launch {
                        cropsRepository.deleteCrop(session, entry)
                            .onSuccess {
                                cropMessage = "Обрезка удалена; оригинал сохранён"
                                openedFromAlbum = false
                                selectedFrame = null
                                refreshKey++
                            }
                            .onFailure { cropMessage = it.message ?: "Не удалось удалить обрезку" }
                    }
                }
            },
            onDismiss = { if (openedFromAlbum) onBack() else selectedFrame = null }
        )
    }

    cropOriginal?.let { original ->
        CropEditorDialog(
            session = session,
            original = original,
            originals = originalLights,
            repository = cropsRepository,
            initialRect = cropManifest.find(original.key)?.normalizedRect ?: NormalizedCropRect.Full,
            onSaved = { message ->
                cropMessage = message
                cropOriginal = null
                refreshKey++
            },
            onDismiss = { cropOriginal = null }
        )
    }
}

@Composable
private fun SessionFrameCard(
    frame: SessionFrame,
    marks: FrameMarks,
    markingEnabled: Boolean,
    repository: SessionFramesRepository,
    cropEntry: CropManifestEntry?,
    onClick: () -> Unit,
    onToggleBad: () -> Unit,
    onToggleFavorite: () -> Unit,
    onCrop: () -> Unit,
    onDeleteCrop: () -> Unit
) {
    var thumbnail by remember(frame.key) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(frame.key) {
        if (frame.isJpeg) thumbnail = repository.loadPreview(frame, 320)
    }
    val status = frameStatus(frame, marks)

    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onClick)
        ) {
            if (frame.isJpeg) {
                Box(
                    modifier = Modifier
                        .width(88.dp)
                        .height(88.dp)
                        .background(Color.Black),
                    contentAlignment = Alignment.Center
                ) {
                    thumbnail?.let {
                        Image(
                            bitmap = it.asImageBitmap(),
                            contentDescription = frame.fileName,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } ?: CircularProgressIndicator()
                }
            }
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = if (frame.isJpeg) 12.dp else 0.dp)
            ) {
                Text(
                    text = frame.fileName,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    "${formatFrameSize(frame.sizeBytes)} • ${
                        formatFrameDate(frame.createdAtMillis)
                    }",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    text = status.first,
                    modifier = Modifier.padding(top = 4.dp),
                    color = MaterialTheme.colorScheme.statusColor(status.second)
                )
            }
        }
        val canCrop = frame.category == SessionFrameCategory.LIGHTS_JPEG ||
            frame.category == SessionFrameCategory.CROPPED_JPEG
        FrameActionRow(
            bad = frame.markKey in marks.bad,
            favorite = frame.markKey in marks.favorite,
            markingEnabled = markingEnabled,
            canCrop = canCrop,
            cropExists = cropEntry != null,
            onToggleBad = onToggleBad,
            onToggleFavorite = onToggleFavorite,
            onCrop = onCrop,
            modifier = Modifier.padding(top = 4.dp)
        )
        if (cropEntry != null) {
            AstroTextButton(
                onClick = onDeleteCrop,
                contentPadding = PaddingValues(horizontal = 2.dp)
            ) {
                Text("Удалить обрезку", maxLines = 1, softWrap = false)
            }
        }
        }
    }
}

@Composable
fun FrameActionRow(
    bad: Boolean,
    favorite: Boolean,
    canCrop: Boolean,
    cropExists: Boolean,
    onToggleBad: () -> Unit,
    onToggleFavorite: () -> Unit,
    onCrop: () -> Unit,
    modifier: Modifier = Modifier,
    markingEnabled: Boolean = true
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .testTag(AstroTestTags.FrameActionRow),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        AstroTextButton(
            onClick = onToggleBad,
            enabled = markingEnabled,
            contentPadding = PaddingValues(horizontal = 2.dp),
            modifier = Modifier
                .weight(1f)
                .testTag(AstroTestTags.FrameBadAction)
                .semantics { selected = bad }
        ) {
            Text(
                if (bad) "Брак ✓" else "Брак",
                maxLines = 1,
                softWrap = false,
                color = if (bad) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.labelSmall
            )
        }
        AstroTextButton(
            onClick = onToggleFavorite,
            enabled = markingEnabled,
            contentPadding = PaddingValues(horizontal = 2.dp),
            modifier = Modifier
                .weight(1.45f)
                .testTag(AstroTestTags.FrameFavoriteAction)
                .semantics { selected = favorite }
        ) {
            Text(
                if (favorite) "Избранное ✓" else "Избранное",
                maxLines = 1,
                softWrap = false,
                color = if (favorite) MaterialTheme.colorScheme.warning else MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.labelSmall
            )
        }
        if (canCrop) {
            AstroTextButton(
                onClick = onCrop,
                contentPadding = PaddingValues(horizontal = 2.dp),
                modifier = Modifier
                    .weight(1.35f)
                    .testTag(AstroTestTags.FrameCropAction)
            ) {
                Text(
                    if (cropExists) "Заново" else "Обрезать",
                    maxLines = 1,
                    softWrap = false,
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }
    }
}

@Composable
private fun FrameViewerDialog(
    frames: List<SessionFrame>,
    pager: PagerState,
    marks: FrameMarks,
    markingEnabled: Boolean,
    markSaveError: String?,
    cropEntry: CropManifestEntry?,
    onToggleBad: () -> Unit,
    onToggleFavorite: () -> Unit,
    onCrop: () -> Unit,
    onDeleteCrop: () -> Unit,
    onDismiss: () -> Unit
) {
    val frame = frames[pager.currentPage]
    val status = frameStatus(frame, marks)
    val layers = rememberPhotoLayers(frames, null)
    val exposure = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
                .safeDrawingPadding()
        ) {
            val title = frameDisplayTitle(frame.fileName)
            var marksOpen by remember(frame) { mutableStateOf(false) }
            AstroTopBar(title, onBack = onDismiss, iconBack = true) {
                Box {
                    AssistChip(onClick = { marksOpen = true }, enabled = markingEnabled,
                        label = { Text(status.first) },
                        leadingIcon = { Box(Modifier.size(8.dp).background(
                            if (frame.markKey in marks.bad || frame.markKey in marks.autoBad) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.primary, androidx.compose.foundation.shape.CircleShape)) },
                        trailingIcon = { AstroChevron(angle = if (marksOpen) -90f else 90f) })
                    DropdownMenu(expanded = marksOpen, onDismissRequest = { marksOpen = false }) {
                        DropdownMenuItem(text = { Text(if (frame.markKey in marks.bad) "Снять брак" else "Брак") },
                            onClick = { marksOpen = false; onToggleBad() })
                        DropdownMenuItem(text = { Text(if (frame.markKey in marks.favorite) "Снять избранное" else "Избранное") },
                            onClick = { marksOpen = false; onToggleFavorite() })
                    }
                }
            }
            if (title != frame.fileName) Text(frame.fileName, Modifier.padding(horizontal = 18.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            markSaveError?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }

            HorizontalPager(state = pager, key = { frames[it].key },
                modifier = Modifier.fillMaxWidth().weight(1f).padding(vertical = 12.dp).testTag("session-frame-pager")) { page ->
                val item = frames[page]
                PhotoViewer(
                    source = imageSourceReference(item.fileName, item.displayPath, null, item.contentUri, item.filePath),
                    annotateStars = item.category == SessionFrameCategory.LIGHTS_JPEG,
                    modifier = Modifier.fillMaxSize(), state = remember(item) { PhotoViewState(exposure) },
                    layers = layers, inPager = frames.size > 1, activePage = page == pager.settledPage
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    AstroPagerButton(pager, forward = false)
                    if (frame.category == SessionFrameCategory.LIGHTS_JPEG || frame.category == SessionFrameCategory.CROPPED_JPEG) {
                        var cropMenu by remember(frame) { mutableStateOf(false) }
                        Box {
                            AstroTextButton(enabled = markingEnabled, onClick = { if (cropEntry == null) onCrop() else cropMenu = true }) { Text("Обрезать") }
                            DropdownMenu(cropMenu, { cropMenu = false }) {
                                DropdownMenuItem(text = { Text("Обрезать заново") }, onClick = { cropMenu = false; onCrop() })
                                DropdownMenuItem(text = { Text("Удалить обрезку") }, onClick = { cropMenu = false; onDeleteCrop() })
                            }
                        }
                    }
                    Text("${pager.currentPage + 1} / ${frames.size}", style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.testTag("session-frame-position"))
                    AstroPagerButton(pager, forward = true)
                }
            }
        }
    }
}

private fun frameStatus(frame: SessionFrame, marks: FrameMarks): Pair<String, Color> =
    when (frame.markKey) {
        in marks.autoBad -> "Брак (авто)" to AstroColors.Error
        in marks.bad -> "Брак" to AstroColors.Error
        in marks.favorite -> "Избранный" to AstroColors.Warning
        else -> "Нормальный" to AstroColors.Success
    }

private fun formatFrameSize(bytes: Long): String = when {
    bytes >= 1_048_576L -> String.format(
        Locale.getDefault(),
        "%.1f МБ",
        bytes / 1_048_576.0
    )
    bytes >= 1_024L -> String.format(
        Locale.getDefault(),
        "%.1f КБ",
        bytes / 1_024.0
    )
    else -> "$bytes Б"
}

private fun formatFrameDate(timestamp: Long): String =
    if (timestamp <= 0L) {
        "дата неизвестна"
    } else {
        SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault())
            .format(Date(timestamp))
    }
