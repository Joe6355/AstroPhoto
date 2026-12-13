package com.joe6355.astrophoto

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.core.content.FileProvider
import kotlinx.coroutines.*
import java.io.File
import com.joe6355.astrophoto.ui.AstroTextButton

private const val ANNOTATION_CACHE = "photo-annotations"
private const val ANNOTATION_ALBUM = "Pictures/AstroPhoto с подписями/"

internal fun annotationFileName(source: ImageSourceReference): String =
    source.displayName.substringBeforeLast('.').replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
        .take(96).ifBlank { "AstroPhoto" } + "_с_подписями.jpg"

/** Encode upright source pixels in bounded decode tiles and draw the same overlay as the viewer. */
internal suspend fun renderAnnotatedJpeg(context: Context, source: ImageSourceReference,
    solution: PhotoStarSolution, includeStars: Boolean, includeLines: Boolean = true,
    includeObjects: Boolean = false): File = withContext(Dispatchers.IO) {
    val cache = File(context.cacheDir, ANNOTATION_CACHE)
    check(cache.isDirectory || cache.mkdirs() || cache.isDirectory)
    val expired = System.currentTimeMillis() - 7L * 24 * 60 * 60 * 1000
    cache.listFiles()?.forEach { if (it.isFile && it.lastModified() < expired) it.delete() }
    val file = File.createTempFile("annotation-", ".jpg", cache)
    try {
        PhotoRegionSource.open(context, source).use { decoder ->
            val size = decoder.orientedSize
            val bitmap = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888)
            try {
                val canvas = Canvas(bitmap)
                canvas.drawColor(Color.BLACK)
                canvas.save()
                canvas.concat(decoder.orientationMatrix)
                for (top in 0 until decoder.rawSize.height step 1024) {
                    for (left in 0 until decoder.rawSize.width step 1024) {
                        currentCoroutineContext().ensureActive()
                        val tile = decoder.decode(PhotoRegionRequest(left, top,
                            minOf(left + 1024, decoder.rawSize.width), minOf(top + 1024, decoder.rawSize.height), 1))
                        try {
                            if (tile.sample != 1) throw OutOfMemoryError("Full-resolution JPEG requires more memory")
                            canvas.drawBitmap(tile.bitmap, null, RectF(tile.region), null)
                        } finally { tile.bitmap.recycle() }
                    }
                }
                canvas.restore()
                val unit = (minOf(size.width, size.height) / 400f).coerceAtLeast(0.25f)
                PhotoStarOverlay().draw(canvas, solution, decoder, PhotoViewport(size, size), size.width.toFloat(),
                    size.height.toFloat(), unit, 12 * unit, includeStars = includeStars, includeLines = includeLines,
                    includeObjects = includeObjects)
                currentCoroutineContext().ensureActive()
                file.outputStream().buffered().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 96, it)) }
            } finally { bitmap.recycle() }
        }
        currentCoroutineContext().ensureActive()
        file
    } catch (failure: Throwable) {
        file.delete()
        throw failure
    }
}

@androidx.annotation.RequiresApi(29)
internal suspend fun saveAnnotatedJpeg(context: Context, file: File, name: String): Uri = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, ANNOTATION_ALBUM)
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }))
    try {
        checkNotNull(resolver.openOutputStream(uri, "w")).use { output -> file.inputStream().use { it.copyTo(output) } }
        currentCoroutineContext().ensureActive()
        check(resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null) == 1)
        uri
    } catch (failure: Throwable) {
        runCatching { resolver.delete(uri, null, null) }
        throw failure
    }
}

@Composable
internal fun PhotoAnnotationActions(source: ImageSourceReference, solution: PhotoStarSolution?,
    showStarNames: Boolean, showFigureLines: Boolean, showObjects: Boolean, recognizing: Boolean) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var dialog by remember(source) { mutableStateOf(false) }
    var includeStars by rememberSaveable(source.displayName, showStarNames) { mutableStateOf(showStarNames) }
    var busy by remember(source) { mutableStateOf(false) }
    var message by remember(source) { mutableStateOf<String?>(null) }
    var pendingFile by rememberSaveable { mutableStateOf<String?>(null) }
    val hasNonStarMarks = solution != null &&
        (solution.figures.isNotEmpty() || (showObjects && solution.objects.isNotEmpty()))
    val saveDocument = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { uri ->
        val file = pendingFile?.let { File(File(context.cacheDir, ANNOTATION_CACHE), it) }
        pendingFile = null
        if (file != null && uri != null) scope.launch {
            busy = true
            try {
                withContext(Dispatchers.IO) {
                    check(uri.toString() != source.providerUri)
                    checkNotNull(context.contentResolver.openOutputStream(uri, "w")).use { output ->
                        file.inputStream().use { it.copyTo(output) }
                    }
                }
                message = "JPEG сохранён"
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { message = "Не удалось сохранить JPEG" }
            finally { file.delete(); busy = false }
        } else file?.delete()
    }

    fun export(share: Boolean) {
        val annotations = solution ?: return
        val name = annotationFileName(source)
        val stars = includeStars || !hasNonStarMarks
        dialog = false
        message = null
        busy = true
        scope.launch {
            var file: File? = null
            var retain = false
            try {
                val rendered = renderAnnotatedJpeg(context, source, annotations, stars, includeLines = showFigureLines,
                    includeObjects = showObjects)
                file = rendered
                if (share) {
                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", rendered, name)
                    context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                        type = "image/jpeg"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        clipData = ClipData.newUri(context.contentResolver, name, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }, "Поделиться фото"))
                    retain = true
                } else if (Build.VERSION.SDK_INT >= 29) {
                    saveAnnotatedJpeg(context, rendered, name)
                    message = "JPEG сохранён в альбом «AstroPhoto с подписями»"
                } else {
                    pendingFile = rendered.name
                    saveDocument.launch(name)
                    retain = true
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: OutOfMemoryError) { message = "Недостаточно памяти для экспорта в полном размере" }
            catch (_: Exception) { message = "Не удалось подготовить JPEG" }
            finally { if (!retain) file?.delete(); busy = false }
        }
    }

    if (solution != null || recognizing) AstroTextButton(
        onClick = { dialog = true }, enabled = solution != null && !busy && pendingFile == null
    ) {
        Text(if (busy) "Готовим JPEG…" else "Сохранить с подписями")
    }
    message?.let { Text(it, style = MaterialTheme.typography.labelSmall) }
    if (dialog && solution != null) AlertDialog(
        onDismissRequest = { dialog = false }, title = { Text("JPEG с подписями") },
        text = {
            if (hasNonStarMarks && solution.labels.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = includeStars, onCheckedChange = { includeStars = it })
                Text("Имена отдельных звёзд")
            } else if (!hasNonStarMarks) Text("Имена распознанных звёзд будут на фото")
        },
        confirmButton = { AstroTextButton(onClick = { export(false) }) { Text("Сохранить") } },
        dismissButton = { AstroTextButton(onClick = { export(true) }) { Text("Поделиться") } }
    )
}
