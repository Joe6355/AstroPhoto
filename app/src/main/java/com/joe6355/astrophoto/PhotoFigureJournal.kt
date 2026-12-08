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

internal data class PhotoFigureEntry(val photo: ImageSourceReference, val figures: Set<String>)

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

    fun record(context: Context, photo: ImageSourceReference, figures: Set<String>) {
        val reference = resolve(context, photo) ?: return
        val key = reference.journalKey() ?: return
        val prefs = preferences(context)
        if (figures.isEmpty()) {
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
            PhotoFigureEntry(ImageSourceReference(item.getString("name"),
                item.optString("path").takeIf(String::isNotBlank), item.optString("uri").takeIf(String::isNotBlank),
                item.optString("file").takeIf(String::isNotBlank)),
                (0 until names.length()).map { names.getString(it) }.toSet())
        }.getOrNull()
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
internal fun PhotoFigureJournalDialog(sessions: List<SessionSummary>, onOpen: (ImageSourceReference, String) -> Unit,
    onDismiss: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val revision by PhotoFigureJournal.revision.collectAsState()
    var chosen by rememberSaveable { mutableStateOf<String?>(null) }
    val entries by produceState<List<PhotoFigureEntry>?>(null, revision) {
        value = withContext(Dispatchers.IO) { PhotoFigureJournal.entries(context) }
    }
    val matches by produceState<List<ImageSourceReference>?>(null, entries, chosen) {
        value = null
        val selection = chosen ?: return@produceState
        value = withContext(Dispatchers.IO) {
            entries.orEmpty().asSequence().filter { selection in it.figures }
                .mapNotNull { PhotoFigureJournal.resolve(context, it.photo) }
                .distinctBy { it.journalKey() }.sortedBy { it.displayName }.toList()
        }
    }
    val names = entries.orEmpty().flatMap { it.figures }.distinct().sorted()
    val selected = chosen
    val dismiss = { if (chosen == null) onDismiss() else chosen = null }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(AstroColors.Background).safeDrawingPadding().padding(16.dp)) {
            TextButton(onClick = dismiss) { Text("Назад") }
            Text(selected ?: "Созвездия на фото", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(12.dp))
            when {
                entries == null || selected != null && matches == null -> CircularProgressIndicator()
                selected == null && names.isEmpty() -> Text("Откройте снимок и нажмите «Звёзды». Найденные фигуры появятся здесь.")
                selected != null && matches.orEmpty().isEmpty() -> Text("Доступных кадров пока нет")
                else -> LazyColumn {
                    if (selected == null) items(names, key = { it }) { name ->
                        TextButton(onClick = { chosen = name }, modifier = Modifier.fillMaxWidth()) { Text(name) }
                    } else items(matches.orEmpty(), key = { it.journalKey() ?: it.displayName }) { photo ->
                        val folder = photoFigureSessionFolder(photo)
                        val session = sessions.firstOrNull { it.folderName == folder }?.sessionName
                        TextButton(onClick = { onOpen(photo, selected) }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                Text(photo.displayName)
                                Text(session ?: folder ?: "Вне сессии", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}
