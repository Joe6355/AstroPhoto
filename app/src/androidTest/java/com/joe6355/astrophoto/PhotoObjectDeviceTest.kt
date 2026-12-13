package com.joe6355.astrophoto

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.IntSize
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import com.joe6355.astrophoto.ui.theme.AstroPhotoTheme
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class PhotoObjectDeviceTest {
    @get:Rule(order = 0) val foreground = AstroUiForegroundRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<AstroUiTestActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private fun fixture() = File.createTempFile("object-card-", ".jpg", context.cacheDir)
    private fun File.reference() = ImageSourceReference(name, null, null, path)

    @Test fun rotatedAndZoomedImageUsesOnlyVisibleMarkerAndLabelBounds() {
        val file = fixture()
        val bitmap = Bitmap.createBitmap(600, 600, Bitmap.Config.ARGB_8888)
        try {
            makeStarField(context, file)
            ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_ORIENTATION, "6")
                saveAttributes()
            }
            PhotoRegionSource.open(context, file.reference()).use { source ->
                val overlay = PhotoStarOverlay()
                val star = PhotoStarLabel(.5f, .5f, "Сириус", 0, StarRay(1.0, 0.0, 0.0), PlannerTarget.SIRIUS)
                val galaxy = PhotoSkyObject(PlannerTarget.M82, PhotoPoint(.6f, .6f))
                val solution = PhotoStarSolution(star.direction, 1, listOf(star), emptyList(), listOf(galaxy))
                val view = PhotoViewport(source.orientedSize, IntSize(600, 600), zoom = 2f)
                fun draw(names: Boolean, objects: Boolean) {
                    overlay.draw(Canvas(bitmap), solution, source, view, 600f, 600f, 1f, 12f,
                        includeStars = names, includeObjects = objects)
                }
                draw(true, true)
                assertEquals(star, overlay.markerAt(300f, 300f))
                assertEquals(star, overlay.markerAt(330f, 288f))
                assertEquals(galaxy, overlay.markerAt(180f, 390f))
                assertEquals(galaxy, overlay.markerAt(200f, 380f))
                draw(false, true)
                assertNull(overlay.markerAt(330f, 288f))
                assertNull(overlay.markerAt(300f, 300f))
                draw(true, false)
                assertNull(overlay.markerAt(180f, 390f))
                assertNull(overlay.markerAt(200f, 380f))
            }
        } finally { bitmap.recycle(); file.delete() }
    }

    @Test fun tapOnMeasuredStarOpensOtherFramesAndReturnsToOriginal() {
        val first = fixture()
        val second = fixture()
        val current = first.reference()
        val other = second.reference()
        try {
            makeStarField(context, first)
            first.copyTo(second, overwrite = true)
            val solution = runBlocking {
                PhotoRegionSource.open(context, current).use { checkNotNull(PhotoStarRecognizer(context.assets).recognize(it)) }
            }
            val star = solution.labels.first { it.target == null && !it.name.startsWith("HIP ") }
            val prefs = context.getSharedPreferences("astrophoto_photo_figures", 0)
            val old = JSONObject().put("name", second.name).put("file", second.path)
                .put("figures", JSONArray()).put("targets", JSONArray(listOf("M82")))
            prefs.edit().putString(second.path, old.toString()).apply()
            assertFalse(PhotoFigureJournal.isIndexed(context, other))
            val galaxy = solution.objects.single { it.target == PlannerTarget.M82 }
            runBlocking {
                assertTrue(PhotoFigureJournal.otherPhotos(context, galaxy, current, emptyList()).any { it.photo == other })
                assertTrue(PhotoFigureJournal.otherPhotos(context, star, current, emptyList()).none { it.photo == other })
            }
            PhotoFigureJournal.recordRecognition(context, other, solution)
            assertTrue(PhotoFigureJournal.isIndexed(context, other))
            compose.setContent { AstroPhotoTheme { SavedPhotoFrame(current, PlannerTarget.M82) {} } }
            compose.waitUntil(25_000) {
                compose.onAllNodes(hasContentDescription(star.name, substring = true)).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("photo-viewport").performTouchInput {
                val view = PhotoViewport(IntSize(720, 960), IntSize(width, height))
                click(view.translation + Offset(star.x * 720, star.y * 960) * view.scale)
            }
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("photo-object-kind").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(star.name).assertIsDisplayed()
            compose.onNodeWithText("Найти другие мои снимки").performScrollTo().performClick()
            val tag = "finder-frame-" + second.name
            compose.waitUntil(10_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("finder-frame-" + first.name).assertDoesNotExist()
            compose.onNodeWithTag(tag).performScrollTo().performClick()
            compose.onNodeWithTag("gallery-title").assertTextEquals(second.name)
            compose.onNodeWithTag("gallery-back").performClick()
            compose.onNodeWithContentDescription("Закрыть").performClick()
            compose.onNodeWithText(first.name).assertIsDisplayed()
        } finally {
            listOf(first, second).forEach {
                PhotoFigureJournal.record(context, it.reference(), emptySet())
                it.delete()
            }
        }
    }
}
