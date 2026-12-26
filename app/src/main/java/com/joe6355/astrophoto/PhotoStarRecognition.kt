package com.joe6355.astrophoto

import android.content.res.AssetManager
import android.graphics.Bitmap
import com.joe6355.astrophoto.processing.jpeg.v2.analysis.JpegStarDetector
import com.joe6355.astrophoto.processing.jpeg.v2.model.SkyMask
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val PHOTO_STAR_TIMEOUT_MS = 16_000L

internal class PhotoStarRecognizer(assets: AssetManager) {
    private val matcher by lazy { openPhotoStarMatcher(assets) }

    suspend fun recognize(source: PhotoRegionSource, overview: Bitmap? = null): PhotoStarSolution? =
        withTimeoutOrNull(PHOTO_STAR_TIMEOUT_MS) {
            val image = withContext(Dispatchers.IO) {
                // A viewer already owns the same overview and continues drawing it.
                if (overview != null) overview.toArgbPixelImage() else {
                    val bitmap = source.overview().bitmap
                    try { bitmap.toArgbPixelImage() } finally { bitmap.recycle() }
                }
            }
            withContext(Dispatchers.Default) {
                val task = currentCoroutineContext()
                val stars = JpegStarDetector().detect(image, SkyMask.full(image.width, image.height),
                    maxStars = PHOTO_STAR_MAX_DETECTIONS, useLocalBackground = true,
                    checkCancelled = { task.ensureActive() }).stars
                if (stars.size < PHOTO_STAR_MIN_MATCHES) return@withContext null
                val catalogue = withContext(Dispatchers.IO) { matcher }
                catalogue.solve(stars, image.width, image.height, source.equivalentFocalLength) { task.ensureActive() }
            }
        }
}

internal fun openPhotoStarMatcher(assets: AssetManager): PhotoStarMatcher {
    val directions = StarAlignmentCatalogue.read(assets.open(StarAlignmentCatalogue.ASSET)).equatorial
    val patterns = PhotoStarPatterns.read(assets.open(PhotoStarPatterns.ASSET), directions.size)
    return PhotoStarMatcher(directions, patterns, photoStarNames(assets))
}

internal fun photoStarNames(assets: AssetManager): Map<Int, String> =
    assets.open("photo-star-names.tsv").bufferedReader().useLines { lines ->
        lines.associate { line ->
            val tab = line.indexOf('\t')
            line.substring(0, tab).toInt() to line.substring(tab + 1)
        }
    }

internal fun Bitmap.toArgbPixelImage(): ArgbPixelImage {
    val pixels = IntArray(width * height)
    getPixels(pixels, 0, width, 0, 0, width, height)
    return ArgbPixelImage(width, height, pixels)
}
