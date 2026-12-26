package com.joe6355.astrophoto

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import com.joe6355.astrophoto.processing.jpeg.v2.memory.JpegMemoryBudget
import com.joe6355.astrophoto.processing.jpeg.v2.memory.RuntimeHeapSnapshot
import com.joe6355.astrophoto.processing.jpeg.v2.output.PngStreamEncoder
import com.joe6355.astrophoto.processing.jpeg.v2.storage.TemporaryPipelineFiles
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class StarTrailsDeviceTest {
    private val cache get() = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
    private val width = 208
    private val height = 601

    private fun sample(x: Int, y: Int, rotate: Boolean = false, extraRows: Int = 0): SessionFrame {
        val temp = File.createTempFile("trail-test-", ".jpg", cache)
        val image = if (rotate) Bitmap.createBitmap(height, width, Bitmap.Config.ARGB_8888)
            else Bitmap.createBitmap(width, height + extraRows, Bitmap.Config.ARGB_8888)
        try {
            image.eraseColor(Color.rgb(4, 6, 8))
            val paint = Paint().apply { color = Color.WHITE }
            Canvas(image).drawCircle((if (rotate) y else x).toFloat(),
                (if (rotate) width - 1 - x else y).toFloat(), 6f, paint)
            temp.outputStream().use { check(image.compress(Bitmap.CompressFormat.JPEG, 99, it)) }
            if (rotate) ExifInterface(temp.absolutePath).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }
        } finally { image.recycle() }
        return SessionFrame(temp.name, temp.name, SessionFrameCategory.LIGHTS_JPEG, temp.length(),
            1, temp.name, null, temp.absolutePath)
    }

    private fun source(frame: SessionFrame) = File(checkNotNull(frame.filePath)).inputStream()

    @Test fun exifAndMultiStripBlendingMatchInMemoryAndOnDisk() = runBlocking {
        val frames = listOf(sample(20, 32), sample(69, 518, rotate = true), sample(167, 544))
        try {
            suspend fun render(disk: Boolean) = TemporaryPipelineFiles.create(cache).use { files ->
                val heap = (if (disk) 8L else 256L) * 1024 * 1024
                val budget = JpegMemoryBudget(RuntimeHeapSnapshot(heap, 0, 0))
                val steps = mutableListOf<Int>()
                renderStarTrails(frames, width, height, files, ::source, { step, total ->
                    assertEquals(3, total)
                    steps += step
                }, budget) { output ->
                    assertEquals(listOf(1, 2, 3), steps)
                    assertEquals(disk, files.file("star-trails.argb").exists())
                    assertEquals(width, output.width)
                    assertEquals(height, output.height)
                    val row = IntArray(width)
                    IntArray(width * height).also { pixels ->
                        for (y in 0 until height) {
                            output.readArgbRow(y, row)
                            row.copyInto(pixels, y * width)
                        }
                    }
                }
            }
            val ram = render(false)
            assertArrayEquals(ram, render(true))
            for ((x, y) in listOf(20 to 32, 69 to 518, 167 to 544)) {
                assertTrue(Color.red(ram[y * width + x]) > 220)
            }
            assertTrue(Color.red(ram[300 * width + 60]) < 12)
            frames.forEach { assertEquals(it.sizeBytes, File(it.filePath!!).length()) }
        } finally { frames.forEach { File(it.filePath!!).delete() } }
    }

    @Test fun stationaryForegroundAndRotatingTestStarsProduceContinuousArcs() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val example = File.createTempFile("trail-field-", ".jpg", cache)
        val sky = try {
            makeStarField(context, example)
            checkNotNull(BitmapFactory.decodeFile(example.absolutePath))
        } finally { example.delete() }
        val canvasBitmap = Bitmap.createBitmap(640, 640, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(canvasBitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val frames = List(81) { SessionFrame("$it", "frame-$it.jpg", SessionFrameCategory.LIGHTS_JPEG,
            0, it.toLong(), "", null, null) }
        // Feed only one synthetic exposure at a time through the production JPEG decoder.
        fun exposure(frame: SessionFrame): java.io.InputStream {
            canvas.drawColor(Color.rgb(9, 9, 9))
            canvas.save()
            canvas.rotate(frame.key.toInt() * .25f, 320f, 320f)
            canvas.drawBitmap(sky, -40f, -160f, paint)
            paint.color = Color.WHITE
            canvas.drawCircle(520f, 320f, 2.5f, paint)
            canvas.restore()
            paint.color = Color.rgb(10, 10, 10)
            canvas.drawRect(0f, 590f, 640f, 640f, paint)
            paint.color = Color.WHITE
            canvas.drawRect(28f, 614f, 36f, 622f, paint)
            val out = ByteArrayOutputStream()
            check(canvasBitmap.compress(Bitmap.CompressFormat.JPEG, 98, out))
            return out.toByteArray().inputStream()
        }
        try {
            TemporaryPipelineFiles.create(cache).use { files ->
                renderStarTrails(frames, 640, 640, files, ::exposure, onProgress = { _, _ -> }) { output ->
                    val row = IntArray(640)
                    for (step in 0..160) {
                        val angle = Math.toRadians(step / 8.0)
                        output.readArgbRow(Math.round(320 + 200 * Math.sin(angle)).toInt(), row)
                        val x = Math.round(320 + 200 * Math.cos(angle)).toInt()
                        assertTrue("Gap at sample $step", Color.red(row[x]) > 180)
                    }
                    output.readArgbRow(618, row)
                    assertTrue(Color.red(row[32]) > 230)
                    assertTrue(row.drop(50).all { Color.red(it) < 30 })
                    if (InstrumentationRegistry.getArguments().getString("skyReport") == "1") {
                        File(context.getExternalFilesDir(null), "sky-trails-synthetic.png").outputStream().use {
                            PngStreamEncoder.encode(output, it)
                        }
                    }
                }
            }
        } finally { sky.recycle(); canvasBitmap.recycle() }
    }

    @Test fun invalidInputsAndCancellationPublishNothingAndReleaseTemporaryStorage() = runBlocking {
        val one = sample(10, 10)
        val two = sample(20, 20, extraRows = 1)
        try {
            suspend fun rejected(frames: List<SessionFrame>, cancel: Boolean = false) {
                val files = TemporaryPipelineFiles.create(cache)
                var published = false
                val error = runCatching {
                    files.use {
                        renderStarTrails(frames, width, height, files, ::source, onProgress = { _, _ ->
                            if (cancel) throw CancellationException("Test")
                        }) { published = true }
                    }
                }.exceptionOrNull()
                assertFalse(published)
                assertFalse(files.directory.exists())
                if (cancel) assertTrue(error is CancellationException) else assertTrue(error is IllegalArgumentException)
            }
            rejected(listOf(one))
            rejected(listOf(one, two.copy(category = SessionFrameCategory.DARKS_JPEG)))
            rejected(listOf(one, two))
            rejected(listOf(one, two), cancel = true)
        } finally { File(one.filePath!!).delete(); File(two.filePath!!).delete() }
    }
}
