package com.joe6355.astrophoto

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.espresso.Espresso.pressBack
import androidx.test.platform.app.InstrumentationRegistry
import com.joe6355.astrophoto.ui.theme.AstroPhotoTheme
import kotlinx.coroutines.runBlocking
import java.io.File
import java.time.Instant
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Only enabled for explicit UI reviews on the isolated sample-data emulator. */
internal fun saveSkyScreen(label: String) {
    if (InstrumentationRegistry.getArguments().getString("skyReport") != "1") return
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val destination = checkNotNull(instrumentation.targetContext.getExternalFilesDir(null))
    instrumentation.waitForIdleSync()
    // Let SurfaceFlinger present the frame after Compose has updated the semantics tree.
    try { instrumentation.uiAutomation.waitForIdle(250L, 3_000L) }
    catch (_: java.util.concurrent.TimeoutException) { /* Another window can emit accessibility events. */ }
    val screen = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
    try {
        File(destination, "sky-$label.png").outputStream().use {
            check(screen.compress(Bitmap.CompressFormat.PNG, 100, it))
        }
    } finally { screen.recycle() }
}

class SkyToolsDeviceTest {
    @get:Rule(order = 0) val foreground = AstroUiForegroundRule()
    @get:Rule(order = 1) val compose = createAndroidComposeRule<AstroUiTestActivity>()
    private val city = plannerCities.first()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun plannerCalendarMapAndBackPreservePlaceUntilExplicitConfirmation() {
        val prefs = InstrumentationRegistry.getInstrumentation().context.getSharedPreferences(
            "sky_tools_picker_ui_test", Context.MODE_PRIVATE)
        val store = PlannerPlaceStore(prefs)
        store.select(city, false)
        compose.setContent { AstroPhotoTheme { NightPlannerScreen(store, false, {}, {}, {}) } }
        compose.onNodeWithTag("open-sky-calendar").performScrollTo().performClick()
        compose.onNodeWithTag("sky-calendar").assertIsDisplayed()
        pressBack()
        compose.onNodeWithTag("open-light-atlas").performScrollTo().performClick()
        compose.waitUntil(30_000) {
            compose.onAllNodes(hasTestTag("atlas-darker") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("atlas-use").assertIsNotEnabled()
        compose.onNodeWithContentDescription("Приблизить").performClick()
        compose.onNodeWithTag("light-map").assert(hasContentDescription("80 км", substring = true))
        compose.onNodeWithTag("atlas-darker").performScrollTo().performClick()
        compose.waitUntil(30_000) {
            compose.onAllNodes(hasTestTag("atlas-use") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        saveSkyScreen("map")
        compose.onNodeWithTag("atlas-use").performScrollTo().performClick()
        compose.onNodeWithText("Отмена").performClick()
        assertEquals(city, store.manualOverride())
        compose.onNodeWithTag("atlas-use").performClick()
        compose.onNodeWithText("Выбрать").performClick()
        compose.onNodeWithText("Своя точка", substring = true).assertExists()
        val point = checkNotNull(store.manualOverride())
        val distance = AtlasPoint(city.latitude, city.longitude).distanceTo(AtlasPoint(point.latitude, point.longitude))
        assertTrue(distance in 5.0..80.0)
    }

    @Test fun calendarCanFilterDaysAndMoveBackAcrossYearBoundary() {
        compose.setContent { AstroPhotoTheme { SkyCalendarScreen(city, LocalDate.of(2026, 12, 31)) {} } }
        compose.onNodeWithTag("calendar-next").performClick()
        compose.onNodeWithTag("event-filter-CONJUNCTION").assertIsDisplayed().performClick().assertIsSelected()
        compose.onNodeWithTag("event-filter-SHOWER").performClick()
        compose.onNodeWithTag("calendar-day-4").performScrollTo().performClick()
        compose.waitUntil(35_000) { compose.onAllNodesWithText("Квадрантиды").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Квадрантиды").performScrollTo().assertIsDisplayed()
        compose.waitForIdle()
        saveSkyScreen("calendar")
        compose.onNodeWithTag("calendar-day-5").performScrollTo().performClick()
        compose.onNodeWithText("В этот день нет выбранных событий.").assertExists()
        compose.onNodeWithText("Весь месяц").performClick()
        compose.onNodeWithText("Квадрантиды").assertExists()
        compose.onNodeWithTag("calendar-previous").performScrollTo().performClick()
        compose.waitUntil(35_000) { compose.onAllNodesWithText("Геминиды").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun pathOverlayUsesTheActualTargetAndJpegFieldOfView() {
        val now = Instant.parse("2026-12-26T17:00:00Z")
        val target = PlannerTarget.POLARIS
        val current = targetPosition(target, city, now)
        val pointing = finderOrientation(current.azimuth, current.altitude)
        val frame = FinderFrame(FinderOptics(900.0, 900.0, 1280, 720, 1), FinderOptics(3000.0, 3000.0, 4000, 3000, 1))
        compose.setContent {
            AstroPhotoTheme {
                Box(Modifier.fillMaxSize()) {
                    MotionOverlay(SkyGuide(city, target), now, CaptureMotionPlan(0, 3_600_000), frame, pointing, 0, 0.0)
                }
            }
        }
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("camera-motion-forecast").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("camera-motion-forecast").assertIsDisplayed().assert(hasText("пикс.", substring = true))
    }

    @Test fun projectedGalaxyRequiresConfirmationAndSurvivesReindexing() {
        val photo = File.createTempFile("collection-sample-", ".jpg", context.cacheDir)
        val reference = ImageSourceReference(photo.name, null, null, photo.absolutePath)
        val galaxy = PlannerTarget.M82
        fun confirmed() = PhotoFigureJournal.entries(context).single { it.photo.displayName == photo.name }.confirmed
        try {
            makeStarField(context, photo)
            val original = photo.readBytes()
            val solution = runBlocking {
                PhotoRegionSource.open(context, reference).use {
                    checkNotNull(PhotoStarRecognizer(context.assets).recognize(it))
                }
            }
            assertTrue(solution.labels.isNotEmpty())
            assertTrue(solution.objects.any { it.target == galaxy })
            fun record() = assertEquals(PhotoIndexResult.INDEXED,
                PhotoFigureJournal.recordRecognition(context, reference, solution))
            record()
            assertTrue(confirmed().isEmpty())
            assertFalse(PhotoFigureJournal.confirm(context, reference, PlannerTarget.SIRIUS, true))
            assertFalse(PhotoFigureJournal.confirm(context, reference, PlannerTarget.ANDROMEDA, true))
            compose.setContent { AstroPhotoTheme { SkyCollectionDialog(emptyList()) {} } }
            compose.waitUntil(30_000) { compose.onAllNodesWithTag("collection-search").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("collection-count").assertIsDisplayed()
            compose.waitForIdle()
            saveSkyScreen("collection")
            compose.onNodeWithTag("collection-search").performTextReplacement("М 82")
            compose.onNodeWithTag("collection-M82").performScrollTo().performClick()
            compose.onNodeWithText("Вижу объект · добавить").performScrollTo().assertIsDisplayed()
            compose.waitUntil(20_000) {
                compose.onAllNodesWithText("JPEG", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
            }
            saveSkyScreen("collection-detail")
            compose.onNodeWithTag("finder-frame-${photo.name}").performScrollTo().performClick()
            compose.onNodeWithTag("gallery-title").assertTextEquals(photo.name)
            compose.waitUntil(30_000) {
                compose.onAllNodesWithText("Распознано звёзд", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("photo-stars-status").assertTextContains(solution.matchedStars.toString(), substring = true)
            compose.onNodeWithText("1:1").performScrollTo().performClick()
            compose.waitUntil(15_000) {
                compose.onAllNodes(hasTestTag("photo-resolution") and hasStateDescription("Детали загружены"))
                    .fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("photo-viewport").assertIsDisplayed()
            compose.waitForIdle()
            saveSkyScreen("collection-photo")
            compose.onNodeWithTag("gallery-back").performClick()
            assertTrue(confirmed().isEmpty())
            compose.onNodeWithText("Вижу объект · добавить").performScrollTo().performClick()
            compose.waitUntil(30_000) { galaxy in confirmed() }
            record()
            assertTrue(galaxy in confirmed())
            compose.waitUntil(30_000) {
                compose.onAllNodesWithText("убрать отметку", substring = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("убрать отметку", substring = true).performScrollTo().performClick()
            compose.waitUntil(30_000) { confirmed().isEmpty() }
            assertArrayEquals(original, photo.readBytes())
        } finally {
            PhotoFigureJournal.record(context, reference, emptySet())
            photo.delete()
        }
    }
}
