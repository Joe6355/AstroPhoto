package com.joe6355.astrophoto

import android.content.Context
import android.view.View
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import com.joe6355.astrophoto.ui.AstroPrimaryButton
import com.joe6355.astrophoto.ui.AstroSecondaryButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext

internal enum class PhotoIndexResult { INDEXED, ALREADY_INDEXED, NO_OBJECTS, UNAVAILABLE }

internal data class SessionPhotoScanProgress(
    val total: Int,
    val indexed: Int = 0,
    val alreadyIndexed: Int = 0,
    val noObjects: Int = 0,
    val unavailable: Int = 0
) {
    val checked: Int get() = indexed + alreadyIndexed + noObjects + unavailable
    val completedWithReadableFrames: Boolean get() = checked == total && checked > unavailable

    fun after(result: PhotoIndexResult): SessionPhotoScanProgress = when (result) {
        PhotoIndexResult.INDEXED -> copy(indexed = indexed + 1)
        PhotoIndexResult.ALREADY_INDEXED -> copy(alreadyIndexed = alreadyIndexed + 1)
        PhotoIndexResult.NO_OBJECTS -> copy(noObjects = noObjects + 1)
        PhotoIndexResult.UNAVAILABLE -> copy(unavailable = unavailable + 1)
    }
}

internal suspend fun scanSessionPhotos(
    context: Context,
    session: SessionSummary,
    onProgress: (SessionPhotoScanProgress) -> Unit
): Unit = withContext(Dispatchers.IO) {
    val frames = SessionFramesRepository(context).loadFrames(session)
        .filter { it.category == SessionFrameCategory.LIGHTS_JPEG && it.fileName.isJpegFileName() }
        .sortedBy { it.fileName }
    val recognizer = PhotoStarRecognizer(context.assets)
    var progress = SessionPhotoScanProgress(frames.size)
    onProgress(progress)
    for (frame in frames) {
        ensureActive()
        val result = try {
            indexSessionPhoto(context, frame, recognizer)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            PhotoIndexResult.UNAVAILABLE
        }
        progress = progress.after(result)
        onProgress(progress)
    }
}

private suspend fun indexSessionPhoto(context: Context, frame: SessionFrame, recognizer: PhotoStarRecognizer): PhotoIndexResult {
    val source = imageSourceReference(frame.fileName, frame.displayPath, null, frame.contentUri, frame.filePath)
    val resolved = PhotoFigureJournal.resolve(context, source) ?: return PhotoIndexResult.UNAVAILABLE
    if (PhotoFigureJournal.isIndexed(context, resolved)) return PhotoIndexResult.ALREADY_INDEXED
    val solution = PhotoRegionSource.open(context, resolved).use { recognizer.recognize(it) }
        ?: return PhotoIndexResult.NO_OBJECTS
    currentCoroutineContext().ensureActive()
    return PhotoFigureJournal.recordRecognition(context, resolved, solution)
}

private enum class ScanStatus(val title: String) {
    READY("Распознать объекты"),
    RUNNING("Распознаём объекты"),
    STOPPING("Останавливаем распознавание"),
    COMPLETE("Распознавание завершено"),
    STOPPED("Распознавание остановлено"),
    FAILED("Не удалось закончить распознавание")
}

@Composable
internal fun SessionPhotoScanDialog(
    session: SessionSummary,
    onPrepareResultAd: () -> Unit = {},
    onShowResultAd: (View) -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current.applicationContext
    var job by remember(session.folderName) { mutableStateOf<Job?>(null) }
    var status by remember(session.folderName) { mutableStateOf(ScanStatus.READY) }
    val scanProgress = remember(session.folderName) { MutableStateFlow<SessionPhotoScanProgress?>(null) }
    val progress by scanProgress.collectAsState()

    fun stop() {
        if (status != ScanStatus.RUNNING) return
        job?.let {
            status = ScanStatus.STOPPING
            it.cancel()
        }
    }

    val running = status == ScanStatus.RUNNING || status == ScanStatus.STOPPING
    SessionAlbumSheet(status.title, onDismiss, dismissible = !running) {
        val sheetView = LocalView.current
        if (running) LaunchedEffect(session.folderName) {
            job = currentCoroutineContext().job
            try {
                scanSessionPhotos(context, session) { scanProgress.value = it }
                currentCoroutineContext().ensureActive()
                status = ScanStatus.COMPLETE
            } catch (cancelled: CancellationException) {
                if (status == ScanStatus.STOPPING) status = ScanStatus.STOPPED
                throw cancelled
            } catch (_: OutOfMemoryError) {
                status = ScanStatus.FAILED
            } catch (_: Exception) {
                status = ScanStatus.FAILED
            } finally {
                job = null
            }
            if (status == ScanStatus.COMPLETE && scanProgress.value?.completedWithReadableFrames == true) {
                onShowResultAd(sheetView)
            }
        }
        if (status == ScanStatus.READY) {
            Text("Проверим основные кадры без интернета. Обновим старые записи для поиска по звёздам. Кадры с полным списком звёзд пропустим.",
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            AstroPrimaryButton("Начать", {
                onPrepareResultAd()
                status = ScanStatus.RUNNING
            }, Modifier.fillMaxWidth())
            return@SessionAlbumSheet
        }
        val scan = progress
        when {
            scan == null && running -> Text("Читаем кадры сессии")
            scan?.total == 0 -> Text("В сессии нет основных JPEG")
            scan != null -> Text("Проверено ${scan.checked} из ${scan.total}",
                modifier = Modifier.testTag("session-photo-scan-progress"))
        }
        if (running) {
            if (scan == null) LinearProgressIndicator(Modifier.fillMaxWidth())
            else if (scan.total > 0) LinearProgressIndicator(
                progress = { scan.checked.toFloat() / scan.total }, modifier = Modifier.fillMaxWidth())
        }
        if (scan != null && scan.total > 0) {
            Text("Кадров с новыми объектами · ${scan.indexed}")
            if (scan.alreadyIndexed > 0) Text("Уже в журнале · ${scan.alreadyIndexed}")
            if (scan.noObjects > 0) Text("Без подтверждённых объектов · ${scan.noObjects}")
            if (scan.unavailable > 0) Text("Недоступные кадры · ${scan.unavailable}")
            if (!running && scan.indexed + scan.alreadyIndexed > 0) {
                Text("Результаты в «Съёмки → По объекту»", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (running) AstroSecondaryButton("Остановить", ::stop, Modifier.fillMaxWidth(),
            enabled = status == ScanStatus.RUNNING && job != null)
        else AstroPrimaryButton("Готово", onDismiss, Modifier.fillMaxWidth())
    }
}
