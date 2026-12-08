package com.joe6355.astrophoto

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import com.joe6355.astrophoto.ui.theme.AstroPhotoTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.UUID

class PhotoAnnotationWorkflowDeviceTest {
    @get:Rule(order = 0) val foregroundRule = AstroUiForegroundRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<AstroUiTestActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun fullSizeExportBakesInOrientationAndCanOmitIndividualNames() {
        val sourceFile = File.createTempFile("qa-photo-export-", ".jpg", context.cacheDir)
        val width = 1408
        val height = 1056
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(Color.rgb(30, 30, 30))
            sourceFile.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it)) }
        } finally { bitmap.recycle() }
        ExifInterface(sourceFile).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        val sourceHash = hash(sourceFile)
        val source = ImageSourceReference(sourceFile.name, null, null, sourceFile.absolutePath)
        val first = PhotoPoint(0.2f, 0.25f)
        val middle = PhotoPoint(0.8f, 0.25f)
        val figure = PhotoSkyFigure("Кассиопея", listOf(PhotoSkyLine(first, middle),
            PhotoSkyLine(middle, PhotoPoint(0.8f, 0.55f))))
        val galaxy = PhotoSkyObject(PlannerTarget.M82, PhotoPoint(0.75f, 0.7f))
        val solution = PhotoStarSolution(StarRay(0.0, 0.0, -1.0), 3,
            listOf(PhotoStarLabel(0.4f, 0.8f, "Шедар")), listOf(figure), listOf(galaxy))
        try {
            runBlocking {
                val figuresOnly = renderAnnotatedJpeg(context, source, solution, includeStars = false)
                try {
                    val named = renderAnnotatedJpeg(context, source, solution, includeStars = true, includeObjects = true)
                    try {
                        val output = BitmapFactory.decodeFile(figuresOnly.path)!!
                        val withNames = BitmapFactory.decodeFile(named.path)!!
                        try {
                            assertEquals(height, output.width)
                            assertEquals(width, output.height)
                            val linePixel = output.getPixel(height * 3 / 4, width / 2)
                            assertTrue(Color.green(linePixel) > Color.red(linePixel) + 30)
                            val starX = (height * 0.2f).toInt()
                            val starY = (width * 0.4f).toInt()
                            val spot = starX - 12..starX + 12
                            assertTrue(spot.any { Color.blue(withNames.getPixel(it, starY)) > 115 })
                            assertTrue(spot.none { Color.blue(output.getPixel(it, starY)) > 115 })
                            val objectX = (height * (1 - galaxy.point.y)).toInt()
                            val objectY = (width * galaxy.point.x).toInt()
                            assertTrue(hasGoldMarker(withNames, objectX, objectY))
                            assertFalse(hasGoldMarker(output, objectX, objectY))
                        } finally { output.recycle(); withNames.recycle() }
                        if (Build.VERSION.SDK_INT >= 29) {
                            val saved = saveAnnotatedJpeg(context, named, "${UUID.randomUUID()}_qa.jpg")
                            try {
                                val bytes = context.contentResolver.openInputStream(saved)!!.use { it.readBytes() }
                                assertArrayEquals(named.readBytes(), bytes)
                            } finally { context.contentResolver.delete(saved, null, null) }
                        }
                    } finally { named.delete() }
                } finally { figuresOnly.delete() }
            }
            assertArrayEquals(sourceHash, hash(sourceFile))
        } finally { sourceFile.delete() }
    }

    @Test fun journalOpensARecognisedPhotoAndShowsItsSession() {
        val fixture = File.createTempFile("journal-frame-", ".jpg", context.cacheDir)
        fixture.writeBytes(byteArrayOf(1)) // The index checks access without decoding the image.
        val folder = "Session_QA_${UUID.randomUUID()}"
        val source = ImageSourceReference(fixture.name, "Pictures/AstroPhoto/$folder/Lights/JPEG/", null, fixture.path)
        val session = SessionSummary(folder, "Проверочная съёмка", "Pictures/AstroPhoto/$folder/", 0, 1, 0, 0, "")
        val figure = "Кассиопея"
        try {
            PhotoFigureJournal.record(context, source, setOf(figure))
            assertTrue(PhotoFigureJournal.entries(context).any { it.photo == source && figure in it.figures })
            var opened: Pair<ImageSourceReference, String>? = null
            compose.setContent {
                AstroPhotoTheme {
                    PhotoFigureJournalDialog(listOf(session), onOpen = { photo, name -> opened = photo to name }) {}
                }
            }
            compose.waitUntil(10_000) { compose.onAllNodesWithText(figure).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(figure).performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText(session.sessionName).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(session.sessionName).assertIsDisplayed()
            compose.onNodeWithText(source.displayName).performClick()
            compose.runOnIdle { assertEquals(source to figure, opened) }
        } finally {
            PhotoFigureJournal.record(context, source, emptySet())
            fixture.delete()
        }
    }

    private fun hash(file: File): ByteArray = MessageDigest.getInstance("SHA-256").digest(file.readBytes())

    private fun hasGoldMarker(image: Bitmap, x: Int, y: Int): Boolean = (x - 18..x + 18).any { sample ->
        val color = image.getPixel(sample, y)
        Color.red(color) > Color.green(color) + 15 && Color.green(color) > Color.blue(color) + 25
    }
}
