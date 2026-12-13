package com.joe6355.astrophoto

import androidx.activity.compose.BackHandler
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import com.joe6355.astrophoto.processing.jpeg.v2.output.LosslessProcessedImageWriter
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import com.joe6355.astrophoto.ui.AstroExpandableSection
import com.joe6355.astrophoto.ui.AstroPrimaryButton
import com.joe6355.astrophoto.ui.AstroSegmentedControl
import com.joe6355.astrophoto.ui.AstroTextButton
import com.joe6355.astrophoto.ui.AstroScaffold
import com.joe6355.astrophoto.ui.AstroSpacing
import com.joe6355.astrophoto.ui.screenEntrance
import com.joe6355.astrophoto.ui.theme.AstroColors
import com.joe6355.astrophoto.ui.theme.warning

data class ImageAdjustments(
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val gamma: Float = 1f,
    val blackPoint: Float = 0f,
    val whitePoint: Float = 255f,
    val saturation: Float = 100f,
    val sharpness: Float = 0f
)

data class CropSettings(
    val leftPercent: Float = 0f,
    val rightPercent: Float = 0f,
    val topPercent: Float = 0f,
    val bottomPercent: Float = 0f
)

internal data class CropPixels(
    val left: Int,
    val right: Int,
    val top: Int,
    val bottom: Int,
    val finalWidth: Int,
    val finalHeight: Int
)

data class EditorSourcePreview(
    val bitmap: Bitmap,
    val sourceWidth: Int,
    val sourceHeight: Int
)

data class AutoCropResult(
    val settings: CropSettings,
    val found: Boolean,
    val aggressive: Boolean
)

data class EditorImageMetrics(
    val averageBrightness: Float,
    val shadowPercent: Float,
    val highlightPercent: Float,
    val clippedBlackPercent: Float,
    val clippedWhitePercent: Float,
    val histogram: List<Float>
) {
    val hasClipping: Boolean
        get() = clippedBlackPercent > CLIPPING_WARNING_PERCENT ||
            clippedWhitePercent > CLIPPING_WARNING_PERCENT

    fun warnings(): List<String> = buildList {
        if (clippedBlackPercent > CLIPPING_WARNING_PERCENT) {
            add("Тени зажаты: часть деталей потеряна в чёрном.")
        }
        if (clippedWhitePercent > CLIPPING_WARNING_PERCENT) {
            add("Есть пересвет: часть деталей потеряна в белом.")
        }
        if (averageBrightness < DARK_BRIGHTNESS) {
            add("Изображение слишком тёмное.")
        } else if (averageBrightness > BRIGHT_BRIGHTNESS) {
            add("Изображение слишком яркое.")
        }
        if (isEmpty()) {
            add("Тональный диапазон выглядит нормально.")
        }
    }

    companion object {
        const val CLIPPING_WARNING_PERCENT = 2f
        private const val DARK_BRIGHTNESS = 30f
        private const val BRIGHT_BRIGHTNESS = 220f
    }
}

internal data class EditorPreset(
    val name: String,
    val description: String,
    val adjustments: ImageAdjustments
)

internal enum class EditorControlTab(val title: String) {
    PRESETS("Пресеты"),
    MANUAL("Ручная")
}

internal fun isSupportedEditorImage(fileName: String): Boolean =
    fileName.substringAfterLast('.', missingDelimiterValue = "")
        .lowercase(Locale.US) in setOf("jpg", "jpeg", "png")

data class EditedImageSaveResult(
    val fileName: String,
    val displayPath: String,
    val width: Int,
    val height: Int,
    val sessionInfoUpdated: Boolean
)

class ProcessedImageEditor internal constructor(
    private val context: Context,
    private val exportSourceFactory: EditorExportSourceFactory?
) {
    constructor(context: Context) : this(context, null)

    private val sourceResolver = ProcessedImageSourceResolver(context)

    suspend fun loadPreview(
        source: ProcessedResult,
        maxDimension: Int = 1600
    ): EditorSourcePreview? = withContext(Dispatchers.IO) {
        if (!source.isReadable) return@withContext null
        runCatching {
            val dimensions = readDimensions(source) ?: return@runCatching null
            val bitmap = decodeSampled(source, dimensions, maxDimension)
                ?: return@runCatching null
            EditorSourcePreview(
                bitmap = bitmap,
                sourceWidth = dimensions.first,
                sourceHeight = dimensions.second
            )
        }.onFailure { error ->
            Log.e(
                "AstroPhotoImageLoad",
                "Failed to open editor source ${source.fileName}: ${error.message}",
                error
            )
        }.getOrNull()
    }

    suspend fun renderPreview(
        original: Bitmap,
        adjustments: ImageAdjustments,
        crop: CropSettings
    ): Bitmap? = withContext(Dispatchers.Default) {
        runCatching {
            val adjusted = original.copy(Bitmap.Config.ARGB_8888, true)
                ?: return@runCatching null
            try {
                applyInPlace(adjusted, adjustments)
                applyPreviewCrop(adjusted, crop).also {
                    if (it !== adjusted) adjusted.recycle()
                }
            } catch (error: Throwable) {
                adjusted.takeUnless(Bitmap::isRecycled)?.recycle()
                throw error
            }
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
    }

    suspend fun autoAdjustments(original: Bitmap): ImageAdjustments? =
        withContext(Dispatchers.Default) {
            runCatching {
                val histogram = IntArray(256)
                val width = original.width
                val height = original.height
                val pixels = IntArray(width)
                for (y in 0 until height) {
                    original.getPixels(pixels, 0, width, 0, y, width, 1)
                    pixels.forEach { color ->
                        val red = color ushr 16 and 0xFF
                        val green = color ushr 8 and 0xFF
                        val blue = color and 0xFF
                        val luminance =
                            (red * 77 + green * 150 + blue * 29) ushr 8
                        histogram[luminance]++
                    }
                }
                val total = (width.toLong() * height).coerceAtLeast(1L)
                val black = percentile(histogram, total, 0.01)
                    .coerceIn(0, 100)
                val white = percentile(histogram, total, 0.99)
                    .coerceIn(155, 255)
                ImageAdjustments(
                    contrast = 15f,
                    gamma = 1.15f,
                    blackPoint = black.toFloat(),
                    whitePoint = maxOf(white, black + 20).coerceAtMost(255).toFloat(),
                    saturation = 115f
                )
            }.getOrNull()
        }

    suspend fun astroAutoAdjustments(original: Bitmap): ImageAdjustments? =
        withContext(Dispatchers.Default) {
            runCatching {
                val histogram = IntArray(256)
                val width = original.width
                val height = original.height
                val pixels = IntArray(width)
                for (y in 0 until height) {
                    original.getPixels(pixels, 0, width, 0, y, width, 1)
                    pixels.forEach { color ->
                        val red = color ushr 16 and 0xFF
                        val green = color ushr 8 and 0xFF
                        val blue = color and 0xFF
                        val luminance =
                            (red * 77 + green * 150 + blue * 29) ushr 8
                        histogram[luminance]++
                    }
                }
                val total = (width.toLong() * height).coerceAtLeast(1L)
                val black = percentile(histogram, total, 0.002)
                    .coerceIn(0, 28)
                val white = percentile(histogram, total, 0.998)
                    .coerceIn(black + 36, 255)
                ImageAdjustments(
                    brightness = 8f,
                    contrast = 8f,
                    gamma = 1.35f,
                    blackPoint = black.toFloat(),
                    whitePoint = white.toFloat(),
                    saturation = 112f
                )
            }.getOrNull()
        }

    suspend fun urbanSkyAdjustments(original: Bitmap): ImageAdjustments? =
        withContext(Dispatchers.Default) {
            runCatching {
                val histogram = IntArray(256)
                val width = original.width
                val height = original.height
                val pixels = IntArray(width)
                for (y in 0 until height) {
                    original.getPixels(pixels, 0, width, 0, y, width, 1)
                    pixels.forEach { color ->
                        histogram[StarDetector.luminance(color)]++
                    }
                }
                val total = (width.toLong() * height).coerceAtLeast(1L)
                val black = percentile(histogram, total, 0.003).coerceIn(0, 24)
                val white = percentile(histogram, total, 0.997)
                    .coerceIn(black + 42, 255)
                ImageAdjustments(
                    brightness = -6f,
                    contrast = 18f,
                    gamma = 1.28f,
                    blackPoint = black.toFloat(),
                    whitePoint = white.toFloat(),
                    saturation = 92f
                )
            }.getOrNull()
        }

    suspend fun maxStarsAdjustments(original: Bitmap): ImageAdjustments? =
        withContext(Dispatchers.Default) {
            runCatching {
                val histogram = IntArray(256)
                val width = original.width
                val height = original.height
                val pixels = IntArray(width)
                for (y in 0 until height) {
                    original.getPixels(pixels, 0, width, 0, y, width, 1)
                    pixels.forEach { color ->
                        histogram[StarDetector.luminance(color)]++
                    }
                }
                val total = (width.toLong() * height).coerceAtLeast(1L)
                val black = percentile(histogram, total, 0.0015).coerceIn(0, 18)
                val white = percentile(histogram, total, 0.999)
                    .coerceIn(black + 36, 255)
                ImageAdjustments(
                    brightness = 10f,
                    contrast = 22f,
                    gamma = 1.55f,
                    blackPoint = black.toFloat(),
                    whitePoint = white.toFloat(),
                    saturation = 118f
                )
            }.getOrNull()
        }

    suspend fun analyzePreview(bitmap: Bitmap): EditorImageMetrics =
        withContext(Dispatchers.Default) {
            calculateMetrics(bitmap)
        }

    suspend fun detectBlackEdges(bitmap: Bitmap): AutoCropResult =
        detectBlackEdges(bitmap, bitmap.width, bitmap.height)

    suspend fun detectBlackEdges(bitmap: Bitmap, sourceWidth: Int, sourceHeight: Int): AutoCropResult =
        withContext(Dispatchers.Default) {
            detectAutoCrop(bitmap, sourceWidth, sourceHeight)
        }

    suspend fun saveEditedCopy(
        session: SessionSummary,
        source: ProcessedResult,
        adjustments: ImageAdjustments,
        crop: CropSettings
    ): Result<EditedImageSaveResult> = withContext(Dispatchers.IO) {
        val result = runCatching {
            require(isSupportedEditorImage(source.fileName)) { "Редактор поддерживает JPEG и PNG" }
            val export = exportSourceFactory?.open(source, adjustments, crop)
                ?: RegionEditorExportSource.open({ openSource(source) }, adjustments, crop)
            export.use { pixels ->
                val now = System.currentTimeMillis()
                val requestedName = "Edited_${
                    SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(now))
                }.png"
                val saved = LosslessProcessedImageWriter(context).write(session, pixels, requestedName)
                val metrics = pixels.metrics()
                val infoUpdated = runCatching {
                    appendSessionInfo(session, source.fileName, saved.fileName, adjustments,
                        pixels.crop, metrics, now)
                }.isSuccess
                EditedImageSaveResult(saved.fileName, saved.displayPath, pixels.width, pixels.height, infoUpdated)
            }
        }
        when (val failure = result.exceptionOrNull()) {
            is CancellationException -> throw failure
            is OutOfMemoryError -> Result.failure(IllegalStateException(
                "Недостаточно памяти для сохранения в полном размере. Закройте другие приложения и повторите.",
                failure
            ))
            else -> result
        }
    }

    private fun decodeSampled(
        source: ProcessedResult,
        dimensions: Pair<Int, Int>,
        maxDimension: Int
    ): Bitmap? {
        var sampleSize = 1
        while (maxOf(dimensions.first, dimensions.second) / sampleSize > maxDimension) {
            sampleSize *= 2
        }
        return openSource(source)?.use {
            BitmapFactory.decodeStream(
                it,
                null,
                BitmapFactory.Options().apply {
                    inSampleSize = sampleSize
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
            )
        }
    }

    private fun readDimensions(source: ProcessedResult): Pair<Int, Int>? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        openSource(source)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        return if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            bounds.outWidth to bounds.outHeight
        } else {
            null
        }
    }


    private fun openSource(source: ProcessedResult): InputStream? =
        sourceResolver.openInputStream(source.imageSource())

    private suspend fun applyInPlace(bitmap: Bitmap, settings: ImageAdjustments) {
        require(bitmap.isMutable) { "Bitmap недоступен для редактирования" }
        val width = bitmap.width
        val rowCount = 32
        val pixels = IntArray(width * rowCount)
        val color = EditorColorTransform(settings)
        var top = 0
        while (top < bitmap.height) {
            currentCoroutineContext().ensureActive()
            val rows = minOf(rowCount, bitmap.height - top)
            val count = width * rows
            bitmap.getPixels(pixels, 0, width, 0, top, width, rows)
            for (index in 0 until count) pixels[index] = color.apply(pixels[index])
            bitmap.setPixels(pixels, 0, width, 0, top, width, rows)
            top += rows
        }
        val sharpness = settings.sharpness.coerceIn(0f, 100f)
        if (sharpness > 0f && bitmap.width > 1 && bitmap.height > 1) {
            applySharpnessInPlace(bitmap, sharpness)
        }
    }

    private suspend fun applySharpnessInPlace(bitmap: Bitmap, sharpness: Float) {
        val width = bitmap.width
        val height = bitmap.height
        val strength = sharpness / 100f * 1.6f
        var previous = IntArray(width)
        var current = IntArray(width)
        var next = IntArray(width)
        var spare = IntArray(width)
        val output = IntArray(width)

        bitmap.getPixels(current, 0, width, 0, 0, width, 1)
        current.copyInto(previous)
        bitmap.getPixels(next, 0, width, 0, 1, width, 1)

        for (y in 0 until height) {
            if (y % 32 == 0) currentCoroutineContext().ensureActive()
            for (x in 0 until width) {
                val center = current[x]
                val left = current[if (x == 0) 0 else x - 1]
                val right = current[if (x == width - 1) width - 1 else x + 1]
                val up = previous[x]
                val down = next[x]
                output[x] = 0xFF000000.toInt() or
                    (editorSharpenedChannel(center ushr 16 and 0xFF, left ushr 16 and 0xFF,
                        right ushr 16 and 0xFF, up ushr 16 and 0xFF,
                        down ushr 16 and 0xFF, strength) shl 16) or
                    (editorSharpenedChannel(center ushr 8 and 0xFF, left ushr 8 and 0xFF,
                        right ushr 8 and 0xFF, up ushr 8 and 0xFF,
                        down ushr 8 and 0xFF, strength) shl 8) or
                    editorSharpenedChannel(center and 0xFF, left and 0xFF,
                        right and 0xFF, up and 0xFF, down and 0xFF, strength)
            }
            bitmap.setPixels(output, 0, width, 0, y, width, 1)
            if (y < height - 1) {
                spare = previous.also { previous = current }
                current = next.also { next = spare }
                val nextY = (y + 2).coerceAtMost(height - 1)
                bitmap.getPixels(next, 0, width, 0, nextY, width, 1)
            }
        }
    }

    private fun applyPreviewCrop(bitmap: Bitmap, crop: CropSettings): Bitmap {
        val pixels = editorPreviewCropPixels(bitmap.width, bitmap.height, crop)
        if (
            pixels.left == 0 &&
            pixels.right == 0 &&
            pixels.top == 0 &&
            pixels.bottom == 0
        ) {
            return bitmap
        }
        return Bitmap.createBitmap(
            bitmap,
            pixels.left,
            pixels.top,
            pixels.finalWidth,
            pixels.finalHeight
        )
    }


    private fun detectAutoCrop(bitmap: Bitmap, sourceWidth: Int, sourceHeight: Int): AutoCropResult {
        val width = bitmap.width
        val height = bitmap.height
        if (sourceWidth < MIN_CROP_SIZE || sourceHeight < MIN_CROP_SIZE) {
            return AutoCropResult(CropSettings(), found = false, aggressive = false)
        }
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, 0, 0, width, height)

        fun isBlack(color: Int): Boolean {
            val red = color ushr 16 and 0xFF
            val green = color ushr 8 and 0xFF
            val blue = color and 0xFF
            return ((red * 77 + green * 150 + blue * 29) ushr 8) < 5
        }

        fun blackRow(y: Int): Boolean {
            var black = 0
            var samples = 0
            var x = 0
            while (x < width) {
                if (isBlack(pixels[y * width + x])) black++
                samples++
                x += 2
            }
            return black >= samples * 0.98f
        }

        fun blackColumn(x: Int): Boolean {
            var black = 0
            var samples = 0
            var y = 0
            while (y < height) {
                if (isBlack(pixels[y * width + x])) black++
                samples++
                y += 2
            }
            return black >= samples * 0.98f
        }

        var top = 0
        while (top < height / 2 && blackRow(top)) top++
        var bottom = 0
        while (bottom < height / 2 && blackRow(height - 1 - bottom)) bottom++
        var left = 0
        while (left < width / 2 && blackColumn(left)) left++
        var right = 0
        while (right < width / 2 && blackColumn(width - 1 - right)) right++

        if (top == 0 && bottom == 0 && left == 0 && right == 0) {
            return AutoCropResult(CropSettings(), found = false, aggressive = false)
        }
        val safetyPadding = 3
        if (left > 0) left += safetyPadding
        if (right > 0) right += safetyPadding
        if (top > 0) top += safetyPadding
        if (bottom > 0) bottom += safetyPadding

        val rawLeft = left * 100f / width
        val rawRight = right * 100f / width
        val rawTop = top * 100f / height
        val rawBottom = bottom * 100f / height
        val aggressive = maxOf(rawLeft, rawRight, rawTop, rawBottom) > 25f
        val settings = CropSettings(
            leftPercent = rawLeft.coerceAtMost(30f),
            rightPercent = rawRight.coerceAtMost(30f),
            topPercent = rawTop.coerceAtMost(30f),
            bottomPercent = rawBottom.coerceAtMost(30f)
        )
        return if (isSafeCrop(settings, sourceWidth, sourceHeight)) {
            AutoCropResult(settings, found = true, aggressive = aggressive)
        } else {
            AutoCropResult(
                settings = CropSettings(),
                found = false,
                aggressive = true
            )
        }
    }


    private fun percentile(
        histogram: IntArray,
        totalPixels: Long,
        percentile: Double
    ): Int {
        val target = (totalPixels * percentile).toLong()
        var accumulated = 0L
        histogram.forEachIndexed { index, count ->
            accumulated += count
            if (accumulated >= target) return index
        }
        return histogram.lastIndex
    }

    private suspend fun calculateMetrics(bitmap: Bitmap): EditorImageMetrics {
        val histogramCounts = IntArray(64)
        val width = bitmap.width
        val row = IntArray(width)
        var brightnessSum = 0L
        var shadowCount = 0L
        var highlightCount = 0L
        var clippedBlackCount = 0L
        var clippedWhiteCount = 0L

        for (y in 0 until bitmap.height) {
            if (y % 32 == 0) currentCoroutineContext().ensureActive()
            bitmap.getPixels(row, 0, width, 0, y, width, 1)
            row.forEach { color ->
                val red = color ushr 16 and 0xFF
                val green = color ushr 8 and 0xFF
                val blue = color and 0xFF
                val luminance = (red * 77 + green * 150 + blue * 29) ushr 8
                brightnessSum += luminance
                if (luminance < 10) shadowCount++
                if (luminance > 245) highlightCount++
                if (luminance <= 2) clippedBlackCount++
                if (luminance >= 253) clippedWhiteCount++
                val bin = (luminance * 64 / 256).coerceIn(0, 63)
                histogramCounts[bin]++
            }
        }
        val total = (width.toLong() * bitmap.height).coerceAtLeast(1L)
        val maximum = histogramCounts.maxOrNull()?.coerceAtLeast(1) ?: 1
        return EditorImageMetrics(
            averageBrightness = brightnessSum.toFloat() / total,
            shadowPercent = shadowCount * 100f / total,
            highlightPercent = highlightCount * 100f / total,
            clippedBlackPercent = clippedBlackCount * 100f / total,
            clippedWhitePercent = clippedWhiteCount * 100f / total,
            histogram = histogramCounts.map { it.toFloat() / maximum }
        )
    }


    private fun appendSessionInfo(
        session: SessionSummary,
        sourceFile: String,
        editedFile: String,
        adjustments: ImageAdjustments,
        crop: CropPixels,
        resultMetrics: EditorImageMetrics,
        editedAtMillis: Long
    ) {
        val block = buildString {
            appendLine()
            appendLine("editedSourceFile: Processed/$sourceFile")
            appendLine("editedFile: Processed/$editedFile")
            appendLine(
                "editSettings: brightness=${adjustments.brightness.toInt()}, " +
                    "contrast=${adjustments.contrast.toInt()}, " +
                    "gamma=${String.format(Locale.US, "%.2f", adjustments.gamma)}, " +
                    "black=${adjustments.blackPoint.toInt()}, " +
                    "white=${adjustments.whitePoint.toInt()}, " +
                    "saturation=${adjustments.saturation.toInt()}, " +
                    "sharpness=${adjustments.sharpness.toInt()}"
            )
            appendLine(
                "editedMetrics: averageBrightness=${
                    String.format(Locale.US, "%.2f", resultMetrics.averageBrightness)
                }, shadowPercent=${
                    String.format(Locale.US, "%.2f", resultMetrics.shadowPercent)
                }, highlightPercent=${
                    String.format(Locale.US, "%.2f", resultMetrics.highlightPercent)
                }, clippedBlackPercent=${
                    String.format(Locale.US, "%.2f", resultMetrics.clippedBlackPercent)
                }, clippedWhitePercent=${
                    String.format(Locale.US, "%.2f", resultMetrics.clippedWhitePercent)
                }"
            )
            appendLine("cropLeft: ${crop.left}")
            appendLine("cropRight: ${crop.right}")
            appendLine("cropTop: ${crop.top}")
            appendLine("cropBottom: ${crop.bottom}")
            appendLine("finalWidth: ${crop.finalWidth}")
            appendLine("finalHeight: ${crop.finalHeight}")
            appendLine(
                "editedAt: ${
                    SimpleDateFormat(
                        "yyyy-MM-dd HH:mm:ss",
                        Locale.getDefault()
                    ).format(Date(editedAtMillis))
                }"
            )
        }
        SessionInfoStore(context).append(session, block)
    }

    companion object {
        private const val MIN_CROP_SIZE = 200
    }
}

internal fun editorSharpenedChannel(
    center: Int,
    left: Int,
    right: Int,
    up: Int,
    down: Int,
    strength: Float
): Int {
    val averageNeighbor = (left + right + up + down) / 4f
    val detail = center - averageNeighbor
    if (kotlin.math.abs(detail) < 1.5f) return center.coerceIn(0, 255)
    return (center + detail * strength)
        .roundToInt()
        .coerceIn(0, 255)
}

private fun isSafeCrop(
    crop: CropSettings,
    width: Int,
    height: Int
): Boolean {
    val finalWidth = width -
        (width * crop.leftPercent / 100f).roundToInt() -
        (width * crop.rightPercent / 100f).roundToInt()
    val finalHeight = height -
        (height * crop.topPercent / 100f).roundToInt() -
        (height * crop.bottomPercent / 100f).roundToInt()
    return finalWidth >= 200 && finalHeight >= 200
}

private fun cropFinalDimensions(
    crop: CropSettings,
    width: Int,
    height: Int
): Pair<Int, Int> {
    val finalWidth = width -
        (width * crop.leftPercent / 100f).roundToInt() -
        (width * crop.rightPercent / 100f).roundToInt()
    val finalHeight = height -
        (height * crop.topPercent / 100f).roundToInt() -
        (height * crop.bottomPercent / 100f).roundToInt()
    return finalWidth.coerceAtLeast(0) to finalHeight.coerceAtLeast(0)
}

@Composable
fun ProcessedImageEditorScreen(
    session: SessionSummary,
    source: ProcessedResult,
    onBack: () -> Unit,
    onSaved: () -> Unit
) {
    BackHandler(onBack = onBack)
    val locale = LocalConfiguration.current.locales[0]
    val context = androidx.compose.ui.platform.LocalContext.current
    val editor = remember { ProcessedImageEditor(context.applicationContext) }
    val coroutineScope = rememberCoroutineScope()
    var original by remember(source.key) { mutableStateOf<Bitmap?>(null) }
    var sourceWidth by remember(source.key) { mutableIntStateOf(0) }
    var sourceHeight by remember(source.key) { mutableIntStateOf(0) }
    var processed by remember(source.key) { mutableStateOf<Bitmap?>(null) }
    var originalMetrics by remember(source.key) {
        mutableStateOf<EditorImageMetrics?>(null)
    }
    var processedMetrics by remember(source.key) {
        mutableStateOf<EditorImageMetrics?>(null)
    }
    var adjustments by remember(source.key) { mutableStateOf(ImageAdjustments()) }
    var crop by remember(source.key) { mutableStateOf(CropSettings()) }
    var autoAdjustmentSnapshot by remember(source.key) {
        mutableStateOf<ImageAdjustments?>(null)
    }
    var loading by remember(source.key) { mutableStateOf(true) }
    var rendering by remember(source.key) { mutableStateOf(false) }
    var saving by remember(source.key) { mutableStateOf(false) }
    var showOriginal by remember(source.key) { mutableStateOf(false) }
    var controlTab by remember(source.key) { mutableStateOf(EditorControlTab.PRESETS) }
    var status by remember(source.key) { mutableStateOf<String?>(null) }

    LaunchedEffect(source.key) {
        if (!source.isReadable) {
            status = source.errorMessage
                ?: "Не удалось открыть изображение. Файл повреждён или был удалён."
            loading = false
            return@LaunchedEffect
        }
        if (!isSupportedEditorImage(source.fileName)) {
            status = "Редактор поддерживает JPEG и PNG"
            loading = false
            return@LaunchedEffect
        }
        val loaded = editor.loadPreview(source)
        original = loaded?.bitmap
        sourceWidth = loaded?.sourceWidth ?: 0
        sourceHeight = loaded?.sourceHeight ?: 0
        if (loaded == null) {
            status = "Не удалось прочитать изображение"
        } else {
            originalMetrics = editor.analyzePreview(loaded.bitmap)
        }
        loading = false
    }

    LaunchedEffect(original, adjustments, crop) {
        val bitmap = original ?: return@LaunchedEffect
        // Debounce slider changes, but never delay opening the first frame.
        if (processed != null) delay(150L)
        rendering = true
        var pending: Bitmap? = null
        try {
            pending = editor.renderPreview(bitmap, adjustments, crop)
            val metrics = pending?.let { editor.analyzePreview(it) }
            processed?.takeUnless(Bitmap::isRecycled)?.recycle()
            processed = pending
            processedMetrics = metrics
            if (pending == null) status = "Не удалось обработать предпросмотр"
            pending = null
        } finally {
            pending?.recycle()
            rendering = false
        }
    }

    val visibleMetrics = if (showOriginal) originalMetrics else processedMetrics
    val autoStillActive = autoAdjustmentSnapshot == adjustments
    val finalDimensions = cropFinalDimensions(
        crop = crop,
        width = sourceWidth,
        height = sourceHeight
    )
    val nativeCropValid = sourceWidth > 0 && sourceHeight > 0 &&
        isSafeCrop(crop, sourceWidth, sourceHeight)

    fun updateCrop(updated: CropSettings) {
        if (
            sourceWidth > 0 &&
            sourceHeight > 0 &&
            isSafeCrop(updated, sourceWidth, sourceHeight)
        ) {
            crop = updated
            showOriginal = false
        } else {
            status = "Обрезка даёт слишком маленькое изображение"
        }
    }

    DisposableEffect(source.key) {
        onDispose {
            original?.takeUnless(Bitmap::isRecycled)?.recycle()
            processed?.takeUnless(Bitmap::isRecycled)?.recycle()
        }
    }

    AstroScaffold(
        title = "Редактор",
        onBack = onBack,
        modifier = Modifier.screenEntrance(source.key),
        contentModifier = Modifier.verticalScroll(rememberScrollState())
            .padding(horizontal = AstroSpacing.Lg)
            .padding(bottom = 36.dp)
    ) {
        Text(
            text = source.fileName,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall
        )

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(300.dp)
                .padding(top = 10.dp)
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            when {
                loading && original == null -> CircularProgressIndicator()
                original != null && (showOriginal || processed == null) -> Image(
                    bitmap = checkNotNull(original).asImageBitmap(),
                    contentDescription = "До обработки",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit
                )
                processed != null -> Image(
                    bitmap = checkNotNull(processed).asImageBitmap(),
                    contentDescription = "После обработки",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit
                )
                else -> Text(
                    text = status ?: "Не удалось прочитать изображение",
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (rendering) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                )
            }
        }

        AstroSegmentedControl(
            options = listOf(true, false),
            selected = showOriginal,
            label = { if (it) "До" else "После" },
            onSelected = { showOriginal = it },
            modifier = Modifier.padding(top = 8.dp)
        )
        AstroSegmentedControl(
            options = EditorControlTab.entries,
            selected = controlTab,
            label = { it.title },
            onSelected = { controlTab = it },
            modifier = Modifier.padding(top = 8.dp)
        )

        if (controlTab == EditorControlTab.PRESETS) {
            Text(
                text = "Нажмите пресет — результат сразу появится в окне выше.",
                modifier = Modifier.padding(top = 10.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall
            )
            EDITOR_PRESETS.forEach { preset ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surface
                    )
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(preset.name, fontWeight = FontWeight.SemiBold)
                        Text(
                            text = preset.description,
                            modifier = Modifier.padding(top = 3.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall
                        )
                        AstroPrimaryButton(
                            onClick = {
                                adjustments = preset.adjustments
                                autoAdjustmentSnapshot = null
                                showOriginal = false
                                status = "Применён пресет «${preset.name}»"
                            },
                            enabled = original != null && !saving,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .padding(top = 8.dp)
                        ) {
                            Text("Применить")
                        }
                    }
                }
            }
            AstroTextButton(
                onClick = {
                    adjustments = ImageAdjustments()
                    autoAdjustmentSnapshot = null
                    showOriginal = false
                    status = "Обработка сброшена, обрезка сохранена"
                },
                enabled = !saving,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Без обработки")
            }
        } else {
            AstroExpandableSection(
                title = "Гистограмма",
                modifier = Modifier.padding(top = 8.dp)
            ) {
                EditorHistogramBlock(
                    metrics = visibleMetrics,
                    showingOriginal = showOriginal,
                    autoDataAlreadyLost = autoStillActive &&
                        processedMetrics?.hasClipping == true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
            AstroExpandableSection(
                title = "Обрезка",
                modifier = Modifier.padding(top = 8.dp)
            ) {
                EditorCropBlock(
                    crop = crop,
                    finalWidth = finalDimensions.first,
                    finalHeight = finalDimensions.second,
                    enabled = original != null && !saving,
                    onCropChanged = ::updateCrop,
                    onAutoCrop = {
                        val bitmap = original ?: return@EditorCropBlock
                        coroutineScope.launch {
                            status = "Поиск чёрных краёв..."
                            val uncropped = editor.renderPreview(
                                bitmap,
                                adjustments,
                                CropSettings()
                            )
                            if (uncropped == null) {
                                status = "Не удалось выполнить автообрезку"
                                return@launch
                            }
                            try {
                                val detected = editor.detectBlackEdges(uncropped, sourceWidth, sourceHeight)
                                if (!detected.found) {
                                    status = if (detected.aggressive) {
                                        "Автообрезка слишком агрессивная и не применена."
                                    } else {
                                        "Чёрные края не обнаружены."
                                    }
                                } else {
                                    updateCrop(detected.settings)
                                    status = if (detected.aggressive) {
                                        "Автообрезка сильная, проверьте результат."
                                    } else {
                                        "Автообрезка применена"
                                    }
                                }
                            } finally {
                                uncropped.recycle()
                            }
                        }
                    },
                    onResetCrop = {
                        crop = CropSettings()
                        status = "Обрезка сброшена"
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            AstroExpandableSection(
                title = "Тон, цвет и резкость",
                modifier = Modifier.padding(top = 8.dp),
                initiallyExpanded = true
            ) {
                EditorSlider(
                    title = "Яркость",
                    value = adjustments.brightness,
                    valueRange = -100f..100f,
                    valueLabel = adjustments.brightness.toInt().toString(),
                    onValueChange = { adjustments = adjustments.copy(brightness = it) }
                )
                EditorSlider(
                    title = "Контраст",
                    value = adjustments.contrast,
                    valueRange = -100f..100f,
                    valueLabel = adjustments.contrast.toInt().toString(),
                    onValueChange = { adjustments = adjustments.copy(contrast = it) }
                )
                EditorSlider(
                    title = "Гамма",
                    value = adjustments.gamma,
                    valueRange = 0.5f..2.5f,
                    valueLabel = String.format(locale, "%.2f", adjustments.gamma),
                    onValueChange = { adjustments = adjustments.copy(gamma = it) }
                )
                EditorSlider(
                    title = "Чёрная точка",
                    value = adjustments.blackPoint,
                    valueRange = 0f..100f,
                    valueLabel = adjustments.blackPoint.toInt().toString(),
                    onValueChange = { adjustments = adjustments.copy(blackPoint = it) }
                )
                EditorSlider(
                    title = "Белая точка",
                    value = adjustments.whitePoint,
                    valueRange = 155f..255f,
                    valueLabel = adjustments.whitePoint.toInt().toString(),
                    onValueChange = { adjustments = adjustments.copy(whitePoint = it) }
                )
                EditorSlider(
                    title = "Насыщенность",
                    value = adjustments.saturation,
                    valueRange = 0f..200f,
                    valueLabel = "${adjustments.saturation.toInt()}%",
                    onValueChange = { adjustments = adjustments.copy(saturation = it) }
                )
                EditorSlider(
                    title = "Резкость",
                    value = adjustments.sharpness,
                    valueRange = 0f..100f,
                    valueLabel = adjustments.sharpness.toInt().toString(),
                    onValueChange = { adjustments = adjustments.copy(sharpness = it) }
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AstroPrimaryButton(
                        onClick = {
                            adjustments = ImageAdjustments()
                            crop = CropSettings()
                            autoAdjustmentSnapshot = null
                            status = "Настройки сброшены"
                        },
                        enabled = !saving,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 52.dp)
                    ) {
                        Text("Сброс")
                    }
                    AstroPrimaryButton(
                        onClick = {
                            val bitmap = original ?: return@AstroPrimaryButton
                            coroutineScope.launch {
                                val automatic = editor.autoAdjustments(bitmap)
                                if (automatic != null) {
                                    adjustments = automatic
                                    autoAdjustmentSnapshot = automatic
                                    showOriginal = false
                                    status = "Авторастяжение применено"
                                } else {
                                    status = "Не удалось применить автонастройку"
                                }
                            }
                        },
                        enabled = original != null && !saving,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 52.dp)
                    ) {
                        Text("Авто")
                    }
                }
            }
        }

        if (adjustments.blackPoint > 24f) {
            Text(
                text = "Риск потери слабых деталей: чёрная точка слишком высокая.",
                modifier = Modifier.padding(top = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.warning
            )
        }
        if (original != null && !nativeCropValid) {
            Text(
                text = "Для сохранения после обрезки нужно не меньше 200×200 пикселей.",
                modifier = Modifier.padding(top = 6.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.warning
            )
        }
        AstroPrimaryButton(
            onClick = {
                if (original == null) return@AstroPrimaryButton
                saving = true
                status = "Сохранение..."
                coroutineScope.launch {
                    val result = editor.saveEditedCopy(
                        session = session,
                        source = source,
                        adjustments = adjustments,
                        crop = crop
                    )
                    saving = false
                    status = result.fold(
                        onSuccess = {
                            onSaved()
                            buildString {
                                append("Сохранено: ${it.fileName}")
                                append("\nРазмер: ${it.width}×${it.height}")
                                if (!it.sessionInfoUpdated) {
                                    append("\nНе удалось обновить сведения сессии.")
                                }
                            }
                        },
                        onFailure = {
                            it.message ?: "Не удалось сохранить результат"
                        }
                    )
                }
            },
            enabled = original != null && processed != null && nativeCropValid && !saving,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(top = 8.dp)
        ) {
            Text(if (saving) "Сохранение..." else "Сохранить копию")
        }
        if (saving) {
            LinearProgressIndicator(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp)
            )
        }
        status?.let {
            Text(
                text = it,
                modifier = Modifier.padding(top = 8.dp),
                color = if (
                    it.startsWith("Не удалось") ||
                    it.startsWith("Редактор поддерживает")
                ) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.tertiary
                }
            )
        }
    }
}

@Composable
private fun EditorCropBlock(
    crop: CropSettings,
    finalWidth: Int,
    finalHeight: Int,
    enabled: Boolean,
    onCropChanged: (CropSettings) -> Unit,
    onAutoCrop: () -> Unit,
    onResetCrop: () -> Unit,
    modifier: Modifier = Modifier
) {
    val locale = LocalConfiguration.current.locales[0]
    Column(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.medium)
            .padding(10.dp)
    ) {
        Text(
            text = "Обрезка",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
        Text(
            text = "Итоговый размер: ${finalWidth}×${finalHeight} px",
            modifier = Modifier.padding(top = 3.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        EditorSlider(
            title = "Слева",
            value = crop.leftPercent,
            valueRange = 0f..30f,
            valueLabel = String.format(locale, "%.1f%%", crop.leftPercent),
            onValueChange = { onCropChanged(crop.copy(leftPercent = it)) },
            enabled = enabled
        )
        EditorSlider(
            title = "Справа",
            value = crop.rightPercent,
            valueRange = 0f..30f,
            valueLabel = String.format(locale, "%.1f%%", crop.rightPercent),
            onValueChange = { onCropChanged(crop.copy(rightPercent = it)) },
            enabled = enabled
        )
        EditorSlider(
            title = "Сверху",
            value = crop.topPercent,
            valueRange = 0f..30f,
            valueLabel = String.format(locale, "%.1f%%", crop.topPercent),
            onValueChange = { onCropChanged(crop.copy(topPercent = it)) },
            enabled = enabled
        )
        EditorSlider(
            title = "Снизу",
            value = crop.bottomPercent,
            valueRange = 0f..30f,
            valueLabel = String.format(locale, "%.1f%%", crop.bottomPercent),
            onValueChange = { onCropChanged(crop.copy(bottomPercent = it)) },
            enabled = enabled
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            AstroPrimaryButton(
                onClick = onAutoCrop,
                enabled = enabled,
                modifier = Modifier.weight(1f)
            ) {
                Text("Автообрезка")
            }
            AstroTextButton(
                onClick = onResetCrop,
                enabled = enabled,
                modifier = Modifier.weight(1f)
            ) {
                Text("Сбросить обрезку")
            }
        }
        Text(
            text = "Максимум 30% на сторону, минимум результата 200×200 px.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun EditorHistogramBlock(
    metrics: EditorImageMetrics?,
    showingOriginal: Boolean,
    autoDataAlreadyLost: Boolean,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.medium)
            .padding(10.dp)
    ) {
        Text(
            text = "Гистограмма • ${if (showingOriginal) "До" else "После"}",
            fontWeight = FontWeight.Bold
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(86.dp)
                .padding(top = 5.dp)
                .background(Color.Black)
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val data = metrics ?: return@Canvas
                val barWidth = size.width / data.histogram.size
                data.histogram.forEachIndexed { index, value ->
                    val barHeight = size.height * value.coerceIn(0f, 1f)
                    drawLine(
                        color = AstroColors.Secondary,
                        start = Offset(
                            index * barWidth + barWidth / 2f,
                            size.height
                        ),
                        end = Offset(
                            index * barWidth + barWidth / 2f,
                            size.height - barHeight
                        ),
                        strokeWidth = (barWidth * 0.7f).coerceAtLeast(1f)
                    )
                }
                if (
                    data.clippedBlackPercent >
                    EditorImageMetrics.CLIPPING_WARNING_PERCENT
                ) {
                    drawRect(
                        color = AstroColors.Error,
                        size = androidx.compose.ui.geometry.Size(5.dp.toPx(), size.height)
                    )
                }
                if (
                    data.clippedWhitePercent >
                    EditorImageMetrics.CLIPPING_WARNING_PERCENT
                ) {
                    drawRect(
                        color = AstroColors.Warning,
                        topLeft = Offset(size.width - 5.dp.toPx(), 0f),
                        size = androidx.compose.ui.geometry.Size(5.dp.toPx(), size.height)
                    )
                }
            }
        }
        metrics?.let { data ->
            Text(
                text = String.format(
                    Locale.getDefault(),
                    "Средняя: %.1f • Тени: %.1f%% • Света: %.1f%%\n" +
                        "Чёрный клиппинг: %.2f%% • Белый: %.2f%%",
                    data.averageBrightness,
                    data.shadowPercent,
                    data.highlightPercent,
                    data.clippedBlackPercent,
                    data.clippedWhitePercent
                ),
                modifier = Modifier.padding(top = 5.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            data.warnings().forEach { warning ->
                Text(
                    text = warning,
                    modifier = Modifier.padding(top = 3.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (
                        warning == "Тональный диапазон выглядит нормально."
                    ) {
                        MaterialTheme.colorScheme.tertiary
                    } else {
                        MaterialTheme.colorScheme.warning
                    }
                )
            }
            if (autoDataAlreadyLost) {
                Text(
                    text = "Авто улучшило изображение, но часть данных уже потеряна.",
                    modifier = Modifier.padding(top = 4.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.warning
                )
            }
        } ?: Text(
            text = "Расчёт гистограммы…",
            modifier = Modifier.padding(top = 5.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun EditorSlider(
    title: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    valueLabel: String,
    onValueChange: (Float) -> Unit,
    enabled: Boolean = true
) {
    Text(
        text = "$title: $valueLabel",
        modifier = Modifier.padding(top = 10.dp),
        fontWeight = FontWeight.SemiBold
    )
    Slider(
        value = value,
        onValueChange = onValueChange,
        valueRange = valueRange,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth()
    )
}

internal val EDITOR_PRESETS = listOf(
    EditorPreset(
        name = "Звёзды — заметно",
        description = "Выраженный контраст и резкость как после ручного улучшения перед публикацией.",
        adjustments = ImageAdjustments(
            contrast = 35f,
            gamma = 1.25f,
            whitePoint = 245f,
            saturation = 110f,
            sharpness = 40f
        )
    ),
    EditorPreset(
        name = "Звёзды — максимум",
        description = "Самый сильный вариант: слабые точки заметнее, но шум тоже может усилиться.",
        adjustments = ImageAdjustments(
            brightness = 3f,
            contrast = 45f,
            gamma = 1.35f,
            whitePoint = 235f,
            saturation = 115f,
            sharpness = 55f
        )
    ),
    EditorPreset(
        name = "Городское небо",
        description = "Сильнее затемняет засветку, сохраняет цвет и подчёркивает звёзды.",
        adjustments = ImageAdjustments(
            brightness = -5f,
            contrast = 38f,
            gamma = 1.30f,
            blackPoint = 4f,
            whitePoint = 245f,
            saturation = 92f,
            sharpness = 34f
        )
    ),
    EditorPreset(
        name = "Луна",
        description = "Сдерживает яркие области и усиливает детали диска без подъёма фона.",
        adjustments = ImageAdjustments(
            brightness = -6f,
            contrast = 40f,
            gamma = 0.92f,
            whitePoint = 238f,
            saturation = 82f,
            sharpness = 48f
        )
    )
)
