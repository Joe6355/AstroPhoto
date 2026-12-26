package com.joe6355.astrophoto

import androidx.activity.compose.BackHandler
import android.content.ClipData
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.core.net.toUri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.IconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.joe6355.astrophoto.processing.jpeg.v2.diagnostics.processingReportFileName
import com.joe6355.astrophoto.processing.jpeg.v2.diagnostics.AppSpecificProcessingReportStore
import com.joe6355.astrophoto.ui.AstroEmptyState
import com.joe6355.astrophoto.ui.AstroErrorState
import com.joe6355.astrophoto.ui.AstroLoadingState
import com.joe6355.astrophoto.ui.AstroPrimaryButton
import com.joe6355.astrophoto.ui.AstroScaffold
import com.joe6355.astrophoto.ui.AstroSecondaryButton
import com.joe6355.astrophoto.ui.AstroSpacing
import com.joe6355.astrophoto.ui.AstroTestTags
import com.joe6355.astrophoto.ui.AstroTextButton
import com.joe6355.astrophoto.ui.screenEntrance
import com.joe6355.astrophoto.ui.theme.statusSurface
import com.joe6355.astrophoto.ui.theme.warning

enum class ProcessedResultType(val title: String) {
    STACK("Обычный stack"),
    DARK_STACK("Dark stack"),
    ALIGNED_STACK("Aligned stack"),
    DARK_ALIGNED_STACK("Dark + aligned stack"),
    MASTER_DARK("Master dark"),
    MEDIAN_STACK("Median stack"),
    MEDIAN_ALIGNED_STACK("Median + aligned stack"),
    SIGMA_STACK("Sigma clipping"),
    SIGMA_ALIGNED_STACK("Sigma + aligned"),
    DEEP_SKY("Чистое небо"),
    DEEP_SKY_ALIGNED("Чистое небо + alignment"),
    URBAN_SKY("Город / окно"),
    URBAN_SKY_STRONG("Город / окно — сильная обработка"),
    MAX_STARS("Максимум звёзд"),
    RECOVERED_STARS("Восстановление звёзд"),
    ENHANCED("Enhanced"),
    BACKGROUND_REMOVED("Удаление засветки"),
    STARS_ONLY_PREVIEW("Превью звёзд"),
    EDITED("Отредактировано"),
    UNKNOWN("Неизвестный результат"),
    EXPERIMENTAL_STARS("Experimental Stars"),
    STAR_TRAILS("Звёздные треки")
}

internal fun processedResultTypeForFileName(fileName: String): ProcessedResultType =
    if (
        fileName.endsWith(".png", ignoreCase = true) ||
        fileName.endsWith(".jpeg", ignoreCase = true)
    ) {
        processedResultTypeForFileName("${fileName.substringBeforeLast('.')}.jpg")
    } else when {
        fileName.startsWith("StarTrails_") && fileName.endsWith(".jpg", ignoreCase = true) ->
            ProcessedResultType.STAR_TRAILS
        fileName.startsWith("StackedDarkAligned_") &&
            fileName.endsWith(".jpg", ignoreCase = true) ->
            ProcessedResultType.DARK_ALIGNED_STACK
        fileName.startsWith("StackedAligned_") &&
            fileName.endsWith(".jpg", ignoreCase = true) ->
            ProcessedResultType.ALIGNED_STACK
        fileName.startsWith("StackedDark_") &&
            fileName.endsWith(".jpg", ignoreCase = true) ->
            ProcessedResultType.DARK_STACK
        fileName.startsWith("Stacked_") &&
            fileName.endsWith(".jpg", ignoreCase = true) ->
            ProcessedResultType.STACK
        fileName.startsWith("MasterDark_") &&
            fileName.endsWith(".jpg", ignoreCase = true) ->
            ProcessedResultType.MASTER_DARK
        fileName.startsWith("MedianAligned_") &&
            fileName.endsWith(".jpg", ignoreCase = true) ->
            ProcessedResultType.MEDIAN_ALIGNED_STACK
        fileName.startsWith("Median_") &&
            fileName.endsWith(".jpg", ignoreCase = true) ->
            ProcessedResultType.MEDIAN_STACK
        fileName.startsWith("SigmaAligned_") &&
            fileName.endsWith(".jpg", ignoreCase = true) ->
            ProcessedResultType.SIGMA_ALIGNED_STACK
        fileName.startsWith("Sigma_") &&
            fileName.endsWith(".jpg", ignoreCase = true) ->
            ProcessedResultType.SIGMA_STACK
        fileName.startsWith("DeepSkyAligned_") &&
            fileName.endsWith(".jpg", ignoreCase = true) ->
            ProcessedResultType.DEEP_SKY_ALIGNED
        fileName.startsWith("DeepSky_") &&
            fileName.endsWith(".jpg", ignoreCase = true) ->
            ProcessedResultType.DEEP_SKY
        fileName.startsWith("UrbanSkyStrong_") &&
            fileName.endsWith(".jpg", ignoreCase = true) ->
            ProcessedResultType.URBAN_SKY_STRONG
        fileName.startsWith("UrbanSky_") &&
            fileName.endsWith(".jpg", ignoreCase = true) ->
            ProcessedResultType.URBAN_SKY
        fileName.startsWith("MaxStars_") &&
            fileName.endsWith(".jpg", ignoreCase = true) ->
            ProcessedResultType.MAX_STARS
        fileName.startsWith("ExperimentalStars_") &&
            fileName.endsWith(".jpg", ignoreCase = true) ->
            ProcessedResultType.EXPERIMENTAL_STARS
        fileName.startsWith("RecoveredStars_") &&
            fileName.endsWith(".jpg", ignoreCase = true) ->
            ProcessedResultType.RECOVERED_STARS
        fileName.startsWith("Enhanced_") &&
            fileName.endsWith(".jpg", ignoreCase = true) ->
            ProcessedResultType.ENHANCED
        fileName.startsWith("BackgroundRemoved_") &&
            fileName.endsWith(".jpg", ignoreCase = true) ->
            ProcessedResultType.BACKGROUND_REMOVED
        fileName.startsWith("StarsOnlyPreview_") &&
            fileName.endsWith(".jpg", ignoreCase = true) ->
            ProcessedResultType.STARS_ONLY_PREVIEW
        fileName.startsWith("Edited_") &&
            fileName.endsWith(".jpg", ignoreCase = true) ->
            ProcessedResultType.EDITED
        else -> ProcessedResultType.UNKNOWN
    }

data class ProcessedResult(
    val key: String,
    val fileName: String,
    val type: ProcessedResultType,
    val createdAtMillis: Long,
    val sizeBytes: Long,
    val displayPath: String,
    val contentUri: String?,
    val filePath: String?,
    val relativePath: String? = null,
    val isReadable: Boolean = true,
    val errorMessage: String? = null
)

internal val processedResultDisplayOrder: Comparator<ProcessedResult> =
    compareByDescending<ProcessedResult> { it.createdAtMillis }
        .thenBy { it.fileName }
        .thenBy { it.key }

internal fun sortProcessedResultsForDisplay(
    results: Iterable<ProcessedResult>
): List<ProcessedResult> = results.sortedWith(processedResultDisplayOrder)

internal fun findProcessedResultForEditor(
    results: Iterable<ProcessedResult>,
    fileName: String
): ProcessedResult? = results.firstOrNull { result ->
    result.fileName.equals(fileName, ignoreCase = true)
}

private data class ProcessedRenameResult(
    val fileName: String,
    val metadataUpdated: Boolean
)

internal data class ComparisonImage(
    val label: String,
    val displayPath: String,
    val contentUri: String?,
    val filePath: String?,
    val relativePath: String?
)



internal fun processedImageExtension(fileName: String): String? =
    fileName.substringAfterLast('.', missingDelimiterValue = "")
        .lowercase(Locale.US)
        .takeIf { it == "jpg" || it == "jpeg" || it == "png" }

internal fun hasSupportedProcessedImageExtension(fileName: String): Boolean =
    processedImageExtension(fileName) != null

internal fun processedImageMimeType(fileName: String): String =
    if (processedImageExtension(fileName) == "png") "image/png" else "image/jpeg"

internal fun isSupportedProcessedImageFile(
    fileName: String,
    mimeType: String?
): Boolean {
    val extension = processedImageExtension(fileName) ?: return false
    if (mimeType.isNullOrBlank()) return true
    return when (extension) {
        "png" -> mimeType.equals("image/png", ignoreCase = true)
        else -> mimeType.equals("image/jpeg", ignoreCase = true)
    }
}

private const val LOAD_PROCESSED_THUMBNAILS = true
private const val RESULT_PROCESSING_MESSAGE =
    "Идёт обработка сессии. Дождитесь завершения, чтобы изменять или отправлять результаты."

private class ProcessedResultsRepository(private val context: Context) {
    private val imageLoader = SafeImageLoader(context)

    suspend fun loadResults(session: SessionSummary): List<ProcessedResult> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    loadMediaStoreResults(session)
                } else {
                    loadLegacyResults(session)
                }
            }.onFailure { error ->
                Log.e(
                    "AstroPhotoResults",
                    "Failed to load processed results: ${error.message}",
                    error
                )
            }.getOrDefault(emptyList())
        }

    suspend fun deleteResult(
        session: SessionSummary,
        result: ProcessedResult
    ): Result<Boolean> = withContext(Dispatchers.IO) {
        guardedSessionOperation(session.folderName) {
            val deleted = if (result.contentUri != null) {
                require(
                    mediaStoreResultBelongsToSession(
                        result.contentUri.toUri(),
                        session
                    )
                ) {
                    "Файл не принадлежит Processed текущей сессии"
                }
                context.contentResolver.delete(
                    result.contentUri.toUri(),
                    null,
                    null
                ) > 0
            } else {
                result.filePath?.let(::File)?.let { file ->
                    require(legacyResultBelongsToSession(file, session)) {
                        "Файл не принадлежит Processed текущей сессии"
                    }
                    !file.exists() || file.delete()
                } == true
            }
            require(deleted) { "Файл уже удалён или недоступен" }
            runCatching {
                deletePairedProcessingReport(session, result)
            }.onFailure { error ->
                Log.w(
                    "AstroPhotoResults",
                    "Processed image was deleted, but its processing report could not be deleted",
                    error
                )
            }
            runCatching {
                appendDeletedResultInfo(session, result.fileName)
            }.isSuccess
        }
    }

    suspend fun renameResult(
        session: SessionSummary,
        result: ProcessedResult,
        requestedName: String
    ): Result<ProcessedRenameResult> = withContext(Dispatchers.IO) {
        guardedSessionOperation(session.folderName) {
            val extension = processedImageExtension(result.fileName)
                ?: error("Unsupported processed image format")
            val requestedBase = if (processedImageExtension(requestedName) != null) {
                requestedName.substringBeforeLast('.')
            } else {
                requestedName
            }
            val safeBase = sanitizeManagedName(requestedBase)
            require(safeBase.isNotBlank()) { "Имя файла не может быть пустым" }
            val newName = "$safeBase.$extension"
            require(!newName.equals(result.fileName, ignoreCase = true)) {
                "Новое имя совпадает с текущим"
            }
            if (result.contentUri != null) {
                require(
                    mediaStoreResultBelongsToSession(
                        result.contentUri.toUri(),
                        session
                    )
                ) {
                    "Файл не принадлежит Processed текущей сессии"
                }
                val path =
                    "${Environment.DIRECTORY_PICTURES}/AstroPhoto/" +
                        "${session.folderName}/Processed/"
                require(!mediaStoreResultExists(path, newName)) {
                    "Файл с таким именем уже существует"
                }
                val updated = context.contentResolver.update(
                    result.contentUri.toUri(),
                    ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, newName)
                    },
                    null,
                    null
                )
                require(updated == 1) { "Не удалось переименовать файл" }
            } else {
                val source = result.filePath?.let(::File)
                    ?: error("Файл недоступен")
                require(legacyResultBelongsToSession(source, session)) {
                    "Файл не принадлежит Processed текущей сессии"
                }
                val target = File(source.parentFile, newName)
                require(!target.exists()) { "Файл с таким именем уже существует" }
                require(source.exists() && source.renameTo(target)) {
                    "Не удалось переименовать файл"
                }
            }
            val metadataUpdated = runCatching {
                appendRenamedResultInfo(
                    session = session,
                    oldName = result.fileName,
                    newName = newName
                )
            }.isSuccess
            ProcessedRenameResult(newName, metadataUpdated)
        }
    }

    suspend fun loadPreview(
        result: ProcessedResult,
        maxSize: Int
    ): Bitmap? =
        when (val loaded = loadProcessedImage(result, maxSize)) {
            is ImageLoadResult.Success -> loaded.bitmap
            is ImageLoadResult.Error -> null
        }

    suspend fun loadProcessedImage(
        result: ProcessedResult,
        maxSize: Int = 3072
    ): ImageLoadResult {
        return imageLoader.loadBitmapForViewer(result.imageSource(), maxSize)
    }

    private fun loadMediaStoreResults(
        session: SessionSummary
    ): List<ProcessedResult> {
        val resolver = context.contentResolver
        val collection = processedImagesCollection()
        val relativePath = processedImageDestination(session.folderName).relativePath
        val results = mutableListOf<ProcessedResult>()

        resolver.query(
            collection,
            arrayOf(
                MediaStore.Images.Media._ID,
                MediaStore.Images.Media.DISPLAY_NAME,
                MediaStore.Images.Media.SIZE,
                MediaStore.Images.Media.DATE_ADDED,
                MediaStore.Images.Media.MIME_TYPE
            ),
            "${MediaStore.Images.Media.RELATIVE_PATH}=? AND " +
                "${MediaStore.Images.Media.IS_PENDING}=0",
            arrayOf(relativePath),
            "${MediaStore.Images.Media.DATE_ADDED} DESC, " +
                "${MediaStore.Images.Media.DISPLAY_NAME} ASC"
        )?.use { cursor ->
            val idIndex = cursor.getColumnIndexOrThrow(
                MediaStore.Images.Media._ID
            )
            val nameIndex = cursor.getColumnIndexOrThrow(
                MediaStore.Images.Media.DISPLAY_NAME
            )
            val sizeIndex = cursor.getColumnIndexOrThrow(
                MediaStore.Images.Media.SIZE
            )
            val dateIndex = cursor.getColumnIndexOrThrow(
                MediaStore.Images.Media.DATE_ADDED
            )
            val mimeIndex = cursor.getColumnIndexOrThrow(
                MediaStore.Images.Media.MIME_TYPE
            )

            while (cursor.moveToNext()) {
                val fileName = cursor.getString(nameIndex).orEmpty()
                val size = cursor.getLong(sizeIndex).coerceAtLeast(0L)
                val mimeType = cursor.getString(mimeIndex).orEmpty()
                val type = processedResultType(fileName)
                val uri = ContentUris.withAppendedId(
                    collection,
                    cursor.getLong(idIndex)
                )
                val readable = isSupportedProcessedImage(fileName, mimeType) &&
                    size > 0L
                results += ProcessedResult(
                    key = uri.toString(),
                    fileName = fileName,
                    type = type,
                    createdAtMillis =
                        cursor.getLong(dateIndex).coerceAtLeast(0L) * 1_000L,
                    sizeBytes = size,
                    displayPath =
                        "Pictures/AstroPhoto/${session.folderName}/" +
                            "Processed/$fileName",
                    contentUri = uri.toString(),
                    filePath = null,
                    relativePath = relativePath,
                    isReadable = readable,
                    errorMessage = processedFileProblem(fileName, mimeType, size)
                )
            }
        }
        return sortProcessedResultsForDisplay(results)
    }

    @Suppress("DEPRECATION")
    private fun loadLegacyResults(
        session: SessionSummary
    ): List<ProcessedResult> {
        val pictures = Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_PICTURES
        )
        val directory = File(
            pictures,
            "AstroPhoto/${session.folderName}/Processed"
        )
        return directory.listFiles()
            ?.asSequence()
            ?.filter { it.isFile }
            ?.map { file ->
                val type = processedResultType(file.name)
                val size = file.length().coerceAtLeast(0L)
                val readable = isSupportedProcessedImage(file.name, null) &&
                    size > 0L &&
                    file.canRead()
                ProcessedResult(
                    key = file.absolutePath,
                    fileName = file.name,
                    type = type,
                    createdAtMillis = file.lastModified(),
                    sizeBytes = size,
                    displayPath = file.absolutePath,
                    contentUri = null,
                    filePath = file.absolutePath,
                    relativePath = null,
                    isReadable = readable,
                    errorMessage = processedFileProblem(file.name, null, size)
                        ?: if (!file.canRead()) {
                            "Файл не удалось открыть"
                        } else {
                            null
                        }
                )
            }
            ?.toList()
            ?.let(::sortProcessedResultsForDisplay)
            .orEmpty()
    }

    private fun processedResultType(fileName: String): ProcessedResultType =
        processedResultTypeForFileName(fileName)

    private fun isSupportedProcessedImage(
        fileName: String,
        mimeType: String?
    ): Boolean = isSupportedProcessedImageFile(fileName, mimeType)

    private fun processedFileProblem(
        fileName: String,
        mimeType: String?,
        sizeBytes: Long
    ): String? = when {
        sizeBytes <= 0L -> "Файл не удалось открыть"
        !isSupportedProcessedImage(fileName, mimeType) ->
            "Файл не является поддерживаемым изображением"
        else -> null
    }

    private fun mediaStoreResultExists(path: String, name: String): Boolean =
        context.contentResolver.query(
            processedImagesCollection(),
            arrayOf(MediaStore.Images.Media.DISPLAY_NAME),
            "${MediaStore.Images.Media.RELATIVE_PATH}=?",
            arrayOf(path),
            null
        )?.use { cursor ->
            var exists = false
            while (cursor.moveToNext() && !exists) {
                exists = cursor.getString(0).equals(name, ignoreCase = true)
            }
            exists
        } == true

    private fun mediaStoreResultBelongsToSession(
        uri: Uri,
        session: SessionSummary
    ): Boolean {
        val expected =
            "${Environment.DIRECTORY_PICTURES}/AstroPhoto/" +
                "${session.folderName}/Processed/"
        return context.contentResolver.query(
            uri,
            arrayOf(MediaStore.Images.Media.RELATIVE_PATH),
            null,
            null,
            null
        )?.use { cursor ->
            cursor.moveToFirst() && cursor.getString(0) == expected
        } == true
    }

    private fun deletePairedProcessingReport(
        session: SessionSummary,
        result: ProcessedResult
    ) {
        AppSpecificProcessingReportStore(context).delete(session.folderName, result.fileName)
        val reportName = processingReportFileName(result.fileName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val collection = MediaStore.Files.getContentUri("external")
            val expectedPath =
                "${Environment.DIRECTORY_PICTURES}/AstroPhoto/" +
                    "${session.folderName}/Processed/"
            val reportUris = context.contentResolver.query(
                collection,
                arrayOf(MediaStore.Files.FileColumns._ID),
                "${MediaStore.Files.FileColumns.RELATIVE_PATH}=? AND " +
                    "${MediaStore.Files.FileColumns.DISPLAY_NAME}=?",
                arrayOf(expectedPath, reportName),
                null
            )?.use { cursor ->
                buildList {
                    while (cursor.moveToNext()) {
                        add(ContentUris.withAppendedId(collection, cursor.getLong(0)))
                    }
                }
            }.orEmpty()
            reportUris.forEach { uri ->
                context.contentResolver.delete(uri, null, null)
            }
            return
        }

        val imageFile = result.filePath?.let(::File) ?: return
        val reportFile = File(imageFile.parentFile ?: return, reportName)
        require(legacyResultBelongsToSession(reportFile, session)) {
            "Processing report does not belong to the current session"
        }
        if (reportFile.exists()) reportFile.delete()
    }

    @Suppress("DEPRECATION")
    private fun legacyResultBelongsToSession(
        file: File,
        session: SessionSummary
    ): Boolean {
        val pictures = Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_PICTURES
        )
        val expected = File(
            pictures,
            "AstroPhoto/${session.folderName}/Processed"
        ).canonicalFile
        return file.canonicalFile.parentFile == expected
    }

    private fun appendDeletedResultInfo(
        session: SessionSummary,
        fileName: String
    ) {
        val deletedAt = SimpleDateFormat(
            "yyyy-MM-dd HH:mm:ss",
            Locale.getDefault()
        ).format(Date())
        val block = buildString {
            appendLine()
            appendLine("deletedProcessedFile: $fileName")
            appendLine("deletedAt: $deletedAt")
        }
        appendProcessedInfo(session, block)
    }

    private fun appendProcessedInfo(session: SessionSummary, block: String) {
        SessionInfoStore(context).append(session, block)
    }
    private fun appendRenamedResultInfo(
        session: SessionSummary,
        oldName: String,
        newName: String
    ) {
        val renamedAt = SimpleDateFormat(
            "yyyy-MM-dd HH:mm:ss",
            Locale.getDefault()
        ).format(Date())
        appendProcessedInfo(
            session,
            buildString {
                appendLine()
                appendLine("renamedProcessedFileOld: $oldName")
                appendLine("renamedProcessedFileNew: $newName")
                appendLine("renamedProcessedAt: $renamedAt")
            }
        )
    }

    private fun missingImageSource(label: String): ImageLoadResult.Error {
        val technicalMessage = "No path or uri for $label"
        Log.e("AstroPhotoImageOpen", technicalMessage)
        return ImageLoadResult.Error(
            userTitle = "Файл не найден",
            userMessage = "Возможно, он был удалён.",
            technicalMessage = technicalMessage
        )
    }
}

@Composable
fun ProcessedResultsScreen(
    session: SessionSummary,
    onBack: () -> Unit,
    initialEditorFileName: String? = null
) {
    val resultsListState = rememberLazyListState()
    BackHandler(onBack = onBack)
    val context = androidx.compose.ui.platform.LocalContext.current
    val repository = remember {
        ProcessedResultsRepository(context.applicationContext)
    }
    val framesRepository = remember {
        SessionFramesRepository(context.applicationContext)
    }
    val coroutineScope = rememberCoroutineScope()
    var results by remember(session.folderName) {
        mutableStateOf<List<ProcessedResult>>(emptyList())
    }
    var lightFrames by remember(session.folderName) {
        mutableStateOf<List<SessionFrame>>(emptyList())
    }
    var loading by remember(session.folderName) { mutableStateOf(true) }
    var compareMode by remember { mutableStateOf(false) }
    var comparisonSelection by remember {
        mutableStateOf<List<ProcessedResult>>(emptyList())
    }
    var selectedResult by remember { mutableStateOf<ProcessedResult?>(null) }
    var editingResult by remember { mutableStateOf<ProcessedResult?>(null) }
    var pendingInitialEditorFileName by remember(
        session.folderName,
        initialEditorFileName
    ) {
        mutableStateOf(initialEditorFileName)
    }
    var pendingDelete by remember { mutableStateOf<ProcessedResult?>(null) }
    var pendingRename by remember { mutableStateOf<ProcessedResult?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var operationRunning by remember { mutableStateOf(false) }
    var operationStatus by remember { mutableStateOf<String?>(null) }
    val processingStates by SessionProcessingCoordinator.states.collectAsState()
    val processingRunning = processingStates[session.folderName]?.running == true
    val fileActionsEnabled = !processingRunning && !operationRunning
    fun allowFileAction(): Boolean {
        if (SessionProcessingCoordinator.isActive(session.folderName)) {
            operationStatus = RESULT_PROCESSING_MESSAGE
            return false
        }
        return !operationRunning
    }
    var loadError by remember(session.folderName) { mutableStateOf<String?>(null) }
    var refreshKey by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var comparison by remember {
        mutableStateOf<Pair<ComparisonImage, ComparisonImage>?>(null)
    }

    LaunchedEffect(session.folderName, refreshKey) {
        loading = true
        loadError = null
        runCatching {
            val loadedResults = repository.loadResults(session).toList()
            val loadedLights = runCatching {
                framesRepository.loadFrames(session)
                    .filter { it.category == SessionFrameCategory.LIGHTS_JPEG }
            }.onFailure { error ->
                Log.e(
                    "AstroPhotoResults",
                    "Failed to load lights for comparison: ${error.message}",
                    error
                )
            }.getOrDefault(emptyList())
            loadedResults to loadedLights
        }.onSuccess { loaded ->
            results = loaded.first
            lightFrames = loaded.second
            comparisonSelection = emptyList()
            pendingInitialEditorFileName?.takeUnless {
                SessionProcessingCoordinator.isActive(session.folderName)
            }?.let { requestedFileName ->
                editingResult = findProcessedResultForEditor(
                    loaded.first,
                    requestedFileName
                )
                pendingInitialEditorFileName = null
            }
        }.onFailure { error ->
            Log.e(
                "AstroPhotoResults",
                "Failed to open processed results screen: ${error.message}",
                error
            )
            results = emptyList()
            lightFrames = emptyList()
            loadError =
                "Не удалось открыть результаты. Один из файлов повреждён или не читается."
        }
        loading = false
    }

    val displayedResults = results.toList()

    editingResult?.let { result ->
        ProcessedImageEditorScreen(
            session = session,
            source = result,
            onBack = {
                editingResult = null
                refreshKey++
            },
            onSaved = { refreshKey++ }
        )
        return
    }

    AstroScaffold(title = "Результаты обработки", modifier = Modifier.screenEntrance("results"), onBack = onBack) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = AstroSpacing.Lg)
        ) {
        if (processingRunning) {
            Text(RESULT_PROCESSING_MESSAGE, modifier = Modifier.padding(top = 6.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        operationStatus?.let {
            Text(
                text = it,
                modifier = Modifier.padding(top = 6.dp),
                color = if (it.startsWith("Ошибка")) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.tertiary
                }
            )
        }

        if (displayedResults.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                AstroSecondaryButton(
                    text = if (compareMode) "Отменить сравнение" else "Сравнить",
                    onClick = {
                        compareMode = !compareMode
                        comparisonSelection = emptyList()
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                if (compareMode) {
                    AstroPrimaryButton(
                        onClick = {
                            if (comparisonSelection.size == 2) {
                                comparison =
                                    comparisonSelection[0].toComparisonImage() to
                                        comparisonSelection[1].toComparisonImage()
                            }
                        },
                        enabled = comparisonSelection.size == 2,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                    ) {
                        Text("Открыть (${comparisonSelection.size}/2)")
                    }
                }
            }
            if (compareMode) {
                Text(
                    text = "Выберите два результата",
                    modifier = Modifier.padding(top = 6.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        when {
            loading -> {
                AstroLoadingState(
                    message = "Загружаем результаты…",
                    modifier = Modifier.weight(1f)
                )
            }
            loadError != null -> {
                AstroErrorState(
                    title = "Не удалось открыть результаты",
                    message = loadError.orEmpty(),
                    modifier = Modifier.weight(1f),
                    action = {
                        AstroSecondaryButton(
                            text = "Повторить",
                            onClick = { refreshKey++ }
                        )
                    }
                )
            }
            displayedResults.isEmpty() -> {
                AstroEmptyState(
                    title = "Результатов пока нет",
                    message = "Запустите обработку кадров этой сессии",
                    modifier = Modifier.weight(1f)
                )
            }
            else -> {
                LazyColumn(
                    state = resultsListState,
                    modifier = Modifier.fillMaxSize().testTag("processed-results-list"),
                    contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    itemsIndexed(
                        displayedResults,
                        key = { index, result ->
                            result.key.ifBlank {
                                "$index-${result.fileName}-${result.sizeBytes}-${result.createdAtMillis}"
                            }
                        }
                    ) { _, result ->
                        ProcessedResultCard(
                            result = result,
                            repository = repository,
                            compareMode = compareMode,
                            selectedForComparison = result in comparisonSelection,
                            fileActionsEnabled = fileActionsEnabled,
                            onEdit = { if (allowFileAction()) editingResult = result },
                            onRename = {
                                if (allowFileAction()) {
                                    renameInput = result.fileName.substringBeforeLast('.')
                                    operationStatus = null
                                    pendingRename = result
                                }
                            },
                            onDelete = {
                                if (allowFileAction()) {
                                    operationStatus = null
                                    pendingDelete = result
                                }
                            },
                            onExport = {
                                if (allowFileAction()) operationStatus = shareResult(context, result)
                            },
                            onClick = {
                                if (compareMode) {
                                    comparisonSelection = when {
                                        result in comparisonSelection ->
                                            comparisonSelection - result
                                        comparisonSelection.size < 2 ->
                                            comparisonSelection + result
                                        else -> listOf(
                                            comparisonSelection.last(),
                                            result
                                        )
                                    }
                                } else {
                                    selectedResult = result
                                }
                            }
                        )
                    }
                }
            }
        }
        }
    }

    selectedResult?.let { result ->
        ProcessedResultViewer(
            result = result,
            session = session,
            lightFrames = lightFrames,
            fileActionsEnabled = fileActionsEnabled,
            onShare = {
                if (allowFileAction()) shareResult(context, result) else RESULT_PROCESSING_MESSAGE
            },
            onCompareWithFrame = { light ->
                selectedResult = null
                comparison = light.toComparisonImage() to result.toComparisonImage()
            },
            onDismiss = { selectedResult = null }
        )
    }

    comparison?.let { images ->
        ProcessedComparisonViewer(
            first = images.first,
            second = images.second,
            onDismiss = { comparison = null }
        )
    }

    pendingRename?.let { result ->
        AlertDialog(
            onDismissRequest = {
                if (!operationRunning) pendingRename = null
            },
            title = { Text("Переименовать результат") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(
                        value = renameInput,
                        onValueChange = { renameInput = it },
                        label = { Text("Новое имя") },
                        singleLine = true
                    )
                    Text(
                        text = "Расширение .${processedImageExtension(result.fileName) ?: "jpg"} будет сохранено.",
                        modifier = Modifier.padding(top = 6.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    operationStatus?.takeIf {
                        it.startsWith("Ошибка переименования")
                    }?.let {
                        Text(
                            text = it,
                            modifier = Modifier.padding(top = 8.dp),
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            confirmButton = {
                AstroPrimaryButton(
                    onClick = {
                        if (!allowFileAction()) return@AstroPrimaryButton
                        operationRunning = true
                        coroutineScope.launch {
                            val renamed = repository.renameResult(
                                session,
                                result,
                                renameInput
                            )
                            operationRunning = false
                            renamed.fold(
                                onSuccess = {
                                    pendingRename = null
                                    operationStatus = buildString {
                                        append("Файл переименован: ${it.fileName}")
                                        if (!it.metadataUpdated) {
                                            append(
                                                "\nНе удалось обновить " +
                                                    "session_info.txt"
                                            )
                                        }
                                    }
                                    refreshKey++
                                },
                                onFailure = {
                                    operationStatus =
                                        "Ошибка переименования: ${
                                            it.message ?: "неизвестная ошибка"
                                        }"
                                }
                            )
                        }
                    },
                    enabled = fileActionsEnabled &&
                        sanitizeManagedName(renameInput).isNotBlank()
                ) {
                    Text(if (operationRunning) "Переименование..." else "Сохранить")
                }
            },
            dismissButton = {
                AstroTextButton(
                    onClick = { pendingRename = null },
                    enabled = !operationRunning
                ) {
                    Text("Отмена")
                }
            }
        )
    }

    pendingDelete?.let { result ->
        AlertDialog(
            onDismissRequest = {
                if (!operationRunning) pendingDelete = null
            },
            title = { Text("Удалить результат?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        result.fileName,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    Text(
                        "Будет удалён только этот результат обработки. " +
                            "Исходные и тёмные кадры сохранятся."
                    )
                    operationStatus?.takeIf {
                        it.startsWith("Ошибка удаления")
                    }?.let {
                        Text(
                            text = it,
                            modifier = Modifier.padding(top = 8.dp),
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            confirmButton = {
                AstroPrimaryButton(
                    onClick = {
                        if (!allowFileAction()) return@AstroPrimaryButton
                        operationRunning = true
                        coroutineScope.launch {
                            val deleted = repository.deleteResult(session, result)
                            operationRunning = false
                            deleted.fold(
                                onSuccess = { infoUpdated ->
                                    pendingDelete = null
                                    selectedResult = null
                                    operationStatus = buildString {
                                        append("Файл удалён: ${result.fileName}")
                                        if (!infoUpdated) {
                                            append(
                                                "\nНе удалось обновить " +
                                                    "session_info.txt"
                                            )
                                        }
                                    }
                                    refreshKey++
                                },
                                onFailure = {
                                    operationStatus =
                                        "Ошибка удаления: ${
                                            it.message ?: "неизвестная ошибка"
                                        }"
                                }
                            )
                        }
                    },
                    enabled = fileActionsEnabled,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text(if (operationRunning) "Удаление..." else "Удалить")
                }
            },
            dismissButton = {
                AstroTextButton(
                    onClick = { pendingDelete = null },
                    enabled = !operationRunning
                ) {
                    Text("Отмена")
                }
            }
        )
    }
}

@Composable
private fun ProcessedResultCard(
    result: ProcessedResult,
    repository: ProcessedResultsRepository,
    compareMode: Boolean,
    selectedForComparison: Boolean,
    fileActionsEnabled: Boolean,
    onEdit: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    onExport: () -> Unit,
    onClick: () -> Unit
) {
    var thumbnail by remember(result.key) { mutableStateOf<Bitmap?>(null) }
    var thumbnailFailed by remember(result.key) { mutableStateOf(false) }

    LaunchedEffect(result.key) {
        if (!LOAD_PROCESSED_THUMBNAILS) {
            thumbnail = null
            thumbnailFailed = false
        } else if (result.isReadable) {
            thumbnail = repository.loadPreview(result, 320)
            thumbnailFailed = thumbnail == null
        } else {
            thumbnail = null
            thumbnailFailed = true
        }
    }
    DisposableEffect(thumbnail) {
        onDispose(
            disposeCapturedResource(thumbnail) { bitmap ->
                bitmap.takeUnless(Bitmap::isRecycled)?.recycle()
            }
        )
    }

    val thumbnailLoading = LOAD_PROCESSED_THUMBNAILS &&
        result.isReadable &&
        thumbnail == null &&
        !thumbnailFailed
    val hasKnownProblem = !result.isReadable || result.errorMessage != null
    val source = result.imageSource()
    val canOpen = !source.providerUri.isNullOrBlank() ||
        !source.relativePath.isNullOrBlank() ||
        !source.legacyFilePath.isNullOrBlank()
    val canEdit = result.isReadable && canOpen && !thumbnailLoading
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(AstroTestTags.ResultCard),
        colors = CardDefaults.cardColors(
            containerColor = if (selectedForComparison) {
                MaterialTheme.colorScheme.primaryContainer
            } else if (hasKnownProblem) {
                MaterialTheme.colorScheme.statusSurface(MaterialTheme.colorScheme.error)
            } else {
                MaterialTheme.colorScheme.surface
            }
        )
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = result.fileName,
                modifier = Modifier.fillMaxWidth(),
                fontWeight = FontWeight.SemiBold
            )
            Text(text = result.type.title, color = MaterialTheme.colorScheme.secondary)
            Row(
                modifier = Modifier
                    .fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .width(96.dp)
                        .height(82.dp)
                        .background(Color.Black),
                    contentAlignment = Alignment.Center
                ) {
                    thumbnail?.let {
                        Image(
                            bitmap = it.asImageBitmap(),
                            contentDescription = result.fileName,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
                    } ?: if (thumbnailFailed || hasKnownProblem) {
                        Text("Ошибка", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelMedium)
                    } else if (thumbnailLoading) {
                        CircularProgressIndicator()
                    } else {
                        Text(
                            processedImageExtension(result.fileName)?.uppercase(Locale.US) ?: "IMG",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp)
                ) {
                    Text(
                        text = "${formatProcessedDate(result.createdAtMillis)} • " +
                            formatProcessedSize(result.sizeBytes),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (selectedForComparison) {
                        Text(
                            text = "Выбран для сравнения",
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
                if (compareMode) {
                    Checkbox(
                        checked = selectedForComparison,
                        onCheckedChange = { if (canOpen) onClick() },
                        enabled = canOpen
                    )
                }
            }
            if (
                result.type == ProcessedResultType.RECOVERED_STARS ||
                result.type == ProcessedResultType.EXPERIMENTAL_STARS
            ) {
                Text(
                    text = "Проверьте возможные артефакты",
                    color = MaterialTheme.colorScheme.warning,
                    style = MaterialTheme.typography.labelSmall
                )
            }
            if (hasKnownProblem) {
                Text(
                    text = result.errorMessage ?: "Файл не удалось открыть",
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            if (!compareMode) {
                ProcessedResultActions(
                    canOpen = canOpen,
                    canEdit = canEdit,
                    onOpen = onClick,
                    onEdit = onEdit,
                    onExport = onExport,
                    onRename = onRename,
                    onDelete = onDelete,
                    fileActionsEnabled = fileActionsEnabled,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    }
}

internal fun <T> disposeCapturedResource(
    resource: T?,
    dispose: (T) -> Unit
): () -> Unit = {
    resource?.let(dispose)
}

@Composable
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
fun ProcessedResultActions(
    canOpen: Boolean,
    canEdit: Boolean,
    onOpen: () -> Unit,
    onEdit: () -> Unit,
    onExport: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
    fileActionsEnabled: Boolean = true
) {
    var menuExpanded by remember { mutableStateOf(false) }
    FlowRow(
        modifier = modifier
            .fillMaxWidth()
            .testTag(AstroTestTags.ResultActions),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        AstroPrimaryButton(
            onClick = onOpen,
            enabled = canOpen
        ) {
            Text("Открыть")
        }
        AstroSecondaryButton(
            text = "Пресеты",
            onClick = onEdit,
            enabled = canEdit && fileActionsEnabled
        )
        Box {
            IconButton(
                onClick = { menuExpanded = true },
                modifier = Modifier
                    .testTag(AstroTestTags.ResultActionsMenu)
                    .semantics { contentDescription = "Действия с результатом" }
            ) {
                Text("⋮", style = MaterialTheme.typography.titleLarge)
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false }
            ) {
                DropdownMenuItem(
                    text = { Text("Редактировать") },
                    onClick = {
                        menuExpanded = false
                        onEdit()
                    },
                    enabled = canEdit && fileActionsEnabled
                )
                DropdownMenuItem(
                    text = { Text("Экспорт / поделиться") },
                    onClick = {
                        menuExpanded = false
                        onExport()
                    },
                    enabled = canOpen && fileActionsEnabled
                )
                DropdownMenuItem(
                    text = { Text("Переименовать") },
                    onClick = {
                        menuExpanded = false
                        onRename()
                    },
                    enabled = fileActionsEnabled
                )
                DropdownMenuItem(
                    text = { Text("Удалить", color = MaterialTheme.colorScheme.error) },
                    onClick = {
                        menuExpanded = false
                        onDelete()
                    },
                    enabled = fileActionsEnabled
                )
            }
        }
    }
}

@Composable
internal fun ProcessedResultViewer(
    result: ProcessedResult,
    session: SessionSummary,
    lightFrames: List<SessionFrame>,
    fileActionsEnabled: Boolean,
    onShare: () -> String?,
    onCompareWithFrame: (SessionFrame) -> Unit,
    onDismiss: () -> Unit,
    summaryLoader: (suspend () -> ResultProcessingSummary?)? = null
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var actionError by remember(result.key) { mutableStateOf<String?>(null) }
    val compactActions = LocalConfiguration.current.fontScale >= 1.5f
    var actionsExpanded by remember(result.key, compactActions) { mutableStateOf(false) }
    val reportReader = remember(context) { ProcessedResultReportReader(context.applicationContext) }
    var summary by remember(session.folderName, result.key, result.fileName) { mutableStateOf<ResultProcessingSummary?>(null) }
    var summaryLoading by remember(session.folderName, result.key, result.fileName) { mutableStateOf(true) }
    var showSummary by remember(session.folderName, result.key, result.fileName) { mutableStateOf(false) }
    LaunchedEffect(session.folderName, result.key, result.fileName, fileActionsEnabled) {
        summaryLoading = true
        val loadingDeadline = launch {
            delay(5_000)
            summaryLoading = false
        }
        try {
            val loaded = if (summaryLoader == null) reportReader.load(session.folderName, result.fileName)
                else summaryLoader()
            // A late provider response must not change the comparison choice after fallback.
            if (summaryLoading) summary = loaded
        } finally {
            loadingDeadline.cancel()
            if (isActive) summaryLoading = false
        }
    }
    val reference = if (summaryLoading) null else resultComparisonReference(summary, lightFrames)
    if (showSummary) {
        ResultProcessingSummaryDialog(summary, reference?.fromReport == true,
            "Файл: ${result.fileName}\nПуть: ${result.relativePath ?: result.displayPath}",
            onDismiss = { showSummary = false })
    }
    Dialog(onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)) {
            com.joe6355.astrophoto.ui.AstroTopBar(title = "Просмотр результата", onBack = onDismiss)
            if (compactActions) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(result.fileName, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Box {
                        IconButton(onClick = { actionsExpanded = true }, modifier = Modifier.testTag("result-viewer-actions")) {
                            Icon(painterResource(R.drawable.ic_more_vert), contentDescription = "Действия с фотографией")
                        }
                        DropdownMenu(expanded = actionsExpanded, onDismissRequest = { actionsExpanded = false }) {
                            DropdownMenuItem(text = { Text("В галерее") }, onClick = {
                                actionsExpanded = false
                                actionError = openResultInGallery(context, result)
                            })
                            DropdownMenuItem(text = { Text("Поделиться") }, enabled = fileActionsEnabled, onClick = {
                                actionsExpanded = false
                                actionError = onShare()
                            })
                        }
                    }
                }
            } else {
                Text(result.fileName, style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            PhotoViewer(result.imageSource(), Modifier.fillMaxWidth().weight(1f).padding(vertical = 8.dp),
                annotateStars = true)
            actionError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            if (!compactActions) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AstroPrimaryButton(onClick = { actionError = openResultInGallery(context, result) },
                    modifier = Modifier.weight(1f)) { Text("В галерее") }
                AstroPrimaryButton(onClick = { actionError = onShare() }, enabled = fileActionsEnabled,
                    modifier = Modifier.weight(1f)) { Text("Поделиться") }
            }
            AstroTextButton(onClick = { reference?.frame?.let(onCompareWithFrame) }, enabled = !summaryLoading && reference != null,
                modifier = Modifier.fillMaxWidth()) {
                Text(when {
                    summaryLoading -> "Выбор кадра для сравнения…"
                    reference == null -> "Исходный кадр не найден"
                    reference.fromReport -> "Сравнить с опорным кадром"
                    else -> "Сравнить с первым кадром"
                })
            }
            AstroTextButton(onClick = { showSummary = true }, enabled = !summaryLoading,
                modifier = Modifier.fillMaxWidth().testTag("open-result-processing-summary")) {
                Text(when {
                    summaryLoading -> "Загрузка сведений…"
                    summary?.candidateType == "REFERENCE" -> "Итог: опорный кадр"
                    summary != null -> "Итог: ${summary!!.acceptedFrames} из ${summary!!.inputFrames}"
                    else -> "Сведения о файле"
                })
            }
        }
        }
    }
}

private enum class PhotoComparisonMode(val title: String) {
    SIDE_BY_SIDE("Рядом"), FIRST("Фото 1"), SECOND("Фото 2")
}

@Composable
internal fun ProcessedComparisonViewer(
    first: ComparisonImage,
    second: ComparisonImage,
    onDismiss: () -> Unit
) {
    val sharedState = remember(first, second) { PhotoViewState() }
    var mode by rememberSaveable(first, second) { mutableStateOf(PhotoComparisonMode.SIDE_BY_SIDE) }
    Dialog(onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)) {
            com.joe6355.astrophoto.ui.AstroTopBar(title = "Сравнение", onBack = onDismiss)
            Text("Масштаб, участок и подсветка общие.",
                style = MaterialTheme.typography.bodySmall)
            com.joe6355.astrophoto.ui.AstroSegmentedControl(
                options = PhotoComparisonMode.entries,
                selected = mode,
                label = { it.title },
                onSelected = { mode = it }
            )
            PhotoViewControls(sharedState, compact = true)
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                if (mode != PhotoComparisonMode.SIDE_BY_SIDE) {
                    // Keep both bounded region decoders warm. Switching only changes visibility;
                    // it must not reload the source or reset the shared viewport/exposure.
                    listOf(first, second).forEachIndexed { index, image ->
                        key(index) {
                            val visible = (index == 0) == (mode == PhotoComparisonMode.FIRST)
                            ComparisonPane(image, Modifier.fillMaxSize()
                                .graphicsLayer { alpha = if (visible) 1f else 0f }
                                .then(if (visible) Modifier else Modifier.clearAndSetSemantics {}),
                                sharedState, gesturesEnabled = visible)
                        }
                    }
                } else if (maxWidth > maxHeight) {
                    Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ComparisonPane(first, Modifier.weight(1f), sharedState)
                        ComparisonPane(second, Modifier.weight(1f), sharedState)
                    }
                } else {
                    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        ComparisonPane(first, Modifier.weight(1f), sharedState)
                        ComparisonPane(second, Modifier.weight(1f), sharedState)
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun ComparisonPane(image: ComparisonImage, modifier: Modifier, state: PhotoViewState,
    gesturesEnabled: Boolean = true) {
    Column(modifier) {
        Text(image.label, fontWeight = FontWeight.SemiBold, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        PhotoViewer(image.imageSource(), Modifier.fillMaxWidth().weight(1f), state,
            showControls = false, gesturesEnabled = gesturesEnabled)
    }
}

private fun ProcessedResult.toComparisonImage(): ComparisonImage =
    ComparisonImage(
        label = fileName,
        displayPath = displayPath,
        contentUri = contentUri,
        filePath = filePath,
        relativePath = relativePath
    )

internal fun ProcessedResult.imageSource(): ImageSourceReference = imageSourceReference(
    displayName = fileName,
    displayPath = displayPath,
    relativePath = relativePath,
    providerUri = contentUri,
    legacyFilePath = filePath
)

private fun ComparisonImage.imageSource(): ImageSourceReference = imageSourceReference(
    displayName = label,
    displayPath = displayPath,
    relativePath = relativePath,
    providerUri = contentUri,
    legacyFilePath = filePath
)

private fun SessionFrame.toComparisonImage(): ComparisonImage =
    ComparisonImage(
        label = fileName,
        displayPath = displayPath,
        contentUri = contentUri,
        filePath = filePath,
        relativePath = null
    )

private fun resultContentUri(context: Context, result: ProcessedResult): Uri? =
    when (val resolved = ProcessedImageSourceResolver(context).resolve(result.imageSource())) {
        is ResolvedImageSource.Provider -> resolved.record.uri.toUri()
        is ResolvedImageSource.LegacyFile ->
            runCatching {
                FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    File(resolved.absolutePath)
                )
            }.getOrNull()
        null -> null
    }

private fun openResultInGallery(
    context: Context,
    result: ProcessedResult
): String? = runCatching {
    val uri = resultContentUri(context, result)
        ?: error("Не удалось получить доступ к файлу")
    context.startActivity(
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, processedImageMimeType(result.fileName))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    )
}.exceptionOrNull()?.let {
    "Не удалось открыть галерею: ${it.message ?: "приложение не найдено"}"
}

private fun shareResult(
    context: Context,
    result: ProcessedResult
): String? = runCatching {
    val uri = resultContentUri(context, result)
        ?: error("Не удалось получить доступ к файлу")
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = processedImageMimeType(result.fileName)
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(result.fileName, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Поделиться результатом"))
}.exceptionOrNull()?.let {
    "Не удалось поделиться: ${it.message ?: "приложение не найдено"}"
}

private fun formatProcessedSize(bytes: Long): String = when {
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

private fun formatProcessedDate(timestamp: Long): String =
    if (timestamp <= 0L) {
        "дата неизвестна"
    } else {
        SimpleDateFormat("dd.MM.yyyy HH:mm:ss", Locale.getDefault())
            .format(Date(timestamp))
    }
