package com.joe6355.astrophoto

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import com.joe6355.astrophoto.processing.jpeg.v2.analysis.JpegStarDetector
import com.joe6355.astrophoto.processing.jpeg.v2.model.SkyMask
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.joe6355.astrophoto.ui.AstroPrimaryButton
import com.joe6355.astrophoto.ui.theme.AstroColors
import com.joe6355.astrophoto.ui.theme.statusColor
import kotlin.math.abs

private const val STAR_FRAME_ANALYSIS_BUDGET_MS = 20_000L

enum class TestShotStatus(val title: String) {
    TOO_DARK("Слишком тёмный"),
    NORMAL("Нормально"),
    TOO_BRIGHT("Слишком яркий"),
    OVEREXPOSED("Пересвет"),
    BLURRY("Смазано/не в фокусе"),
    UNKNOWN("Не удалось оценить")
}

data class TestShotResult(
    val exposure: ExposureAnalysis,
    val sharpness: Float,
    val status: TestShotStatus,
    val analyzedAtMillis: Long,
    val savedFileName: String? = null,
    val starFocus: StarFocusMetrics? = null,
    val focusFwhmChangePercent: Float? = null
) {
    val isGood: Boolean get() = status == TestShotStatus.NORMAL
}

data class StarFocusMetrics(
    val detectedStars: Int,
    val measuredStars: Int,
    val medianFwhm: Float,
    val medianEllipticity: Float
)

internal sealed interface StarFrameAlignmentResult {
    data class Aligned(val correction: FinderCorrection) : StarFrameAlignmentResult
    enum class Rejected(val message: String) : StarFrameAlignmentResult {
        IMAGE_UNAVAILABLE("Не удалось прочитать пробный кадр"),
        CAMERA_DATA_UNAVAILABLE("Камера не передала данные для уточнения"),
        TOO_FEW_STARS("Мало звёзд для уточнения"),
        NO_MATCH("Не удалось уверенно распознать звёзды")
    }
}

class TestShotProcessor(private val context: Context) {
    private val starCatalogue by lazy {
        StarAlignmentCatalogue.read(context.assets.open(StarAlignmentCatalogue.ASSET))
    }

    internal suspend fun alignStars(frame: TestJpegFrame, pose: StarExposurePose, guide: SkyGuide): StarFrameAlignmentResult =
        withContext(Dispatchers.Default) {
            withTimeoutOrNull(STAR_FRAME_ANALYSIS_BUDGET_MS) {
                val started = SystemClock.elapsedRealtime()
                val optics = frame.starMetadata?.optics
                    ?: return@withTimeoutOrNull StarFrameAlignmentResult.Rejected.CAMERA_DATA_UNAVAILABLE
                val bitmap = decodeSampled(frame.jpegBytes, 1800)
                    ?: return@withTimeoutOrNull StarFrameAlignmentResult.Rejected.IMAGE_UNAVAILABLE
                val image = try { bitmap.toArgbPixelImage() } finally { bitmap.recycle() }
                if (abs(image.width.toDouble() / image.height - optics.width.toDouble() / optics.height) > 0.02) {
                    return@withTimeoutOrNull StarFrameAlignmentResult.Rejected.CAMERA_DATA_UNAVAILABLE
                }
                val detected = JpegStarDetector().detect(image, SkyMask.full(image.width, image.height), maxStars = 24,
                    useLocalBackground = true, checkCancelled = { ensureActive() }).stars
                if (BuildConfig.DEBUG) Log.d("AstroPhotoStarAlignment", "Detection took ${SystemClock.elapsedRealtime() - started} ms")
                if (detected.size < STAR_ALIGNMENT_MIN_MATCHES) return@withTimeoutOrNull StarFrameAlignmentResult.Rejected.TOO_FEW_STARS
                val observed = detected.map { optics.rayAt(it.x.toDouble(), it.y.toDouble(), image.width, image.height) }
                val declination = finderDeclination(guide.place, pose.instant)
                val direction = guide.correction?.applyTo(pose.orientation) ?: pose.orientation
                val (azimuth, altitude) = finderHeading(direction, declination)
                val expected = skyRay(azimuth, altitude)
                val diagonal = optics.rayAt(0.0, 0.0, optics.width, optics.height).angleTo(StarRay(0.0, 0.0, -1.0))
                val catalogue = starCatalogue.around(guide.place, pose.instant, expected, diagonal + STAR_ALIGNMENT_SEARCH_DEGREES)
                val solved = matchStarFrame(observed, catalogue, expected) { ensureActive() }
                if (BuildConfig.DEBUG) Log.d("AstroPhotoStarAlignment", "Analysis completed in ${SystemClock.elapsedRealtime() - started} ms")
                val correction = solved?.let { FinderCorrection.fromFrame(pose.orientation, it.centre, declination) }
                    ?: return@withTimeoutOrNull StarFrameAlignmentResult.Rejected.NO_MATCH
                StarFrameAlignmentResult.Aligned(correction)
            } ?: StarFrameAlignmentResult.Rejected.NO_MATCH
        }

    suspend fun analyze(jpegBytes: ByteArray): Result<TestShotResult> =
        withContext(Dispatchers.Default) {
            runCatching {
                val bitmap = decodeSampled(jpegBytes, 960)
                    ?: error("Не удалось оценить пробный кадр")
                try {
                    val exposure = ExposureMetricsCalculator.calculate(bitmap)
                    val image = bitmap.toArgbPixelImage()
                    val sharpness = calculateSharpness(image)
                    val starFocus = measureStarFocus(image)
                    val status = when (exposure.status) {
                        ExposureStatus.OVEREXPOSED -> TestShotStatus.OVEREXPOSED
                        ExposureStatus.TOO_DARK -> TestShotStatus.TOO_DARK
                        ExposureStatus.TOO_BRIGHT -> TestShotStatus.TOO_BRIGHT
                        ExposureStatus.UNKNOWN -> TestShotStatus.UNKNOWN
                        ExposureStatus.OK -> if (sharpness < BLUR_THRESHOLD) {
                            TestShotStatus.BLURRY
                        } else {
                            TestShotStatus.NORMAL
                        }
                    }
                    TestShotResult(
                        exposure = exposure,
                        sharpness = sharpness,
                        status = status,
                        analyzedAtMillis = System.currentTimeMillis(),
                        starFocus = starFocus
                    )
                } finally {
                    bitmap.recycle()
                }
            }
        }

    suspend fun save(
        jpegBytes: ByteArray,
        session: ShootingSession,
        analyzedAtMillis: Long
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val timestamp = SimpleDateFormat(
                "yyyyMMdd_HHmmss",
                Locale.US
            ).format(Date(analyzedAtMillis))
            val fileName = "TestShot_$timestamp.jpg"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveWithMediaStore(jpegBytes, session, fileName)
            } else {
                saveLegacy(jpegBytes, session, fileName)
            }
            fileName
        }
    }

    private fun decodeSampled(bytes: ByteArray, maxDimension: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sampleSize = 1
        while (
            bounds.outWidth / sampleSize > maxDimension ||
            bounds.outHeight / sampleSize > maxDimension
        ) {
            sampleSize *= 2
        }
        return BitmapFactory.decodeByteArray(
            bytes,
            0,
            bytes.size,
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        )
    }

    private fun calculateSharpness(image: ArgbPixelImage): Float {
        val width = image.width
        val height = image.height
        if (width < 3 || height < 3) return 0f
        val grayscale = IntArray(image.pixels.size)
        image.pixels.forEachIndexed { index, color ->
            val red = color ushr 16 and 0xFF
            val green = color ushr 8 and 0xFF
            val blue = color and 0xFF
            grayscale[index] = (red * 77 + green * 150 + blue * 29) ushr 8
        }

        var sum = 0.0
        var squareSum = 0.0
        var count = 0
        var y = 1
        while (y < height - 1) {
            var x = 1
            while (x < width - 1) {
                val index = y * width + x
                val laplacian =
                    grayscale[index - 1] +
                        grayscale[index + 1] +
                        grayscale[index - width] +
                        grayscale[index + width] -
                        4 * grayscale[index]
                sum += laplacian
                squareSum += laplacian.toDouble() * laplacian
                count++
                x += 2
            }
            y += 2
        }
        if (count == 0) return 0f
        val mean = sum / count
        return (squareSum / count - mean * mean)
            .coerceAtLeast(0.0)
            .toFloat()
    }

    private fun saveWithMediaStore(
        bytes: ByteArray,
        session: ShootingSession,
        fileName: String
    ) {
        val resolver = context.contentResolver
        val uri = resolver.insert(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(
                    MediaStore.Images.Media.RELATIVE_PATH,
                    "${Environment.DIRECTORY_PICTURES}/AstroPhoto/" +
                        "${session.folderName}/Tests/JPEG/"
                )
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        ) ?: error("Не удалось сохранить пробный кадр")

        try {
            resolver.openOutputStream(uri, "w")?.use { it.write(bytes) }
                ?: error("Не удалось сохранить пробный кадр")
            resolver.update(
                uri,
                ContentValues().apply {
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                },
                null,
                null
            )
        } catch (error: Exception) {
            resolver.delete(uri, null, null)
            throw error
        }
    }

    @Suppress("DEPRECATION")
    private fun saveLegacy(
        bytes: ByteArray,
        session: ShootingSession,
        fileName: String
    ) {
        val pictures = Environment.getExternalStoragePublicDirectory(
            Environment.DIRECTORY_PICTURES
        )
        val directory = File(
            pictures,
            "AstroPhoto/${session.folderName}/Tests/JPEG"
        )
        if (!directory.exists() && !directory.mkdirs()) {
            error("Не удалось создать папку Tests/JPEG")
        }
        val file = File(directory, fileName)
        FileOutputStream(file).use { it.write(bytes) }
        MediaScannerConnection.scanFile(
            context,
            arrayOf(file.absolutePath),
            arrayOf("image/jpeg"),
            null
        )
    }

    companion object {
        private const val BLUR_THRESHOLD = 40f
    }
}

internal fun measureStarFocus(image: ArgbPixelImage): StarFocusMetrics? {
    if (image.width < 24 || image.height < 24) return null
    val detection = JpegStarDetector().detect(
        image = image,
        mask = SkyMask.full(image.width, image.height),
        maxStars = MAX_FOCUS_CANDIDATES,
        allowBroadStars = true
    )
    if (detection.stars.isEmpty()) return null

    val measurements = detection.stars
        .asSequence()
        .sortedWith(
            compareByDescending<com.joe6355.astrophoto.processing.jpeg.v2.model.DetectedStar> {
                it.confidence
            }.thenByDescending { it.localContrast }
        )
        .filter { it.confidence >= MIN_FOCUS_MEASUREMENT_CONFIDENCE }
        .take(MAX_FOCUS_MEASUREMENTS)
        .toList()
    if (measurements.size < MIN_FOCUS_MEASUREMENTS) return null

    val fwhm = measurements.map { it.width }.sorted()
    val ellipticity = measurements.map { it.ellipticity }.sorted()
    return StarFocusMetrics(
        detectedStars = detection.stars.size,
        measuredStars = measurements.size,
        medianFwhm = medianFocusValue(fwhm),
        medianEllipticity = medianFocusValue(ellipticity)
    )
}

private fun medianFocusValue(values: List<Float>): Float =
    if (values.size % 2 == 1) values[values.size / 2]
    else (values[values.size / 2 - 1] + values[values.size / 2]) * 0.5f

private const val MAX_FOCUS_CANDIDATES = 40
private const val MAX_FOCUS_MEASUREMENTS = 20
private const val MIN_FOCUS_MEASUREMENTS = 2
private const val MIN_FOCUS_MEASUREMENT_CONFIDENCE = 0.18f

@Composable
fun TestShotResultCard(
    result: TestShotResult?,
    focusFwhmHistory: List<Float> = emptyList(),
    statusMessage: String?,
    running: Boolean,
    onDarker: () -> Unit,
    onBrighter: () -> Unit,
    onInfinityFocus: () -> Unit,
    modifier: Modifier = Modifier
) {
    val locale = LocalConfiguration.current.locales[0]
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = "Результат пробного кадра",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            if (running) {
                Text(
                    text = statusMessage ?: "Пробный кадр снимается...",
                    modifier = Modifier.padding(top = 6.dp),
                    color = MaterialTheme.colorScheme.secondary
                )
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                )
            } else if (result == null) {
                Text(
                    text = statusMessage ?: "Пробный кадр не сделан",
                    modifier = Modifier.padding(top = 6.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Text(
                    text = "${result.status.title}, ${
                        SimpleDateFormat(
                            "HH:mm",
                            locale
                        ).format(Date(result.analyzedAtMillis))
                    }",
                    modifier = Modifier.padding(top = 6.dp),
                    color = MaterialTheme.colorScheme.statusColor(result.status.color()),
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = String.format(
                        locale,
                        "Яркость: %.1f • Пересвет: %.2f%% • Резкость: %.1f",
                        result.exposure.averageBrightness,
                        result.exposure.highlightPercent,
                        result.sharpness
                    ),
                    modifier = Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                result.starFocus?.let { focus ->
                    Text(
                        text = String.format(
                            locale,
                            "Фокус по звёздам: FWHM %.2f px • звёзд %d",
                            focus.medianFwhm,
                            focus.measuredStars
                        ),
                        modifier = Modifier.padding(top = 4.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary
                    )
                    val change = result.focusFwhmChangePercent
                    Text(
                        text = when {
                            change == null -> "Сделайте ещё один кадр после корректировки: меньше FWHM — лучше."
                            change <= -1f -> String.format(locale, "Фокус улучшился на %.1f%%.", -change)
                            change >= 1f -> String.format(locale, "Фокус ухудшился на %.1f%%.", change)
                            else -> "Изменение фокуса в пределах 1%."
                        },
                        modifier = Modifier.padding(top = 2.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = when {
                            change != null && change <= -1f -> MaterialTheme.colorScheme.tertiary
                            change != null && change >= 1f -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    FocusFwhmChart(
                        values = focusFwhmHistory,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .padding(top = 6.dp)
                    )
                }
                TestShotHistogram(
                    bins = result.exposure.histogram,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .padding(top = 6.dp)
                )
                result.status.recommendations().forEach {
                    Text(
                        text = "• $it",
                        modifier = Modifier.padding(top = 2.dp),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                result.savedFileName?.let {
                    Text(
                        text = "Сохранён: $it",
                        modifier = Modifier.padding(top = 5.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AstroPrimaryButton(
                        onClick = onDarker,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Темнее")
                    }
                    AstroPrimaryButton(
                        onClick = onBrighter,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("Светлее")
                    }
                }
                AstroPrimaryButton(
                    onClick = onInfinityFocus,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                ) {
                    Text("Фокус ∞")
                }
            }
        }
    }
}

@Composable
private fun FocusFwhmChart(values: List<Float>, modifier: Modifier = Modifier) {
    if (values.size < 2) return
    Canvas(modifier = modifier) {
        val minimum = values.minOrNull() ?: return@Canvas
        val maximum = values.maxOrNull() ?: return@Canvas
        val span = (maximum - minimum).coerceAtLeast(0.01f)
        val step = size.width / (values.size - 1)
        values.zipWithNext().forEachIndexed { index, (first, second) ->
            drawLine(
                color = AstroColors.Secondary,
                start = Offset(index * step, size.height * (1f - (first - minimum) / span)),
                end = Offset((index + 1) * step, size.height * (1f - (second - minimum) / span)),
                strokeWidth = 3f
            )
        }
    }
}

@Composable
private fun TestShotHistogram(
    bins: List<Float>,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        if (bins.isEmpty()) return@Canvas
        val barWidth = size.width / bins.size
        bins.forEachIndexed { index, value ->
            val barHeight = size.height * value.coerceIn(0f, 1f)
            drawLine(
                color = AstroColors.Primary,
                start = Offset(index * barWidth + barWidth / 2f, size.height),
                end = Offset(
                    index * barWidth + barWidth / 2f,
                    size.height - barHeight
                ),
                strokeWidth = (barWidth * 0.7f).coerceAtLeast(1f)
            )
        }
    }
}

fun TestShotStatus.recommendations(): List<String> = when (this) {
    TestShotStatus.TOO_DARK -> listOf(
        "Увеличьте ISO",
        "Увеличьте выдержку",
        "Используйте Astro Mode"
    )
    TestShotStatus.OVEREXPOSED,
    TestShotStatus.TOO_BRIGHT -> listOf(
        "Уменьшите ISO",
        "Уменьшите выдержку",
        "Попробуйте пресет «Если пересвечивает»"
    )
    TestShotStatus.BLURRY -> listOf(
        "Поставьте телефон на штатив",
        "Используйте таймер",
        "Установите фокус ∞ для звёзд"
    )
    TestShotStatus.NORMAL -> listOf(
        "Настройки подходят. Можно запускать серию."
    )
    TestShotStatus.UNKNOWN -> listOf(
        "Повторите пробный кадр."
    )
}

fun TestShotStatus.color(): Color = when (this) {
    TestShotStatus.NORMAL -> AstroColors.Success
    TestShotStatus.TOO_DARK -> AstroColors.Secondary
    TestShotStatus.TOO_BRIGHT -> AstroColors.Warning
    TestShotStatus.OVEREXPOSED -> AstroColors.Error
    TestShotStatus.BLURRY -> AstroColors.Warning
    TestShotStatus.UNKNOWN -> AstroColors.TextSecondary
}
