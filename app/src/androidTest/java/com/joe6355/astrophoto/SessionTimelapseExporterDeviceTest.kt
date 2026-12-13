package com.joe6355.astrophoto

import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.core.net.toUri
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.zip.CRC32
import com.joe6355.astrophoto.processing.jpeg.v2.analysis.JpegStarDetector
import com.joe6355.astrophoto.processing.jpeg.v2.memory.JpegMemoryBudget
import com.joe6355.astrophoto.processing.jpeg.v2.model.SkyMask
import com.joe6355.astrophoto.processing.jpeg.v2.storage.ResultCandidateStore
import com.joe6355.astrophoto.processing.jpeg.v2.storage.TemporaryPipelineFiles
import kotlin.random.Random
import kotlin.system.measureTimeMillis

@RunWith(AndroidJUnit4::class)
class SessionTimelapseExporterDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val folderName = "timelapse_test_${UUID.randomUUID()}"
    private var resultUri: Uri? = null

    @After
    fun cleanUp() {
        resultUri?.let { context.contentResolver.delete(it, null, null) }
        val collection = MediaStore.Files.getContentUri("external")
        val basePath = "${Environment.DIRECTORY_PICTURES}/AstroPhoto/$folderName/"
        context.contentResolver.query(
            collection,
            arrayOf(MediaStore.Files.FileColumns._ID),
            "${MediaStore.Files.FileColumns.RELATIVE_PATH} LIKE ?",
            arrayOf("$basePath%"),
            null
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                context.contentResolver.delete(
                    ContentUris.withAppendedId(collection, cursor.getLong(0)),
                    null,
                    null
                )
            }
        }
    }

    @Test
    fun exportsPlayableMp4WithCorrectOrientation() = runBlocking {
        repeat(3) { index -> insertTestJpeg(index + 1) }
        val session = SessionSummary(
            folderName = folderName,
            sessionName = "Device test",
            relativePath = "Pictures/AstroPhoto/$folderName/",
            createdAtMillis = System.currentTimeMillis(),
            lightsJpeg = 3,
            darksJpeg = 0,
            totalSizeBytes = 0,
            infoContent = ""
        )

        val result = SessionTimelapseExporter(context).export(session, fps = 2).getOrThrow()
        val uri = assertNotNull(result.contentUri).let { result.contentUri!!.toUri() }
        resultUri = uri
        assertTrue(result.sizeBytes > 0)
        assertEquals(3, result.frameCount)

        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            assertEquals(
                "320",
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            )
            assertEquals(
                "240",
                retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            )
            val frame = retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            assertNotNull(frame)
            frame!!
            val top = frame.getPixel(frame.width / 2, frame.height / 4)
            val bottom = frame.getPixel(frame.width / 2, frame.height * 3 / 4)
            assertTrue("Верх видео должен оставаться красным", Color.red(top) > Color.blue(top))
            assertTrue("Низ видео должен оставаться синим", Color.blue(bottom) > Color.red(bottom))
            frame.recycle()
        } finally {
            retriever.release()
        }
    }

    @Test
    fun mixedSizesAndRotationSurviveTextureReuseAndSuspendingProgress() = runBlocking {
        insertTestJpeg(1)
        val file = File.createTempFile("timelapse-rotation-", ".jpg", context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(480, 640, Bitmap.Config.ARGB_8888)
            val pixels = IntArray(480 * 640) { if (it % 480 < 240) Color.GREEN else Color.MAGENTA }
            bitmap.setPixels(pixels, 0, 480, 0, 0, 480, 640)
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            bitmap.recycle()
            insertTestJpeg(2, file.readBytes())
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                saveAttributes()
            }
            insertTestJpeg(3, file.readBytes())
        } finally {
            file.delete()
        }

        val session = SessionSummary(folderName, "Mixed", "Pictures/AstroPhoto/$folderName/",
            System.currentTimeMillis(), 3, 0, 0, "")
        val result = SessionTimelapseExporter(context).export(session, fps = 2) { delay(5) }.getOrThrow()
        val uri = checkNotNull(result.contentUri).toUri()
        resultUri = uri
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            fun verifyFrame(time: Long, verify: (Bitmap) -> Unit) {
                val frame = checkNotNull(retriever.getFrameAtTime(time, MediaMetadataRetriever.OPTION_CLOSEST))
                try {
                    assertEquals(320, frame.width)
                    assertEquals(240, frame.height)
                    verify(frame)
                } finally {
                    frame.recycle()
                }
            }
            verifyFrame(0L) { assertTrue(Color.red(it.getPixel(160, 60)) > 180) }
            verifyFrame(500_000L) {
                assertTrue(Color.green(it.getPixel(105, 120)) > 180)
                assertTrue(Color.green(it.getPixel(45, 120)) < 40)
                assertTrue(Color.blue(it.getPixel(215, 120)) > 180)
            }
            verifyFrame(1_000_000L) {
                assertTrue(Color.green(it.getPixel(160, 60)) > 180)
                assertTrue(Color.blue(it.getPixel(160, 180)) > 180)
            }
        } finally {
            retriever.release()
        }
    }

    /** Opt-in comparison on identical synthetic inputs. Times are observations, never pass criteria. */
    @Test
    fun compareMediaStages() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("mediaTiming") == "true")
        val w = 1280
        val h = 960
        val random = Random(381)
        val pixels = IntArray(w * h) { Color.rgb(30, 30, 30) + random.nextInt(10) * 0x010101 }
        repeat(800) {
            val offset = random.nextInt(6, h - 6) * w + random.nextInt(6, w - 6)
            for (dy in -2..2) for (dx in -2..2) {
                val value = 35 + 155 / (1 + dx * dx + dy * dy)
                pixels[offset + dy * w + dx] = Color.rgb(value, value, value)
            }
        }
        val bitmap = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
        val jpeg = ByteArrayOutputStream().also {
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it))
        }.toByteArray()
        bitmap.recycle()
        repeat(12) { insertTestJpeg(it + 1, jpeg) }
        val session = SessionSummary(folderName, "Timing", "Pictures/AstroPhoto/$folderName/",
            System.currentTimeMillis(), 12, 0, 0, "")
        val image = ArgbPixelImage(w, h, pixels)
        val mask = SkyMask.full(w, h)
        val matcher = openPhotoStarMatcher(context.assets)
        val detector = JpegStarDetector()
        val budget = JpegMemoryBudget.current()
        var reference: Pair<Int, Long>? = null
        repeat(6) { round ->
            TemporaryPipelineFiles.create(context.cacheDir).use { files ->
                val start = System.nanoTime()
                val stars = detector.detect(image, mask, 176, useLocalBackground = true).stars
                val detect = (System.nanoTime() - start) / 1_000_000
                assertEquals(176, stars.size)
                val solve = measureTimeMillis {
                    check(matcher.solve(stars, w, h, 28.0) == null)
                }
                val frames = mutableListOf<TiledManualFrame>()
                val decode = measureTimeMillis {
                    repeat(4) { i ->
                        val file = cacheOrientedJpeg({ jpeg.inputStream() }, files, "timing-$i", budget)
                        frames += TiledManualFrame(file, AlignmentShift.Zero, i)
                    }
                }
                val stackStart = System.nanoTime()
                val output = TiledManualStacking.integrate(frames, ManualAlignedStackMode.AVERAGE,
                    ResultCandidateStore(files), budget) { _, _ -> }
                val stack = (System.nanoTime() - stackStart) / 1_000_000
                val crc = CRC32().apply { update(output.file.readBytes()) }.value
                val signature = stars.hashCode() to crc
                if (reference == null) reference = signature else assertEquals(reference, signature)
                val video = measureTimeMillis {
                    val result = SessionTimelapseExporter(context).export(session, fps = 5).getOrThrow()
                    resultUri = checkNotNull(result.contentUri).toUri()
                    assertEquals(12, result.frameCount)
                }
                context.contentResolver.delete(checkNotNull(resultUri), null, null)
                resultUri = null
                Log.i("AstroTiming", "round=$round detect=$detect solve=$solve decode=$decode " +
                    "stack=$stack video=$video stars=${stars.hashCode()} crc=$crc")
            }
        }
    }

    private fun insertTestJpeg(number: Int, jpeg: ByteArray? = null) {
        val resolver = context.contentResolver
        val relativePath =
            "${Environment.DIRECTORY_PICTURES}/AstroPhoto/$folderName/Lights/JPEG/"
        val uri = resolver.insert(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "frame_$number.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        ) ?: error("Не удалось создать тестовый JPEG")
        try {
            if (jpeg != null) {
                checkNotNull(resolver.openOutputStream(uri, "w")).use { it.write(jpeg) }
            } else {
                val bitmap = Bitmap.createBitmap(320, 240, Bitmap.Config.ARGB_8888)
                val pixels = IntArray(320 * 240) { index ->
                    if (index / 320 < 120) Color.RED else Color.BLUE
                }
                bitmap.setPixels(pixels, 0, 320, 0, 0, 320, 240)
                resolver.openOutputStream(uri, "w")?.use { output ->
                    check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, output))
                } ?: error("Не удалось записать тестовый JPEG")
                bitmap.recycle()
            }
            resolver.update(
                uri,
                ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) },
                null,
                null
            )
        } catch (error: Throwable) {
            resolver.delete(uri, null, null)
            throw error
        }
    }
}
