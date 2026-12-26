package com.joe6355.astrophoto

import com.joe6355.astrophoto.processing.jpeg.v2.memory.ImageAllocationEstimate
import com.joe6355.astrophoto.processing.jpeg.v2.memory.JpegMemoryBudget
import com.joe6355.astrophoto.processing.jpeg.v2.output.ArgbArrayPngSource
import com.joe6355.astrophoto.processing.jpeg.v2.output.PngImageSource
import com.joe6355.astrophoto.processing.jpeg.v2.output.requireValidPngDimensions
import com.joe6355.astrophoto.processing.jpeg.v2.storage.FileBackedImageReader
import com.joe6355.astrophoto.processing.jpeg.v2.storage.FileBackedImageWriter
import com.joe6355.astrophoto.processing.jpeg.v2.storage.TemporaryPipelineFiles
import java.io.InputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Lighten blend in the stationary sensor frame. Each channel retains its brightest
 * observed value, without adding sky backgrounds or inventing pixels between shots.
 */
internal fun lightenTrailTile(
    base: IntArray, stride: Int, left: Int, top: Int, width: Int, height: Int, next: IntArray
) {
    for (row in 0 until height) {
        var offset = (row + top) * stride + left
        var source = row * width
        repeat(width) {
            val a = base[offset]
            val b = next[source++]
            base[offset++] = -0x1000000 or maxOf(a and 0xff0000, b and 0xff0000) or
                maxOf(a and 0xff00, b and 0xff00) or maxOf(a and 0xff, b and 0xff)
        }
    }
}

/** At most one full-sized accumulator. All source JPEGs are decoded in bounded strips. */
internal suspend fun <T> renderStarTrails(
    frames: List<SessionFrame>,
    width: Int,
    height: Int,
    files: TemporaryPipelineFiles,
    open: (SessionFrame) -> InputStream?,
    onProgress: suspend (Int, Int) -> Unit,
    budget: JpegMemoryBudget = JpegMemoryBudget.current(),
    publish: suspend (PngImageSource) -> T
): T {
    require(frames.size >= 2 && frames.all { it.category == SessionFrameCategory.LIGHTS_JPEG }) {
        "Для треков нужно минимум два световых JPEG."
    }
    requireValidPngDimensions(width, height)
    val bytes = width.toLong() * height * 4
    val inMemory = budget.permits(ImageAllocationEstimate("star-trail-accumulator", bytes + 20L * 1024 * 1024))
    val accumulator = if (inMemory) IntArray(width * height) else null
    if (!inMemory) files.requireSpace(bytes)
    val disk = if (inMemory) null else FileBackedImageWriter(files.file("star-trails.argb"), width, height)
    disk.use { output ->
        // FileBackedImageReader.readTile reads ARGB rows without a pixel cache.
        output?.let { FileBackedImageReader(it.image, cachedRows = 1) }.use { previous ->
            var buffer = IntArray(0)
            for ((index, frame) in frames.withIndex()) {
                currentCoroutineContext().ensureActive()
                streamOrientedJpeg({ open(frame) }, files, "trail-input", JpegMemoryBudget.current(),
                    extraArgbBuffers = if (inMemory) 0 else 1, onProgress = { _, _ -> },
                    onSize = { w, h ->
                        require(w == width && h == height) {
                            "Размеры кадров различаются. Для треков выберите JPEG одного размера и ориентации."
                        }
                    }) { x, y, w, h, tile ->
                    if (accumulator != null) {
                        lightenTrailTile(accumulator, width, x, y, w, h, tile)
                    } else if (index == 0) {
                        checkNotNull(output).writeTile(x, y, w, h, tile)
                    } else {
                        if (buffer.size < w * h) buffer = IntArray(w * h)
                        checkNotNull(previous).readTile(x, y, w, h, buffer)
                        lightenTrailTile(buffer, w, 0, 0, w, h, tile)
                        checkNotNull(output).writeTile(x, y, w, h, buffer)
                    }
                }
                onProgress(index + 1, frames.size)
            }
        }
        currentCoroutineContext().ensureActive()
        if (accumulator != null) return publish(ArgbArrayPngSource(width, height, accumulator))
        return FileBackedImageReader(checkNotNull(output).finish(), cachedRows = 1).use { publish(it) }
    }
}
