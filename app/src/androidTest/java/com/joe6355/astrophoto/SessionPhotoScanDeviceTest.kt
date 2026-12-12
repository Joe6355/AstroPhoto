package com.joe6355.astrophoto

import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.provider.MediaStore
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import com.joe6355.astrophoto.processing.jpeg.v2.registration.PerspectiveRotationGeometry
import com.joe6355.astrophoto.ui.theme.AstroPhotoTheme
import java.io.File
import java.util.UUID
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class SessionPhotoScanDeviceTest {
    @get:Rule(order = 0) val foreground = AstroUiForegroundRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<AstroUiTestActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun cancellingKeepsAnIndexedFrameAndRetrySkipsIt() {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val folder = "Session_QA_${UUID.randomUUID()}"
        val path = "Pictures/AstroPhoto/$folder/"
        val photos = mutableListOf<ImageSourceReference>()
        val resolver = context.contentResolver
        val sky = File.createTempFile("session-stars-", ".jpg", context.cacheDir)
        fun addPhoto(name: String, data: ByteArray, directory: String = "${path}Lights/JPEG/"): ImageSourceReference {
            val uri = checkNotNull(resolver.insert(processedImagesCollection(), ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.RELATIVE_PATH, directory)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }))
            val photo = ImageSourceReference(name, directory, uri.toString(), null)
            photos += photo
            resolver.openOutputStream(uri)!!.use { it.write(data) }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            return photo
        }

        try {
            makeStarField(context, sky)
            val starBytes = sky.readBytes()
            val first = addPhoto("001.jpg", starBytes)
            val second = addPhoto("002.jpg", starBytes)
            addPhoto("003.jpg", byteArrayOf(1))
            addPhoto("dark.jpg", starBytes, "${path}Darks/JPEG/")
            addPhoto("cropped.jpg", starBytes, "${path}Lights/Cropped/")
            addPhoto("other-session.jpg", starBytes, "Pictures/AstroPhoto/${folder.replaceFirst('_', '-')}/Lights/JPEG/")
            val session = SessionSummary(folder, "Тест распознавания", path, 0, 3, 1, 0, "")
            runBlocking {
                val updates = mutableListOf<SessionPhotoScanProgress>()
                val scan = launch {
                    scanSessionPhotos(context, session) { progress ->
                        updates += progress
                        if (progress.checked == 1) cancel()
                    }
                }
                scan.join()
                assertTrue(scan.isCancelled)
                assertEquals(listOf(SessionPhotoScanProgress(3), SessionPhotoScanProgress(3, indexed = 1)), updates)
                val partial = PhotoFigureJournal.matches(context, PlannerTarget.M82, listOf(session))
                    .filter { it.photo.relativePath == first.relativePath }
                assertEquals(listOf(first.providerUri), partial.map { it.photo.providerUri })
            }
            var resultAds = 0
            compose.setContent {
                AstroPhotoTheme {
                    SessionPhotoScanDialog(session, onShowResultAd = { source ->
                        assertTrue(source.isAttachedToWindow && source.hasWindowFocus())
                        resultAds++
                    }) {}
                }
            }
            compose.runOnIdle { assertEquals(0, resultAds) }
            compose.onNodeWithText("Начать").performClick()
            compose.waitUntil(30_000) {
                compose.onAllNodesWithText("Распознавание завершено").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Проверено 3 из 3").assertIsDisplayed()
            compose.onNodeWithText("Уже в журнале · 1").assertIsDisplayed()
            compose.onNodeWithText("Кадров с новыми объектами · 1").assertIsDisplayed()
            compose.onNodeWithText("Недоступные кадры · 1").assertIsDisplayed()
            compose.runOnIdle { assertEquals(1, resultAds) }
            runBlocking {
                val found = PhotoFigureJournal.matches(context, PlannerTarget.M82, listOf(session))
                    .filter { it.photo.relativePath == first.relativePath }
                assertEquals(listOf(first.providerUri, second.providerUri), found.map { it.photo.providerUri })
            }
        } finally {
            photos.forEach {
                PhotoFigureJournal.record(context, it, emptySet())
                resolver.delete(android.net.Uri.parse(it.providerUri), null, null)
            }
            sky.delete()
        }
    }

}

internal fun makeStarField(context: android.content.Context, jpeg: File) {
    val width = 720
    val height = 960
    val centre = skyRay(90.0 - 193.0, 57.0)
    val right = (centre cross StarRay(0.0, 0.0, 1.0)).unit()
    val up = right cross centre
    val focal = PerspectiveRotationGeometry.from35mmEquivalent(width, height, 28.0)!!.focalPixels
    val directions = StarAlignmentCatalogue.read(context.assets.open(StarAlignmentCatalogue.ASSET)).equatorial
    val pixels = IntArray(width * height) { Color.rgb(9, 9, 9) }
    val points = directions.asSequence().mapNotNull { star ->
        val depth = star dot centre
        if (depth < 0.7) return@mapNotNull null
        val x = width / 2.0 + focal * (star dot right) / depth
        val y = height / 2.0 - focal * (star dot up) / depth
        (x to y).takeIf { x > 5 && x < width - 6 && y > 5 && y < height - 6 }
    }.take(60)
    points.forEachIndexed { index, (x, y) ->
        for (row in y.roundToInt() - 5..y.roundToInt() + 5) {
            for (col in x.roundToInt() - 5..x.roundToInt() + 5) {
                val distance = (col - x) * (col - x) + (row - y) * (row - y)
                val shade = (9 + (241 - (index + 1) * 2.2) * exp(-distance / 2.9)).toInt()
                val pixel = row * width + col
                if (shade > Color.red(pixels[pixel])) pixels[pixel] = Color.rgb(shade, shade, shade)
            }
        }
    }
    val bitmap = Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    try {
        jpeg.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 98, it)) }
        ExifInterface(jpeg).apply {
            setAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, "28")
            saveAttributes()
        }
    } finally {
        bitmap.recycle()
    }
}
