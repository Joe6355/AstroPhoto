package com.joe6355.astrophoto

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import com.joe6355.astrophoto.ui.theme.AstroPhotoTheme
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import org.junit.Rule
import org.junit.Test

class FinderPhotoGalleryDeviceTest {
    @get:Rule(order = 0) val foreground = AstroUiForegroundRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<AstroUiTestActivity>()

    @Test fun swipesThroughTargetPhotosButPansWhenZoomedAndReturnsToTheOpenTray() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "gallery-test-" + UUID.randomUUID()).apply { mkdir() }
        val target = PlannerTarget.BIG_DIPPER
        val photos = listOf("011", "001").map { n ->
            val file = File(directory, "AstroSeries_20990101_010101_" + n + ".jpg")
            val bitmap = Bitmap.createBitmap(1440, 1920, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.DKGRAY)
                file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
            } finally { bitmap.recycle() }
            ImageSourceReference(file.name, null, null, file.path)
        }
        val guide = SkyGuide(PlannerPlace("Тест", 89.9, 0.0, ZoneOffset.UTC), target)
        val date = Instant.parse("2026-08-12T20:28:00Z")
        fun title(text: String) = compose.onNodeWithTag("gallery-title").assertTextEquals(text)
        fun viewport(photo: ImageSourceReference) = compose.onNode(hasTestTag("photo-viewport") and
            hasContentDescription("Фотография " + photo.displayName, substring = true))
        try {
            photos.forEach { PhotoFigureJournal.record(context, it, emptySet(), setOf(target)) }
            compose.setContent { AstroPhotoTheme { SkyFinderDialog(guide, date, false, {}, {}, {}, {}) } }
            compose.onNodeWithTag("finder-photo-tray").performClick()
            val first = "finder-frame-" + photos.first().displayName
            compose.waitUntil(15_000) { compose.onAllNodesWithTag(first).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag(first).performClick()
            title("Кадр 011")
            compose.onNodeWithText("Подсветка").performClick()
            viewport(photos[0]).performTouchInput { swipeLeft() }
            title("Кадр 001")
            compose.onNodeWithTag("photo-exposure").assertIsDisplayed()
            compose.onNodeWithText("1:1").performClick()
            viewport(photos[1]).performTouchInput { swipeRight() }
            title("Кадр 001")
            compose.onNodeWithText("Вписать").performClick()
            viewport(photos[1]).performTouchInput { swipeRight() }
            title("Кадр 011")
            viewport(photos[0]).performTouchInput { swipeRight() }
            title("Кадр 011")
            compose.onNodeWithTag("gallery-back").performClick()
            compose.onNodeWithTag("finder-photo-tray").assert(hasStateDescription("Развёрнуто"))
            compose.onNodeWithTag("finder-reticle").assertIsDisplayed()
            compose.onNodeWithTag("finder-frame-" + photos.last().displayName).performClick()
            title("Кадр 001")
        } finally {
            photos.forEach { PhotoFigureJournal.record(context, it, emptySet()); File(it.legacyFilePath!!).delete() }
            directory.delete()
        }
    }
}
