package com.joe6355.astrophoto

import android.Manifest
import android.content.ContentUris
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.graphics.Bitmap
import android.util.Log
import android.util.LruCache
import android.view.View
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.ui.res.painterResource
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.core.content.ContextCompat
import com.joe6355.astrophoto.ui.AstroChevron
import com.joe6355.astrophoto.ui.AstroEmptyState
import com.joe6355.astrophoto.ui.AstroExpandableSection
import com.joe6355.astrophoto.ui.AstroProgressPanel
import com.joe6355.astrophoto.ui.AstroTestTags
import com.joe6355.astrophoto.ui.AstroLoadingState
import com.joe6355.astrophoto.ui.AstroPrimaryButton
import com.joe6355.astrophoto.ui.AstroScaffold
import com.joe6355.astrophoto.ui.AstroSecondaryButton
import com.joe6355.astrophoto.ui.AstroSpacing
import com.joe6355.astrophoto.ui.AstroTextButton
import com.joe6355.astrophoto.ui.theme.AstroColors
import com.joe6355.astrophoto.ui.theme.statusColor
import com.joe6355.astrophoto.ui.theme.statusSurface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class SessionSummary(
    val folderName: String,
    val sessionName: String,
    val relativePath: String,
    val createdAtMillis: Long,
    val lightsJpeg: Int,
    val darksJpeg: Int,
    val totalSizeBytes: Long,
    val infoContent: String,
    internal val coverImageId: Long? = null
) {
    val lightFrames: Int get() = lightsJpeg
    val darkFrames: Int get() = darksJpeg
    internal val skyTargetId: String? = infoContent.sessionInfoValue("skyTarget").takeIf { it.isNotEmpty() }
    internal val skyTarget: PlannerTarget? = skyTargetId?.let { id -> PlannerTarget.entries.find { it.name == id } }

    fun toShootingSession(): ShootingSession = ShootingSession(
        sessionName = sessionName,
        folderName = folderName,
        createdAtMillis = createdAtMillis,
        note = infoContent.lineSequence()
            .firstOrNull { it.startsWith("note:") }
            ?.substringAfter(':')
            ?.trim()
            .orEmpty(),
        lightFrames = lightFrames,
        darkFrames = darkFrames,
        testShots = infoContent.sessionInfoInt("testShots"),
        lastTestShotStatus = infoContent.sessionInfoValue("lastTestShotStatus"),
        lastTestShotAtMillis = 0L,
        skyTargetId = skyTargetId
    )
}

private fun String.sessionInfoValue(key: String): String =
    lineSequence()
        .firstOrNull { it.startsWith("$key:") }
        ?.substringAfter(':')
        ?.trim()
        .orEmpty()

private fun String.sessionInfoInt(key: String): Int =
    sessionInfoValue(key).toIntOrNull() ?: 0

class SessionBrowserRepository(private val context: Context) {
    suspend fun loadSessions(): List<SessionSummary> = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            loadFromMediaStore()
        } else {
            loadFromFiles()
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
    private suspend fun loadFromMediaStore(): List<SessionSummary> {
        val job = currentCoroutineContext()
        val collection = MediaStore.Files.getContentUri("external")
        val basePath = "${Environment.DIRECTORY_PICTURES}/AstroPhoto/"
        val builders = linkedMapOf<String, MutableSessionSummary>()
        val resolver = context.contentResolver
        resolver.query(
            collection,
            arrayOf(
                MediaStore.Files.FileColumns._ID,
                MediaStore.Files.FileColumns.DISPLAY_NAME,
                MediaStore.Files.FileColumns.RELATIVE_PATH,
                MediaStore.Files.FileColumns.SIZE,
                MediaStore.Files.FileColumns.MEDIA_TYPE,
                MediaStore.MediaColumns.VOLUME_NAME,
                MediaStore.Files.FileColumns.DATE_ADDED
            ),
            "${MediaStore.Files.FileColumns.RELATIVE_PATH} LIKE ?",
            arrayOf("$basePath%"),
            "${MediaStore.Files.FileColumns.DATE_ADDED} DESC"
        )?.use { cursor ->
            val idIndex = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
            val nameIndex = cursor.getColumnIndexOrThrow(
                MediaStore.Files.FileColumns.DISPLAY_NAME
            )
            val pathIndex = cursor.getColumnIndexOrThrow(
                MediaStore.Files.FileColumns.RELATIVE_PATH
            )
            val sizeIndex = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
            val typeIndex = cursor.getColumnIndex(MediaStore.Files.FileColumns.MEDIA_TYPE)
            val volumeIndex = cursor.getColumnIndex(MediaStore.MediaColumns.VOLUME_NAME)
            val dateIndex = cursor.getColumnIndexOrThrow(
                MediaStore.Files.FileColumns.DATE_ADDED
            )

            while (cursor.moveToNext()) {
                job.ensureActive()
                val relativePath = cursor.getString(pathIndex) ?: continue
                val remainder = relativePath.removePrefix(basePath)
                val folderName = remainder.substringBefore('/').takeIf { it.isNotBlank() }
                    ?: continue
                val builder = builders.getOrPut(folderName) {
                    MutableSessionSummary(folderName, "$basePath$folderName/")
                }
                val displayName = cursor.getString(nameIndex).orEmpty()
                val size = cursor.getLong(sizeIndex).coerceAtLeast(0L)
                val dateMillis = cursor.getLong(dateIndex).coerceAtLeast(0L) * 1_000L
                builder.totalSizeBytes += size
                if (builder.createdAtMillis == 0L ||
                    dateMillis < builder.createdAtMillis
                ) {
                    builder.createdAtMillis = dateMillis
                }
                // Only reuse IDs from the same volume as processedImagesCollection().
                // The list query already visits these photos, including the cover.
                val imageId = if (typeIndex >= 0 && volumeIndex >= 0 &&
                    cursor.getInt(typeIndex) == MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE &&
                    cursor.getString(volumeIndex) == MediaStore.VOLUME_EXTERNAL_PRIMARY
                ) cursor.getLong(idIndex) else null
                builder.countFile(relativePath, displayName, imageId, dateMillis)

                if (displayName == "session_info.txt") {
                    // Do not open a legacy sidecar while iterating the shared media cursor.
                    builder.legacyInfoId = cursor.getLong(idIndex)
                }
            }
        }
        val infoStore = SessionInfoStore(context)
        infoStore.folders().forEach { folder ->
            builders.getOrPut(folder) { MutableSessionSummary(folder, "$basePath$folder/") }
        }
        return builders.values.map {
            job.ensureActive()
            it.infoContent = infoStore.read(it.folderName, readLegacyIfMissing = false)
                ?: it.legacyInfoId?.let { id ->
                    val uri = ContentUris.withAppendedId(collection, id)
                    runCatching { resolver.openInputStream(uri)?.bufferedReader()?.use { reader -> reader.readText() } }
                        .getOrNull()
                }.orEmpty()
            if (it.createdAtMillis == 0L) {
                it.createdAtMillis = it.infoContent.sessionInfoValue("createdAtMillis").toLongOrNull() ?: 0L
            }
            it.build()
        }
            .sortedByDescending { it.createdAtMillis }
    }

    @Suppress("DEPRECATION")
    private suspend fun loadFromFiles(): List<SessionSummary> {
        val job = currentCoroutineContext()
        val pictures = Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_PICTURES
        )
        val root = File(pictures, "AstroPhoto")
        val infoStore = SessionInfoStore(context)
        val folders = root.listFiles().orEmpty().filter { it.isDirectory }.map { it.name } + infoStore.folders()
        return folders.distinct().map { File(root, it) }
            .map { directory ->
                job.ensureActive()
                val builder = MutableSessionSummary(
                    folderName = directory.name,
                    relativePath = "Pictures/AstroPhoto/${directory.name}/"
                )
                builder.createdAtMillis = directory.lastModified()
                directory.walkTopDown()
                    .filter { it.isFile }
                    .forEach { file ->
                        job.ensureActive()
                        builder.totalSizeBytes += file.length()
                        builder.countFile(
                            file.parentFile?.relativeTo(directory)?.path.orEmpty(),
                            file.name
                        )
                        if (file.name == "session_info.txt") {
                            builder.infoContent = runCatching { file.readText() }
                                .getOrDefault("")
                        }
                    }
                builder.infoContent = infoStore.read(directory.name, readLegacyIfMissing = false) ?: builder.infoContent
                if (builder.createdAtMillis == 0L) {
                    builder.createdAtMillis = builder.infoContent.sessionInfoValue("createdAtMillis").toLongOrNull() ?: 0L
                }
                builder.build()
            }
            .sortedByDescending { it.createdAtMillis }
    }

    private class MutableSessionSummary(
        val folderName: String,
        val relativePath: String
    ) {
        var createdAtMillis: Long = 0L
        var lightsJpeg: Int = 0
        var darksJpeg: Int = 0
        var totalSizeBytes: Long = 0L
        var infoContent: String = ""
        var legacyInfoId: Long? = null

        private var coverImageId: Long? = null
        private var coverDate = Long.MAX_VALUE

        fun countFile(path: String, name: String, imageId: Long? = null, dateMillis: Long = 0L) {
            if (name == "session_info.txt") return
            val normalized = path.replace('\\', '/')
            when {
                normalized.contains("/Lights/JPEG/") ||
                    normalized.endsWith("/Lights/JPEG") -> {
                    lightsJpeg++
                    if (imageId != null && name.isJpegFileName() &&
                        (dateMillis < coverDate || dateMillis == coverDate && imageId < (coverImageId ?: Long.MAX_VALUE))) {
                        coverDate = dateMillis
                        coverImageId = imageId
                    }
                }
                normalized.contains("/Darks/JPEG/") ||
                    normalized.endsWith("/Darks/JPEG") -> darksJpeg++
            }
        }

        fun build(): SessionSummary {
            val parsedName = infoContent.lineSequence()
                .firstOrNull { it.startsWith("sessionName:") }
                ?.substringAfter(':')
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: folderName
            return SessionSummary(
                folderName = folderName,
                sessionName = parsedName,
                relativePath = relativePath,
                createdAtMillis = createdAtMillis,
                lightsJpeg = lightsJpeg,
                darksJpeg = darksJpeg,
                totalSizeBytes = totalSizeBytes,
                infoContent = infoContent.ifBlank { "Нет информации" },
                coverImageId = coverImageId
            )
        }
    }
}

private enum class SessionQualityStatus(
    val title: String,
    val color: Color
) {
    READY("Готово к обработке", AstroColors.Success),
    IMPROVE("Можно снимать лучше", AstroColors.Warning),
    PROBLEM("Проблема", AstroColors.Error)
}

private data class SessionQualityReport(
    val status: SessionQualityStatus,
    val recommendations: List<String>,
    val metadataSummary: String?
)

private fun analyzeSession(
    session: SessionSummary,
    badFrameCount: Int
): SessionQualityReport {
    val hasInfo = session.infoContent.isNotBlank() &&
        session.infoContent != "Нет информации"
    val empty = session.lightFrames == 0 &&
        session.darkFrames == 0 &&
        !hasInfo
    val formatsMatch = session.lightsJpeg > 0 && session.darksJpeg > 0

    val status = when {
        empty ||
            session.lightFrames == 0 ||
            session.darkFrames == 0 ||
            !hasInfo -> SessionQualityStatus.PROBLEM
        session.lightFrames >= 3 &&
            session.darkFrames >= 3 &&
            formatsMatch -> SessionQualityStatus.READY
        else -> SessionQualityStatus.IMPROVE
    }

    val recommendations = buildList {
        if (session.darkFrames < 3 || !formatsMatch) {
            add("Снимите dark frames с теми же ISO и выдержкой.")
        }
        if (session.lightFrames < 5) {
            add("Для слабых звёзд увеличьте количество кадров.")
        }
        val totalFrames = session.lightFrames + session.darkFrames
        if (badFrameCount >= 3 && badFrameCount * 3 >= totalFrames.coerceAtLeast(1)) {
            add("Много кадров помечено как брак. Лучше переснять серию.")
        }
        add("Если кадры пересвечены, уменьшите ISO или выдержку.")
        add("Если ничего не видно, увеличьте ISO или выдержку.")
    }

    val iso = session.infoContent.metadataValue("ISO")
    val exposure = session.infoContent.metadataValue("exposureTimeNs")
    val focus = session.infoContent.metadataValue("focus")
    val metadataSummary = if (iso != null || exposure != null || focus != null) {
        buildString {
            iso?.let { append("ISO $it") }
            exposure?.let {
                if (isNotEmpty()) append(" • ")
                append("выдержка $it нс")
            }
            focus?.let {
                if (isNotEmpty()) append(" • ")
                append("фокус $it")
            }
        }
    } else {
        null
    }

    return SessionQualityReport(
        status = status,
        recommendations = recommendations,
        metadataSummary = metadataSummary
    )
}

private fun String.metadataValue(key: String): String? =
    lineSequence()
        .firstOrNull { it.startsWith("$key:") }
        ?.substringAfter(':')
        ?.trim()
        ?.takeIf { it.isNotEmpty() }

enum class SessionManagementAction { RENAME, DELETE }

@Composable
fun SessionsScreen(
    onBack: () -> Unit,
    statusMessage: String? = null,
    onManageSession: (SessionSummary, SessionManagementAction) -> Unit,
    onOpenDetails: (SessionSummary) -> Unit,
    listState: LazyListState = rememberLazyListState(),
    nativeAdContent: (@Composable (Dp) -> Unit)? = null
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val repository = remember { SessionBrowserRepository(context.applicationContext) }
    val sessionStore = remember { ShootingSessionStore(context.applicationContext) }
    val coroutineScope = rememberCoroutineScope()
    var sessions by remember { mutableStateOf<List<SessionSummary>>(emptyList()) }
    var activeFolder by remember { mutableStateOf(sessionStore.load()?.folderName) }
    var loading by remember { mutableStateOf(true) }
    var refreshKey by remember { mutableIntStateOf(0) }
    var selectedTarget by rememberSaveable { mutableStateOf<PlannerTarget?>(null) }
    var showTargets by remember { mutableStateOf(false) }
    var openedPhoto by rememberSaveable { mutableStateOf<Uri?>(null) }
    var showPhotoFigures by rememberSaveable { mutableStateOf(false) }
    var showCollection by rememberSaveable { mutableStateOf(false) }
    var journalPhoto by remember { mutableStateOf<Pair<ImageSourceReference, PlannerTarget>?>(null) }
    val selectPhoto = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) openedPhoto = uri
    }
    val mediaReadPermissions = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
        )
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES
        )
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    var mediaReadGranted by remember {
        mutableStateOf(
            mediaReadPermissions.any { permission ->
                ContextCompat.checkSelfPermission(context, permission) ==
                    PackageManager.PERMISSION_GRANTED
            }
        )
    }
    val mediaPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        mediaReadGranted = grants.values.any { it }
        if (mediaReadGranted) refreshKey++
    }

    LaunchedEffect(Unit) {
        if (!mediaReadGranted) mediaPermissionLauncher.launch(mediaReadPermissions)
    }

    LaunchedEffect(refreshKey, mediaReadGranted) {
        loading = true
        sessions = if (mediaReadGranted) repository.loadSessions() else emptyList()
        activeFolder = sessionStore.load()?.folderName
        loading = false
    }

    val journalTargets = remember(sessions) {
        sessions.asSequence().filter { it.lightFrames > 0 }.mapNotNull { it.skyTarget }.distinct().sortedBy { it.label }.toList()
    }
    val visibleSessions = remember(sessions, selectedTarget) {
        if (selectedTarget == null) sessions else sessions.filter { it.lightFrames > 0 && it.skyTarget == selectedTarget }
    }

    AstroScaffold(title = "Ваши съёмки", onBack = onBack, actions = {
        AstroTextButton("Коллекция", { showCollection = true }, Modifier.testTag("open-sky-collection"))
    }) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = AstroSpacing.Lg)
        ) {
        Row(Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .64f), MaterialTheme.shapes.medium),
            verticalAlignment = Alignment.CenterVertically) {
            AstroTextButton({ showPhotoFigures = true }, Modifier.weight(1f).fillMaxHeight().testTag("sessions-by-object")) {
                Icon(painterResource(R.drawable.ic_album_scan), null, Modifier.size(20.dp))
                Spacer(Modifier.width(7.dp))
                Text("По объекту")
            }
            VerticalDivider(Modifier.height(22.dp), color = MaterialTheme.colorScheme.outlineVariant)
            AstroTextButton({ selectPhoto.launch(arrayOf("image/jpeg")) },
                Modifier.weight(1.1f).fillMaxHeight().testTag("sessions-open-jpeg")) {
                Icon(painterResource(R.drawable.ic_album_images), null, Modifier.size(20.dp))
                Spacer(Modifier.width(7.dp))
                Text("Открыть JPEG")
            }
        }
        statusMessage?.let {
            Text(
                text = it,
                modifier = Modifier.padding(top = AstroSpacing.Sm),
                color = if (it.contains("не удалось", ignoreCase = true)) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.tertiary
                }
            )
        }
        if (mediaReadGranted && !loading && (journalTargets.isNotEmpty() || selectedTarget != null)) {
            Box(Modifier.fillMaxWidth()) {
                AstroTextButton({ showTargets = true }, Modifier.testTag("session-target-filter")) {
                    Icon(painterResource(R.drawable.ic_album_sliders), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(7.dp))
                    Text(selectedTarget?.label ?: "Журнал объектов", Modifier.weight(1f, fill = false))
                    AstroChevron(Modifier.padding(start = 4.dp), angle = if (showTargets) -90f else 90f)
                }
                DropdownMenu(expanded = showTargets, onDismissRequest = { showTargets = false }) {
                    (listOf(null) + journalTargets).forEach { target ->
                        DropdownMenuItem(text = { Text(target?.label ?: "Все съёмки") }, onClick = {
                            selectedTarget = target
                            showTargets = false
                            if (visibleSessions.isNotEmpty()) listState.requestScrollToItem(0)
                        })
                    }
                }
            }
        }

        when {
            loading -> {
                AstroLoadingState(
                    message = "Загружаем сессии…",
                    modifier = Modifier.weight(1f)
                )
            }

            !mediaReadGranted -> {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = AstroSpacing.Lg),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "Разрешите доступ к фото, чтобы показать старые сессии после переустановки.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    AstroPrimaryButton(
                        text = "Разрешить доступ к фото",
                        onClick = { mediaPermissionLauncher.launch(mediaReadPermissions) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = AstroSpacing.Md)
                    )
                }
            }

            visibleSessions.isEmpty() -> {
                AstroEmptyState(
                    title = if (selectedTarget == null) "Съёмок пока нет" else "Для этой цели снимков пока нет",
                    message = if (selectedTarget == null) "Начните серию во вкладке «Камера» — кадры появятся здесь"
                        else "Выберите другую цель или откройте все съёмки.",
                    modifier = Modifier.weight(1f)
                )
            }

            else -> {
                // Only retain list thumbnails for this screen and the current media snapshot.
                val covers = remember(sessions, refreshKey) {
                    object : LruCache<SessionSummary, Bitmap>(4 * 1024 * 1024) {
                        override fun sizeOf(key: SessionSummary, value: Bitmap) = value.allocationByteCount
                    }
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().testTag("sessions-list"),
                    contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(AstroSpacing.Md)
                ) {
                    itemsIndexed(visibleSessions, key = { _, session -> session.folderName }) { index, session ->
                        // Keep session indexes stable when the SDK finishes loading during a scroll.
                        val banner = if (index == 0) nativeAdContent else null
                        val density = LocalDensity.current
                        var cardHeight by remember { mutableStateOf(0.dp) }
                        Column(verticalArrangement = Arrangement.spacedBy(AstroSpacing.Md)) {
                            if (banner != null && cardHeight > 0.dp) banner(cardHeight)
                            SessionSummaryCard(
                                session = session,
                                coverCache = covers,
                                active = session.folderName == activeFolder,
                                onClick = { onOpenDetails(session) },
                                onManage = { action -> onManageSession(session, action) },
                                modifier = if (index == 0) Modifier.onSizeChanged {
                                    cardHeight = with(density) { it.height.toDp() }
                                } else Modifier
                            )
                        }
                    }
                }
            }
        }
        }
    }
    openedPhoto?.let { uri -> SavedPhotoDialog(uri) { openedPhoto = null } }
    if (showCollection) SkyCollectionDialog(sessions) { showCollection = false }
    if (showPhotoFigures) PhotoFigureJournalDialog(sessions, onOpen = { photo, target -> journalPhoto = photo to target }) {
        showPhotoFigures = false
    }
    journalPhoto?.let { (photo, target) -> SavedPhotoFrame(photo, initialTarget = target) { journalPhoto = null } }
}

@Composable
private fun SavedPhotoDialog(uri: Uri, onDismiss: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val source by produceState<ImageSourceReference?>(null, uri) {
        val name = withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull()
        }
        value = ImageSourceReference(name ?: "Фото JPEG", null, uri.toString(), null)
    }
    SavedPhotoFrame(source, onDismiss = onDismiss)
}

@Composable
internal fun SavedPhotoFrame(photo: ImageSourceReference?, initialTarget: PlannerTarget? = null, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).safeDrawingPadding().padding(16.dp)) {
            AstroTextButton(onClick = onDismiss) { Text("Назад") }
            if (photo != null) {
                Text(photo.displayName, color = MaterialTheme.colorScheme.onBackground,
                    style = MaterialTheme.typography.titleMedium, maxLines = 2)
                PhotoViewer(photo, Modifier.fillMaxWidth().weight(1f).padding(top = 8.dp), annotateStars = true,
                    initialTarget = initialTarget)
            } else {
                AstroLoadingState("Открываем фото…", Modifier.weight(1f))
            }
        }
    }
}

@Composable
internal fun SessionSummaryCard(
    session: SessionSummary,
    active: Boolean,
    onClick: () -> Unit,
    onManage: ((SessionManagementAction) -> Unit)? = null,
    coverCache: LruCache<SessionSummary, Bitmap>? = null,
    modifier: Modifier = Modifier
) {
    var menuExpanded by remember(session.folderName) { mutableStateOf(false) }
    Box(modifier.fillMaxWidth()) {
    Card(
        modifier = Modifier.fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .combinedClickable(
                role = Role.Button,
                onClick = onClick,
                onLongClickLabel = "Действия с сессией",
                onLongClick = if (onManage != null) ({ menuExpanded = true }) else null
            )
            .semantics { selected = menuExpanded },
        border = if (menuExpanded) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
        colors = CardDefaults.cardColors(
            containerColor = if (menuExpanded) MaterialTheme.colorScheme.surfaceVariant
                else MaterialTheme.colorScheme.surface
        )
    ) {
        Text(
            text = session.sessionName,
            modifier = Modifier.fillMaxWidth().padding(start = 12.dp, top = 12.dp, end = 12.dp),
            style = MaterialTheme.typography.titleSmall
        )
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            SessionCover(session, Modifier.size(56.dp, 64.dp).clip(MaterialTheme.shapes.small), maxSize = 192, cache = coverCache)
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                if (active) {
                    Text("Активная", color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelMedium)
                }
                session.skyTarget?.takeUnless { it.label.equals(session.sessionName.replace('_', ' '), ignoreCase = true) }?.let {
                    Text(it.label, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                }
            Text(
                text = remember(session.createdAtMillis) { formatSessionDate(session.createdAtMillis) },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "Основные: ${session.lightFrames}  ·  Тёмные: ${session.darkFrames}",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                text = remember(session.totalSizeBytes) { "Размер: ${formatFileSize(session.totalSizeBytes)}" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            }
            AstroChevron()
        }
    }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
            modifier = Modifier.widthIn(min = 220.dp),
            shape = MaterialTheme.shapes.medium,
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            DropdownMenuItem(text = { Text("Переименовать") }, onClick = {
                menuExpanded = false
                onManage?.invoke(SessionManagementAction.RENAME)
            })
            DropdownMenuItem(text = { Text("Удалить", color = MaterialTheme.colorScheme.error) }, onClick = {
                menuExpanded = false
                onManage?.invoke(SessionManagementAction.DELETE)
            })
        }
    }
}

@Composable
fun SessionDetailsScreen(
    session: SessionSummary,
    onBack: () -> Unit,
    onActivated: () -> Unit,
    onRenamed: (SessionSummary) -> Unit,
    onDeleted: (String) -> Unit,
    onOpenHelp: (HelpTopic) -> Unit,
    initialManagementAction: SessionManagementAction? = null,
    onManagementActionHandled: () -> Unit = {},
    onPrepareResultAd: () -> Unit = {},
    onShowResultAd: (View) -> Unit = {}
) {
    val detailsListState = rememberLazyListState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val sessionStore = remember { ShootingSessionStore(context.applicationContext) }
    val repository = remember { SessionBrowserRepository(context.applicationContext) }
    val framesRepository = remember {
        SessionFramesRepository(context.applicationContext)
    }
    val marksStore = remember { FrameMarksStore(context.applicationContext) }
    val exporter = remember { SessionZipExporter(context.applicationContext) }
    val timelapseExporter = remember {
        SessionTimelapseExporter(context.applicationContext)
    }
    val storageChecker = remember { StorageSpaceChecker(context.applicationContext) }
    val fileManager = remember { SessionFileManager(context.applicationContext) }
    val deletionProtectionEnabled = remember {
        CameraSettingsStore(context.applicationContext)
            .load()
            .deletionProtectionEnabled
    }
    val coroutineScope = rememberCoroutineScope()
    val processingStates by SessionProcessingCoordinator.states.collectAsState()
    val stackingInProgress = processingStates[session.folderName]?.running == true
    var currentSummary by remember(session.folderName) { mutableStateOf(session) }
    var active by remember {
        mutableStateOf(sessionStore.load()?.folderName == session.folderName)
    }
    var checkInProgress by remember { mutableStateOf(true) }
    var checkRefreshKey by remember { mutableIntStateOf(0) }
    var badFrameCount by remember { mutableIntStateOf(0) }
    var manualBadFrameCount by remember { mutableIntStateOf(0) }
    var autoBadFrameCount by remember { mutableIntStateOf(0) }
    var stackingFrameCount by remember { mutableIntStateOf(0) }
    var showingFrames by remember { mutableStateOf(false) }
    var panel by remember(session.folderName) { mutableStateOf<AlbumPanel?>(null) }
    var albumFrames by remember(session.folderName) { mutableStateOf<List<SessionFrame>>(emptyList()) }
    var openFrameKey by remember { mutableStateOf<String?>(null) }
    var processingOpened by remember(session.folderName) { mutableStateOf(false) }
    var starTrails by remember(session.folderName) { mutableStateOf(false) }
    val stacker = rememberStacker(session.folderName)
    var showingProcessedResults by remember { mutableStateOf(false) }
    var pendingEditorFileName by remember(session.folderName) {
        mutableStateOf<String?>(null)
    }
    var exportInProgress by remember { mutableStateOf(false) }
    var exportStatus by remember { mutableStateOf<String?>(null) }
    var exportProgress by remember { mutableStateOf<SessionZipProgress?>(null) }
    var lastExportResult by remember {
        mutableStateOf<SessionZipExportResult?>(null)
    }
    var exportStorageWarning by remember {
        mutableStateOf<StorageSpaceInfo?>(null)
    }
    var exportPrecheckWarning by remember { mutableStateOf<String?>(null) }
    var timelapseFps by remember(session.folderName) { mutableIntStateOf(5) }
    var fpsMenuExpanded by remember(session.folderName) { mutableStateOf(false) }
    var timelapseInProgress by remember { mutableStateOf(false) }
    var timelapseProgress by remember {
        mutableStateOf<SessionTimelapseProgress?>(null)
    }
    var timelapseStatus by remember { mutableStateOf<String?>(null) }
    var lastTimelapseResult by remember {
        mutableStateOf<SessionTimelapseResult?>(null)
    }
    var renameDialogVisible by remember { mutableStateOf(false) }
    var renameInput by remember { mutableStateOf(session.sessionName) }
    var deleteDialogVisible by remember { mutableStateOf(false) }
    var deleteStep by remember { mutableIntStateOf(1) }
    var deleteConfirmation by remember { mutableStateOf("") }
    var managementInProgress by remember { mutableStateOf(false) }
    var managementStatus by remember { mutableStateOf<String?>(null) }
    var deleteProgressCurrent by remember { mutableIntStateOf(0) }
    var deleteProgressTotal by remember { mutableIntStateOf(0) }

    fun requestManagement(action: SessionManagementAction) {
        if (managementInProgress) return
        if (exportInProgress || timelapseInProgress || stackingInProgress) {
            managementStatus = "Сначала завершите текущую операцию"
            return
        }
        managementStatus = null
        when (action) {
            SessionManagementAction.RENAME -> {
                renameInput = currentSummary.sessionName
                renameDialogVisible = true
            }
            SessionManagementAction.DELETE -> {
                deleteStep = 1
                deleteConfirmation = ""
                deleteDialogVisible = true
            }
        }
    }

    LaunchedEffect(initialManagementAction) {
        initialManagementAction?.let { action ->
            requestManagement(action)
            onManagementActionHandled()
        }
    }

    fun startExport() {
        if (exportInProgress) return
        exportInProgress = true
        exportStatus = "Экспорт..."
        exportProgress = SessionZipProgress("Подготовка README", 0, 1)
        lastExportResult = null
        coroutineScope.launch {
            val result = exporter.export(currentSummary) { progress ->
                exportProgress = progress
            }
            exportInProgress = false
            exportProgress = null
            exportStatus = result.fold(
                onSuccess = {
                    lastExportResult = it
                    buildString {
                        append("ZIP сохранён\n${it.location}")
                        if (it.skippedFiles > 0) {
                            append(
                                "\nЭкспорт завершён, пропущено " +
                                    "${it.skippedFiles} файлов"
                            )
                        }
                        if (!it.sessionInfoUpdated) {
                            append("\nНе удалось обновить session_info.txt")
                        }
                        exportPrecheckWarning?.let { warning ->
                            append("\n$warning")
                        }
                    }
                },
                onFailure = {
                    "Ошибка экспорта: ${it.message ?: "неизвестная ошибка"}"
                }
            )
            if (result.isSuccess) checkRefreshKey++
        }
    }

    fun requestExport() {
        if (exportInProgress) return
        exportInProgress = true
        coroutineScope.launch {
            exportStatus = "Проверка свободного места..."
            val available = storageChecker.readAvailableSpace()
            exportInProgress = false
            if (available.availableBytes == null) {
                exportPrecheckWarning =
                    available.errorMessage ?: "Не удалось определить свободное место"
                startExport()
                return@launch
            }
            exportPrecheckWarning = null
            val estimatedBytes = (
                currentSummary.totalSizeBytes.toDouble() * 1.1 +
                    64.0 * 1024.0
                ).toLong().coerceAtLeast(64L * 1024L)
            val check = available.copy(estimatedBytes = estimatedBytes)
            if (check.mayBeInsufficient) {
                exportStorageWarning = check
                exportStatus = null
            } else {
                startExport()
            }
        }
    }

    fun renameCurrentSession() {
        if (managementInProgress) return
        managementInProgress = true
        coroutineScope.launch {
            val result = fileManager.renameSession(currentSummary, renameInput)
            managementInProgress = false
            result.fold(
                onSuccess = { renamed ->
                    renameDialogVisible = false
                    val refreshed = repository.loadSessions()
                        .firstOrNull { it.folderName == renamed.newFolderName }
                        ?: currentSummary.copy(
                            folderName = renamed.newFolderName,
                            sessionName = renamed.newSessionName,
                            relativePath =
                                "Pictures/AstroPhoto/${renamed.newFolderName}/"
                        )
                    val renamedSummary = refreshed.copy(
                        folderName = renamed.newFolderName,
                        sessionName = renamed.newSessionName,
                        relativePath =
                            "Pictures/AstroPhoto/${renamed.newFolderName}/"
                    )
                    currentSummary = renamedSummary
                    active = sessionStore.load()?.folderName == renamed.newFolderName
                    managementStatus = buildString {
                        append("Сессия переименована: ${renamed.newSessionName}")
                        if (!renamed.metadataUpdated) {
                            append("\nСведения сохранены, но прежнюю запись сессии удалить не удалось")
                        }
                    }
                    onRenamed(renamedSummary)
                    checkRefreshKey++
                },
                onFailure = {
                    managementStatus =
                        "Ошибка переименования: ${it.message ?: "неизвестная ошибка"}"
                }
            )
        }
    }

    fun deleteCurrentSession() {
        if (managementInProgress) return
        managementInProgress = true
        coroutineScope.launch {
            deleteProgressCurrent = 0
            deleteProgressTotal = 0
            val result = fileManager.deleteSession(currentSummary) { current, total ->
                deleteProgressCurrent = current
                deleteProgressTotal = total
            }
            managementInProgress = false
            result.fold(
                onSuccess = {
                    deleteDialogVisible = false
                    onDeleted(
                        "Сессия удалена. Удалено ${it.deletedFiles} файлов, " +
                            "не удалось удалить ${it.failedFiles} файлов" +
                            if (it.activeSessionCleared) {
                                ". Активная сессия сброшена"
                            } else {
                                ""
                            }
                    )
                },
                onFailure = {
                    managementStatus =
                        "Ошибка удаления: ${it.message ?: "неизвестная ошибка"}"
                }
            )
        }
    }

    LaunchedEffect(checkRefreshKey) {
        checkInProgress = true
        try {
            Log.i("AstroPhotoPostCompletion", "post_completion.session.refresh.start")
            val updatedSessions = repository.loadSessions()
            val refreshedSummary = updatedSessions
                .firstOrNull { it.folderName == session.folderName }
                ?: currentSummary
            currentSummary = refreshedSummary
            val frames = framesRepository.loadFrames(refreshedSummary)
            albumFrames = frames.filter { it.category == SessionFrameCategory.LIGHTS_JPEG }
            val marks = marksStore.loadOrCreate(refreshedSummary)
            val existingKeys = frames.mapTo(mutableSetOf()) { it.key }
            val existingBadKeys = marks.bad.intersect(existingKeys)
            val existingAutoBadKeys = marks.autoBad
                .intersect(existingKeys)
                .intersect(existingBadKeys)
            badFrameCount = existingBadKeys.size
            autoBadFrameCount = existingAutoBadKeys.size
            manualBadFrameCount = existingBadKeys.size - existingAutoBadKeys.size
            stackingFrameCount = albumFrames.count { it.key !in existingBadKeys }
            Log.i("AstroPhotoPostCompletion", "post_completion.session.refresh.done")
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            Log.e(
                "AstroPhotoPostCompletion",
                "post_completion.session.refresh.failed " +
                    "exception=${error::class.java.simpleName} message=${error.message.orEmpty()}",
                error
            )
            managementStatus = "Не удалось обновить данные сессии"
        } finally {
            checkInProgress = false
        }
    }

    fun startTimelapse(sheetView: View) {
        if (timelapseInProgress) return
        timelapseInProgress = true
        timelapseStatus = null
        timelapseProgress = SessionTimelapseProgress("Подготовка кадров", 0, 1)
        lastTimelapseResult = null
        onPrepareResultAd()
        coroutineScope.launch {
            val result = timelapseExporter.export(currentSummary, timelapseFps) { progress ->
                timelapseProgress = progress
            }
            timelapseInProgress = false
            timelapseProgress = null
            timelapseStatus = result.fold(
                onSuccess = {
                    lastTimelapseResult = it
                    "MP4 сохранён\n${it.location}\n" +
                        "${it.frameCount} кадров, ${it.width}×${it.height}, ${it.fps} кадр/с"
                },
                onFailure = {
                    "Ошибка таймлапса: ${it.message ?: "неизвестная ошибка"}"
                }
            )
            if (result.isSuccess && panel == AlbumPanel.TIMELAPSE && !showingFrames && !showingProcessedResults &&
                !managementInProgress && !exportInProgress
            ) {
                onShowResultAd(sheetView)
            }
        }
    }

    LaunchedEffect(session.folderName) { onPrepareResultAd() }

    LaunchedEffect(panel) {
        if (panel == AlbumPanel.SCAN || panel == AlbumPanel.TIMELAPSE) onPrepareResultAd()
    }

    LaunchedEffect(
        pendingEditorFileName,
        stackingInProgress
    ) {
        if (
            shouldOpenCompletedResultEditor(
                pendingEditorFileName = pendingEditorFileName,
                stackingInProgress = stackingInProgress
            )
        ) {
            // Let the processing coroutine return before its composable scope is removed.
            yield()
            panel = null
            showingProcessedResults = true
        }
    }

    if (showingFrames) {
        SessionFramesScreen(
            session = currentSummary,
            initialFrameKey = openFrameKey,
            onBack = {
                openFrameKey = null
                showingFrames = false
                checkRefreshKey++
            }
        )
        return
    }

    if (showingProcessedResults) {
        ProcessedResultsScreen(
            session = currentSummary,
            initialEditorFileName = pendingEditorFileName,
            onBack = {
                showingProcessedResults = false
                pendingEditorFileName = null
                checkRefreshKey++
            }
        )
        return
    }

    fun openFrame(frame: SessionFrame) {
        openFrameKey = frame.key
        showingFrames = true
    }

    val busy = managementInProgress || exportInProgress || timelapseInProgress || stackingInProgress
    val closePanel = { panel = null }
    val colors = MaterialTheme.colorScheme
    val loadingAlbum = checkInProgress
    val count = if (loadingAlbum) currentSummary.lightFrames else albumFrames.size
    val fileSize = formatFileSize(currentSummary.totalSizeBytes)
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val viewportHeight = maxHeight
        LazyColumn(
            state = detailsListState,
            modifier = Modifier.align(Alignment.TopCenter).widthIn(max = 720.dp).fillMaxSize()
                .testTag("session-details-list"),
            verticalArrangement = Arrangement.SpaceBetween,
            contentPadding = PaddingValues(bottom = 8.dp)
        ) {
            item {
                AlbumHeader(currentSummary, albumFrames.firstOrNull(), count, fileSize, active,
                    onBack = onBack, onMenu = { panel = AlbumPanel.MENU })
            }
            item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
                    managementStatus?.let {
                        Text(it, color = if (it.startsWith("Сессия")) colors.primary else colors.error)
                    }
                    AlbumStrip(albumFrames, loadingAlbum, viewportHeight, onAll = {
                        if (albumFrames.isEmpty()) showingFrames = true else panel = AlbumPanel.GRID
                    }, onFrame = ::openFrame)
                }
            }
            item {
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
                    Spacer(Modifier.height(14.dp))
                    val running = processingStates[session.folderName]?.takeIf { it.running }
                    if (running != null && panel != AlbumPanel.PROCESSING) {
                        AstroProgressPanel("Идёт обработка", running.statusWithEta,
                            if (running.total > 0) running.current.toFloat() / running.total else null,
                            onCancel = {
                                stacker.cancelProfileRegistration()
                                SessionProcessingCoordinator.cancel(session.folderName)
                            }, modifier = Modifier.testTag(AstroTestTags.ProcessingProgress))
                    } else {
                        AstroPrimaryButton(onClick = {
                            starTrails = false
                            processingOpened = true
                            panel = AlbumPanel.PROCESSING
                        }, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                            enabled = !busy) {
                            Icon(painterResource(R.drawable.ic_album_layers), null, Modifier.size(21.dp))
                            Spacer(Modifier.width(10.dp))
                            Text("Улучшить фото", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Spacer(Modifier.height(7.dp))
                    if (count > 0) {
                        AlbumAction(R.drawable.ic_album_scan, "Распознать объекты", "По всем кадрам · офлайн",
                            enabled = !busy) { panel = AlbumPanel.SCAN }
                        HorizontalDivider(color = colors.outlineVariant.copy(alpha = .55f))
                    }
                    AlbumAction(R.drawable.ic_album_trails, "Звёздные треки",
                        if (count < 2) "Нужно хотя бы два светлых JPEG" else "Дуги звёзд из серии со штатива",
                        enabled = count >= 2 && !busy) {
                        starTrails = true
                        processingOpened = true
                        panel = AlbumPanel.PROCESSING
                    }
                    HorizontalDivider(color = colors.outlineVariant.copy(alpha = .55f))
                    AlbumAction(R.drawable.ic_album_movie, "Создать таймлапс", "Видео из серии снимков",
                        enabled = !busy) { panel = AlbumPanel.TIMELAPSE }
                    HorizontalDivider(color = colors.outlineVariant.copy(alpha = .55f))
                    AlbumAction(R.drawable.ic_album_images, "Результаты обработки") { showingProcessedResults = true }
                }
            }
        }
    }

    // Keep progress, chosen settings and the continuation dialog alive if the sheet is collapsed.
    if (processingOpened) {
        JpegStackingBlock(
            session = currentSummary,
            refreshKey = checkRefreshKey,
            onStackCompleted = { checkRefreshKey++ },
            onResultReady = { fileName -> pendingEditorFileName = fileName },
            onOpenHelp = onOpenHelp,
            onOpenResults = { panel = null; showingProcessedResults = true },
            operationsEnabled = !exportInProgress && !timelapseInProgress && !managementInProgress,
            stacker = stacker,
            starTrails = starTrails,
            panel = { content ->
                if (panel == AlbumPanel.PROCESSING) {
                    SessionAlbumSheet(if (starTrails) "Звёздные треки" else "Улучшить фото", closePanel) { content() }
                }
            }
        )
    }

    when (panel) {
        AlbumPanel.MENU -> SessionAlbumSheet("Сессия", closePanel) {
            AlbumAction(R.drawable.ic_album_info, "Сведения о съёмке") { panel = AlbumPanel.INFO }
            AlbumAction(R.drawable.ic_album_check, "Проверить сессию") { panel = AlbumPanel.CHECK }
            AlbumAction(R.drawable.ic_album_pencil, "Переименовать", enabled = !busy) {
                panel = null
                requestManagement(SessionManagementAction.RENAME)
            }
            AlbumAction(R.drawable.ic_album_pin, if (active) "Сессия активна" else "Сделать активной",
                enabled = !active && !busy) {
                sessionStore.save(currentSummary.toShootingSession())
                active = true
                panel = null
                onActivated()
            }
            AlbumAction(R.drawable.ic_album_archive, "Экспорт ZIP", enabled = !busy) { panel = AlbumPanel.EXPORT }
            AlbumAction(R.drawable.ic_album_help, "Справка") {
                panel = null
                onOpenHelp(HelpTopic.SESSIONS)
            }
            HorizontalDivider(color = colors.outlineVariant)
            AlbumAction(R.drawable.ic_album_trash, "Удалить сессию", enabled = !busy, destructive = true) {
                panel = null
                requestManagement(SessionManagementAction.DELETE)
            }
        }
        AlbumPanel.INFO -> SessionAlbumSheet("Сведения о съёмке", closePanel) {
            Text(currentSummary.sessionName, style = MaterialTheme.typography.titleMedium)
            Text("Основных JPEG · ${currentSummary.lightFrames}\nТёмных JPEG · ${currentSummary.darkFrames}\nОбщий размер · $fileSize",
                color = colors.onSurfaceVariant)
            AstroExpandableSection(title = "Технические сведения") {
                DetailCard("Путь", currentSummary.relativePath)
                DetailCard("session_info.txt", currentSummary.infoContent)
            }
        }
        AlbumPanel.CHECK -> SessionAlbumSheet("Проверка сессии", closePanel) {
            SessionQualityBlock(currentSummary, badFrameCount, manualBadFrameCount, autoBadFrameCount,
                stackingFrameCount, checkInProgress) { checkRefreshKey++ }
        }
        AlbumPanel.GRID -> SessionAlbumSheet("Кадры сессии", closePanel, scrollable = false) {
            AlbumGrid(albumFrames, ::openFrame, onManage = {
                panel = null
                showingFrames = true
            })
        }
        AlbumPanel.SCAN -> SessionPhotoScanDialog(
            currentSummary, onPrepareResultAd = onPrepareResultAd,
            onShowResultAd = onShowResultAd, onDismiss = closePanel
        )
        AlbumPanel.TIMELAPSE -> SessionAlbumSheet("Создать таймлапс", closePanel, dismissible = !timelapseInProgress) {
            val sheetView = LocalView.current
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("Частота кадров", Modifier.weight(1f))
                Box {
                    AstroTextButton(onClick = { fpsMenuExpanded = true }, enabled = !timelapseInProgress) {
                        Text("$timelapseFps кадр/с  ▾")
                    }
                    DropdownMenu(expanded = fpsMenuExpanded, onDismissRequest = { fpsMenuExpanded = false }) {
                        SessionTimelapseExporter.SUPPORTED_FPS.sorted().forEach { fps ->
                            DropdownMenuItem(text = { Text("$fps кадр/с") },
                                trailingIcon = { if (timelapseFps == fps) Text("✓") },
                                onClick = { timelapseFps = fps; fpsMenuExpanded = false })
                        }
                    }
                }
            }
            val seconds = java.text.NumberFormat.getNumberInstance(Locale.getDefault()).apply {
                maximumFractionDigits = 2
            }.format(stackingFrameCount.toDouble() / timelapseFps)
            Text(when {
                checkInProgress -> "Проверяем кадры…"
                stackingFrameCount < 2 -> "Нужно минимум 2 подходящих кадра."
                else -> "${albumFrameCount(stackingFrameCount)} · ≈ $seconds с · без брака"
            }, color = colors.onSurfaceVariant)
            if (timelapseInProgress) {
                timelapseProgress?.let { progress ->
                    Text(progress.message)
                    LinearProgressIndicator(progress = { progress.current.toFloat() / progress.total.coerceAtLeast(1) },
                        modifier = Modifier.fillMaxWidth())
                }
            }
            timelapseStatus?.let {
                Text(it, color = if (it.startsWith("Ошибка")) colors.error else colors.primary,
                    style = MaterialTheme.typography.bodyMedium)
            }
            AstroPrimaryButton(if (timelapseInProgress) "Создание MP4…" else "Создать MP4", { startTimelapse(sheetView) },
                modifier = Modifier.fillMaxWidth(), enabled = !busy && !checkInProgress && stackingFrameCount >= 2)
            lastTimelapseResult?.let { result ->
                AstroSecondaryButton("Поделиться MP4", {
                    shareTimelapse(context, result)?.let { timelapseStatus = it }
                }, modifier = Modifier.fillMaxWidth())
            }
        }
        AlbumPanel.EXPORT -> SessionAlbumSheet("Экспорт ZIP", closePanel, dismissible = !exportInProgress) {
            Text("Кадры, результаты обработки и сведения о съёмке", color = colors.onSurfaceVariant)
            exportProgress?.let { progress ->
                Text(progress.message)
                LinearProgressIndicator(progress = { progress.current.toFloat() / progress.total.coerceAtLeast(1) },
                    modifier = Modifier.fillMaxWidth())
            }
            exportStatus?.let {
                Text(it, color = if (it.startsWith("Ошибка")) colors.error else colors.primary,
                    style = MaterialTheme.typography.bodyMedium)
            }
            AstroPrimaryButton("Создать архив", ::requestExport, modifier = Modifier.fillMaxWidth(), enabled = !busy)
            lastExportResult?.let { result ->
                AstroSecondaryButton("Поделиться ZIP", {
                    shareSessionZip(context, result)?.let { exportStatus = it }
                }, modifier = Modifier.fillMaxWidth())
            }
        }
        AlbumPanel.PROCESSING, null -> Unit
    }

    exportStorageWarning?.let { warning ->
        AlertDialog(
            onDismissRequest = { exportStorageWarning = null },
            title = { Text("Может не хватить места") },
            text = {
                Text(
                    "Для экспорта может не хватить места. Нужно примерно ${
                        formatStorageSize(warning.estimatedBytes)
                    }, свободно ${
                        warning.availableBytes?.let(::formatStorageSize)
                            ?: "неизвестно"
                    }."
                )
            },
            confirmButton = {
                AstroPrimaryButton(
                    onClick = {
                        exportStorageWarning = null
                        startExport()
                    }
                ) {
                    Text("Экспортировать всё равно")
                }
            },
            dismissButton = {
                AstroTextButton(
                    onClick = { exportStorageWarning = null }
                ) {
                    Text("Отмена")
                }
            }
        )
    }
    if (renameDialogVisible) {
        AlertDialog(
            onDismissRequest = {
                if (!managementInProgress) renameDialogVisible = false
            },
            title = { Text("Переименовать сессию") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(
                        value = renameInput,
                        onValueChange = { renameInput = it },
                        label = { Text("Новое имя") },
                        singleLine = true
                    )
                    Text(
                        text = "Будет сохранено как: ${
                            sanitizeManagedName(renameInput).ifBlank { "—" }
                        }",
                        modifier = Modifier.padding(top = 6.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    managementStatus?.takeIf {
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
                    onClick = ::renameCurrentSession,
                    enabled = !managementInProgress &&
                        sanitizeManagedName(renameInput).isNotBlank()
                ) {
                    Text(if (managementInProgress) "Переименование..." else "Сохранить")
                }
            },
            dismissButton = {
                AstroTextButton(
                    onClick = { renameDialogVisible = false },
                    enabled = !managementInProgress
                ) {
                    Text("Отмена")
                }
            }
        )
    }
    if (deleteDialogVisible) {
        AlertDialog(
            onDismissRequest = {
                if (!managementInProgress) deleteDialogVisible = false
            },
            title = { Text("Удалить сессию?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        currentSummary.sessionName,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    if (deleteStep == 1) {
                        Text(
                            "Будут удалены все исходные, тёмные и тестовые кадры, " +
                                "результаты обработки и данные сессии.\nРазмер сессии: ${
                                    formatFileSize(currentSummary.totalSizeBytes)
                                }" +
                                if (active) {
                                    "\nЭто активная сессия. После удаления она будет сброшена."
                                } else {
                                    ""
                                }
                        )
                    } else {
                        Text(
                            "Это окончательное подтверждение. Восстановить файлы " +
                                "средствами приложения будет нельзя."
                        )
                    }
                    if (deleteStep == 2 && deletionProtectionEnabled) {
                        OutlinedTextField(
                            value = deleteConfirmation,
                            onValueChange = { deleteConfirmation = it },
                            label = { Text("Введите УДАЛИТЬ") },
                            singleLine = true,
                            modifier = Modifier.padding(top = 10.dp)
                        )
                    }
                    if (managementInProgress && deleteProgressTotal > 0) {
                        Text(
                            text = "Удаление файла $deleteProgressCurrent " +
                                "из $deleteProgressTotal",
                            modifier = Modifier.padding(top = 10.dp)
                        )
                        LinearProgressIndicator(
                            progress = {
                                deleteProgressCurrent.toFloat() /
                                    deleteProgressTotal.coerceAtLeast(1)
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp)
                        )
                    }
                    managementStatus?.takeIf {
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
                if (deleteStep == 1) {
                    AstroPrimaryButton(
                        onClick = { deleteStep = 2 },
                        enabled = !managementInProgress
                    ) {
                        Text("Продолжить")
                    }
                } else {
                    AstroPrimaryButton(
                        onClick = ::deleteCurrentSession,
                        enabled = !managementInProgress &&
                            (
                                !deletionProtectionEnabled ||
                                    deleteConfirmation.trim() == "УДАЛИТЬ"
                                ),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        )
                    ) {
                        Text(if (managementInProgress) "Удаление..." else "Удалить")
                    }
                }
            },
            dismissButton = {
                AstroTextButton(
                    onClick = { deleteDialogVisible = false },
                    enabled = !managementInProgress
                ) {
                    Text("Отмена")
                }
            }
        )
    }
}

internal fun shouldOpenCompletedResultEditor(
    pendingEditorFileName: String?,
    stackingInProgress: Boolean
): Boolean =
    !pendingEditorFileName.isNullOrBlank() &&
        !stackingInProgress

@Composable
private fun SessionQualityBlock(
    session: SessionSummary,
    badFrameCount: Int,
    manualBadFrameCount: Int,
    autoBadFrameCount: Int,
    stackingFrameCount: Int,
    loading: Boolean,
    onRefresh: () -> Unit
) {
    val report = remember(session, badFrameCount) {
        analyzeSession(session, badFrameCount)
    }
    val statusContainer = MaterialTheme.colorScheme.statusSurface(report.status.color)
    val hasInfo = session.infoContent.isNotBlank() &&
        session.infoContent != "Нет информации"

    Card(
        colors = CardDefaults.cardColors(containerColor = statusContainer)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = report.status.title,
                modifier = Modifier.padding(top = 6.dp),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.statusColor(report.status.color)
            )

            Text(
                text = "Найдено",
                modifier = Modifier.padding(top = 14.dp),
                fontWeight = FontWeight.SemiBold
            )
            Text("Основные JPEG: ${session.lightsJpeg}")
            Text("Тёмные JPEG: ${session.darksJpeg}")
            Text("Всего кадров: ${session.lightFrames + session.darkFrames}")
            Text(
                "Кадров без брака: ${
                    (session.lightFrames + session.darkFrames - badFrameCount).coerceAtLeast(0)
                }"
            )
            Text("Брак вручную: $manualBadFrameCount")
            Text("Найдено автоотбором: $autoBadFrameCount")
            Text("Подходит для сложения: $stackingFrameCount")
            Text("session_info.txt: ${if (hasInfo) "есть" else "нет"}")
            Text("Размер: ${formatFileSize(session.totalSizeBytes)}")

            report.metadataSummary?.let {
                Text(
                    text = "Параметры: $it",
                    modifier = Modifier.padding(top = 10.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Text(
                text = "Рекомендации",
                modifier = Modifier.padding(top = 14.dp),
                fontWeight = FontWeight.SemiBold
            )
            report.recommendations.forEach { recommendation ->
                Text(
                    text = "• $recommendation",
                    modifier = Modifier.padding(top = 3.dp)
                )
            }

            AstroPrimaryButton(
                onClick = onRefresh,
                enabled = !loading,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 14.dp)
            ) {
                Text(if (loading) "Проверка..." else "Обновить проверку")
            }
            if (loading) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun DetailCard(title: String, content: String) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(title, fontWeight = FontWeight.Bold)
            Text(
                text = content,
                modifier = Modifier.padding(top = 6.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun formatSessionDate(timestamp: Long): String =
    if (timestamp <= 0L) {
        "Дата неизвестна"
    } else {
        SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(timestamp))
    }

private fun shareSessionZip(
    context: Context,
    result: SessionZipExportResult
): String? = runCatching {
    val uri = result.contentUri?.let(Uri::parse)
        ?: result.filePath?.let { path ->
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                File(path)
            )
        }
        ?: error("Не удалось получить доступ к ZIP")
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "application/zip"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(result.fileName, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Поделиться ZIP"))
}.exceptionOrNull()?.let {
    "Не удалось поделиться ZIP: ${it.message ?: "приложение не найдено"}"
}

private fun shareTimelapse(
    context: Context,
    result: SessionTimelapseResult
): String? = runCatching {
    val uri = result.contentUri?.let(Uri::parse)
        ?: result.filePath?.let { path ->
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                File(path)
            )
        }
        ?: error("Не удалось получить доступ к MP4")
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "video/mp4"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(result.fileName, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Поделиться MP4"))
}.exceptionOrNull()?.let {
    "Не удалось поделиться MP4: ${it.message ?: "приложение не найдено"}"
}

private fun formatFileSize(bytes: Long): String = when {
    bytes >= 1_073_741_824L -> String.format(
        Locale.getDefault(),
        "%.2f ГБ",
        bytes / 1_073_741_824.0
    )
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
