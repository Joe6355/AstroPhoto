package com.joe6355.astrophoto

import android.graphics.Bitmap
import android.content.ContentValues
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import android.provider.MediaStore
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.exifinterface.media.ExifInterface
import androidx.test.platform.app.InstrumentationRegistry
import com.joe6355.astrophoto.ui.theme.AstroPhotoTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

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
            listOf(PhotoStarLabel(0.4f, 0.8f, "Шедар", 0, StarRay(1.0, 0.0, 0.0), null)), listOf(figure), listOf(galaxy))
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
            val legacy = JSONObject().put("name", source.displayName).put("path", source.relativePath)
                .put("file", source.legacyFilePath).put("figures", JSONArray(listOf(figure)))
            context.getSharedPreferences("astrophoto_photo_figures", 0).edit()
                .putString(source.relativePath + source.displayName, legacy.toString()).commit()
            assertTrue(PhotoFigureJournal.entries(context).any {
                it.photo == source && figure in it.figures && PlannerTarget.CASSIOPEIA in it.catalogueMatches
            })
            var opened: Pair<ImageSourceReference, PlannerTarget>? = null
            compose.setContent {
                AstroPhotoTheme {
                    PhotoFigureJournalDialog(listOf(session), onOpen = { photo, name -> opened = photo to name }) {}
                }
            }
            compose.onNodeWithTag("photo-journal-search").performTextInput("Касси")
            compose.waitUntil(10_000) { compose.onAllNodesWithText(figure).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(figure).performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText(session.sessionName).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(session.sessionName).assertIsDisplayed()
            compose.onNodeWithText(source.displayName).performClick()
            compose.runOnIdle { assertEquals(source to PlannerTarget.CASSIOPEIA, opened) }
        } finally {
            PhotoFigureJournal.record(context, source, emptySet())
            fixture.delete()
        }
    }

    @Test fun journalFindsAnIndexedPhotoUsingACyrillicMessierQuery() {
        val fixture = File.createTempFile("journal-m38-", ".jpg", context.cacheDir)
        fixture.writeBytes(byteArrayOf(1))
        val source = ImageSourceReference(fixture.name, null, null, fixture.path)
        val target = PlannerTarget.M38
        try {
            PhotoFigureJournal.record(context, source, emptySet(), setOf(target))
            assertTrue(PhotoFigureJournal.entries(context).any { it.photo == source && target in it.catalogueMatches })
            var opened: Pair<ImageSourceReference, PlannerTarget>? = null
            compose.setContent {
                AstroPhotoTheme { PhotoFigureJournalDialog(emptyList(), { photo, selected -> opened = photo to selected }) {} }
            }
            compose.onNodeWithTag("photo-journal-search").performTextInput("М 38")
            compose.onNodeWithText("Все типы").performClick()
            compose.onNodeWithText("Галактики").performClick()
            compose.onNodeWithText("По этим фильтрам ничего не найдено").assertIsDisplayed()
            compose.onNodeWithText("Галактики").performClick()
            compose.onNodeWithText("Скопления").performClick()
            compose.onNodeWithText("С кадрами").performClick()
            compose.onNodeWithText(target.label).performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText(source.displayName).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText(source.displayName).performClick()
            compose.runOnIdle { assertEquals(source to target, opened) }
            compose.onNodeWithContentDescription("Назад").performClick()
            compose.onNodeWithText("Скопления").assertIsDisplayed()
            compose.onNodeWithText("С кадрами").assertIsSelected()
            compose.onNodeWithText(target.label).assertIsDisplayed()
        } finally {
            PhotoFigureJournal.record(context, source, emptySet())
            fixture.delete()
        }
    }

    @Test fun journalFindsTheMoonThroughItsShootingSession() {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val folder = "Session_QA_${UUID.randomUUID()}"
        val photoName = "$folder.jpg"
        val path = "Pictures/AstroPhoto/$folder/"
        val target = PlannerTarget.MOON
        val resolver = context.contentResolver
        val uri = checkNotNull(resolver.insert(processedImagesCollection(), ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, photoName)
            put(MediaStore.Images.Media.RELATIVE_PATH, "${path}Lights/JPEG/")
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            try {
                resolver.openOutputStream(uri)!!.use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            } finally { bitmap.recycle() }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            val session = SessionSummary(folder, "Проверочная Луна", path, 0, 1, 0, 0, "skyTarget: ${target.name}")
            var opened: Pair<ImageSourceReference, PlannerTarget>? = null
            compose.setContent {
                AstroPhotoTheme { PhotoFigureJournalDialog(listOf(session), { photo, selected -> opened = photo to selected }) {} }
            }
            compose.onNodeWithTag("photo-journal-search").performTextInput("Лун")
            compose.onNodeWithText(target.label).performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithText(photoName).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithText("Цель съёмки").assertIsDisplayed()
            compose.onNodeWithText(photoName).performClick()
            compose.runOnIdle {
                assertEquals(target, opened?.second)
                assertEquals(uri.toString(), opened?.first?.providerUri)
            }
        } finally { resolver.delete(uri, null, null) }
    }

    private fun hash(file: File): ByteArray = MessageDigest.getInstance("SHA-256").digest(file.readBytes())

    private fun hasGoldMarker(image: Bitmap, x: Int, y: Int): Boolean = (x - 18..x + 18).any { sample ->
        val color = image.getPixel(sample, y)
        Color.red(color) > Color.green(color) + 15 && Color.green(color) > Color.blue(color) + 25
    }
}
